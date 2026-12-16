package app.era.tasks

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.IsoFields
import kotlin.math.sqrt

/*
 * Routines (PLAN.md §8F, R9.1, R9.10; SYSTEM-DESIGN.md §3.7): ERA notices what you repeat and offers to take it over.
 * The miner counts with SQL and fixed thresholds, so every suggestion can say why ("you saved recipes in 4 of the last 5
 * weeks"). A suggestion is only an offer: it becomes a job through the same bounded, signed, fingerprint path as a typed one.
 */

/** One thing ERA offers on its own. [job] is what accepting it would make. */
data class Suggestion(val id: Long, val kind: String, val key: String, val title: String, val why: String, val job: AutoJob?,
                      val score: Double, val state: String, val created: Long, val expires: Long, val extra: JSONObject = JSONObject()) {
    /** A helper's card this suggestion stands for (a save follow-up), if any. */
    val cardKey: String? get() = extra.optString("card").ifBlank { null }
    /** A question to pin to the top of Ask, if that is the offer. */
    val pin: String? get() = extra.optString("pin").ifBlank { null }
}

/** The one ranked queue for everything ERA suggests (R9.10): the top one is shown, the rest wait. */
class SuggestionQueue(private val sql: Sql, private val zone: ZoneId) {
    companion object {
        const val PER_DAY = 5
        const val QUIET_AFTER = 3                       // declines in a row
        const val QUIET_FOR = 30L * 24 * 3600_000
        const val LIVES = 7L * 24 * 3600_000
    }

    private fun dayStart(now: Long) = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).atStartOfDay(zone).toInstant().toEpochMilli()

    private data class Stats(val shown: Int, val accepted: Int, val declined: Int, val streak: Int, val quietUntil: Long)
    private fun stats(kind: String): Stats = sql.one("SELECT * FROM suggestion_stats WHERE kind = ?", kind)?.let { r ->
        fun n(k: String) = (r[k] as Number?)?.toLong() ?: 0
        Stats(n("shown").toInt(), n("accepted").toInt(), n("declined").toInt(), n("streak").toInt(), n("quiet_until"))
    } ?: Stats(0, 0, 0, 0, 0)
    private fun put(kind: String, s: Stats) = sql.exec("INSERT OR REPLACE INTO suggestion_stats(kind, shown, accepted, declined, streak, quiet_until) VALUES (?, ?, ?, ?, ?, ?)",
        kind, s.shown, s.accepted, s.declined, s.streak, s.quietUntil)

    fun quiet(kind: String, now: Long) = stats(kind).quietUntil > now

    /** How often you take this kind of suggestion, starting from "half the time" until there is evidence. */
    fun acceptance(kind: String): Double = stats(kind).let { (it.accepted + 1.0) / (it.accepted + it.declined + 2.0) }

    /** Queues a suggestion once per [key]. False when it was offered before, the kind is quiet, or today's five are used. */
    fun offer(kind: String, key: String, title: String, why: String, job: AutoJob?, strength: Double, now: Long, lives: Long = LIVES, extra: JSONObject? = null): Boolean {
        if (quiet(kind, now)) return false
        if (sql.one("SELECT 1 AS x FROM suggestions WHERE key = ?", key) != null) return false
        val today = (sql.one("SELECT count(*) AS n FROM suggestions WHERE created >= ?", dayStart(now))?.get("n") as Number).toInt()
        if (today >= PER_DAY) return false
        val payload = JSONObject().put("title", title.take(120)).put("why", why.take(200))
        extra?.let { payload.put("extra", it) }
        job?.let { payload.put("request", it.request).put("name", it.name).put("trigger", it.trigger.json()).put("action", it.action.json()) }
        sql.exec("INSERT INTO suggestions(kind, key, payload_json, score, state, created, shown, expires) VALUES (?, ?, ?, ?, 'waiting', ?, NULL, ?)",
            kind, key, payload.toString(), strength.coerceIn(0.0, 1.0), now, now + lives)
        return true
    }

    private fun row(r: Map<String, Any?>, now: Long): Suggestion {
        val p = runCatching { JSONObject(r["payload_json"] as String) }.getOrDefault(JSONObject())
        val job = p.optJSONObject("trigger")?.let { t ->
            val tr = Trigger.from(t); val a = Action.from(p.getJSONObject("action"))
            AutoJob(java.util.UUID.randomUUID().toString(), p.optString("request"), p.optString("name"), tr, a, Flags.of(tr, a), now)
        }
        return Suggestion((r["id"] as Number).toLong(), r["kind"] as String, r["key"] as String, p.optString("title"), p.optString("why"), job,
            (r["score"] as Number).toDouble(), r["state"] as String, (r["created"] as Number).toLong(), (r["expires"] as Number).toLong(),
            p.optJSONObject("extra") ?: JSONObject())
    }

    private fun best(now: Long): Suggestion? = sql.rows("SELECT * FROM suggestions WHERE state IN ('waiting', 'shown') AND expires >= ?", now).map { row(it, now) }
        .filter { !quiet(it.kind, now) }
        .maxByOrNull { it.score * acceptance(it.kind) * (1.0 - 0.5 * (now - it.created).toDouble() / (it.expires - it.created).coerceAtLeast(1)) }

    /** The one that would be shown, without counting it as shown (for the widget). */
    fun peek(now: Long): Suggestion? = best(now)

    /** The one to show now: strongest × how often you take its kind × how fresh it is. Marks it shown the first time. */
    fun top(now: Long): Suggestion? {
        sql.exec("UPDATE suggestions SET state = 'expired' WHERE state IN ('waiting', 'shown') AND expires < ?", now)
        val best = best(now) ?: return null
        if (best.state == "waiting") {
            sql.exec("UPDATE suggestions SET state = 'shown', shown = ? WHERE id = ?", now, best.id)
            stats(best.kind).let { put(best.kind, it.copy(shown = it.shown + 1)) }
        }
        return best
    }

    fun get(id: Long, now: Long): Suggestion? = sql.rows("SELECT * FROM suggestions WHERE id = ?", id).firstOrNull()?.let { row(it, now) }

    /** You took it. The caller saves the job (after your fingerprint) and passes its id. */
    fun accepted(id: Long, jobId: String?, now: Long) {
        val s = get(id, now) ?: return
        sql.exec("UPDATE suggestions SET state = 'accepted' WHERE id = ?", id)
        stats(s.kind).let { put(s.kind, it.copy(accepted = it.accepted + 1, streak = 0)) }
        sql.exec("UPDATE routine_candidates SET state = 'accepted', job_id = ?, updated = ? WHERE key = ?", jobId, now, s.key.substringBefore('#'))
    }

    /** "Not now". Three in a row for a kind quiet it for 30 days; a pattern declined twice is muted for 90. */
    fun declined(id: Long, now: Long) {
        val s = get(id, now) ?: return
        sql.exec("UPDATE suggestions SET state = 'declined' WHERE id = ?", id)
        val st = stats(s.kind); val streak = st.streak + 1
        put(s.kind, st.copy(declined = st.declined + 1, streak = if (streak >= QUIET_AFTER) 0 else streak, quietUntil = if (streak >= QUIET_AFTER) now + QUIET_FOR else st.quietUntil))
        sql.exec("""UPDATE routine_candidates SET state = 'declined', declines = declines + 1, updated = ?,
            muted_until = CASE WHEN declines + 1 >= 2 THEN ? ELSE muted_until END WHERE key = ?""", now, now + Miner.MUTE_FOR, s.key.substringBefore('#'))
    }

    data class Kind(val kind: String, val shown: Int, val accepted: Int, val declined: Int, val quietUntil: Long)
    fun kinds(): List<Kind> = sql.rows("SELECT * FROM suggestion_stats ORDER BY kind").map { r ->
        fun n(k: String) = (r[k] as Number?)?.toLong() ?: 0
        Kind(r["kind"] as String, n("shown").toInt(), n("accepted").toInt(), n("declined").toInt(), n("quiet_until"))
    }

    fun retention(now: Long) = sql.exec("DELETE FROM suggestions WHERE state IN ('accepted', 'declined', 'expired') AND created < ?", now - 30L * 24 * 3600_000)
}

/**
 * The nightly repeat counter. Each pattern is one query with fixed thresholds: 3 occurrences, a regular gap, one in the
 * last cycle. Saves first (the first use case), then tasks you repeat each month.
 */
class Miner(private val sql: Sql, private val zone: ZoneId, private val queue: SuggestionQueue, private val existing: () -> List<AutoJob>) {
    companion object {
        const val MUTE_FOR = 90L * 24 * 3600_000
        const val WEEKS = 5
        const val WEEKS_NEEDED = 3
        const val PER_WEEK = 2
        private const val DAY = 24 * 3600_000L

        /** Gaps are regular when their spread is under half their average. */
        fun regular(times: List<Long>): Boolean {
            if (times.size < 3) return false
            val g = times.sorted().zipWithNext { a, b -> (b - a).toDouble() }
            val mean = g.average()
            if (mean <= 0) return false
            return sqrt(g.sumOf { (it - mean) * (it - mean) } / g.size) < 0.5 * mean
        }
    }

    data class Candidate(val key: String, val pattern: String, val kind: String, val title: String, val why: String, val job: AutoJob, val strength: Double, val evidence: List<Long>)

    private fun day(ms: Long) = LocalDate.ofInstant(Instant.ofEpochMilli(ms), zone)
    private fun week(ms: Long) = day(ms).let { it.get(IsoFields.WEEK_BASED_YEAR) * 100 + it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) }
    private fun draft(request: String, name: String, t: Trigger, a: Action, now: Long) =
        Jobs.bound(AutoJob(java.util.UUID.randomUUID().toString(), request, name, t, a, Flags.of(t, a), now), now, zone)

    /** What each kind of save you keep making could turn into. */
    private fun forKind(kind: String, weeks: Int, n: Int, now: Long): List<Triple<String, String, AutoJob>> {
        val why = "You saved ${plural(kind)} in $weeks of the last $WEEKS weeks ($n in all)."
        return when (kind) {
            "food" -> listOf(
                Triple("Have a shopping list ready every Saturday?", why, draft("Mined: a weekly shopping list from the recipes I save", "Weekend shopping list",
                    Trigger("time", "week", "09:00", days = listOf(6)), Action("prepare", what = "shopping_list"), now)),
                Triple("File recipes into “Recipes” as you save them?", why, draft("Mined: file food saves into Recipes", "File recipes",
                    Trigger("save", kinds = listOf("food")), Action("collect", collection = "Recipes"), now)))
            "event" -> listOf(Triple("Remind you the day before events you save?", why, draft("Mined: remind me a day before events I save", "Event reminders",
                Trigger("save", kinds = listOf("event")), Action("remind", "An event you saved is tomorrow", 1, before = true), now)))
            "learning" -> listOf(Triple("Keep what you want to learn in one “To learn” list?", why, draft("Mined: file learning saves into To learn", "File things to learn",
                Trigger("save", kinds = listOf("learning")), Action("collect", collection = "To learn"), now)))
            "product" -> listOf(Triple("Compare the products you save, every Sunday?", why, draft("Mined: a weekly side-by-side of products I save", "Compare saved products",
                Trigger("time", "week", "10:00", days = listOf(7)), Action("prepare", what = "compare"), now)))
            "place", "stay", "itinerary" -> listOf(Triple("Keep places you save in one “Places” list?", why, draft("Mined: file places I save into Places", "File places",
                Trigger("save", kinds = listOf(kind)), Action("collect", collection = "Places"), now)))
            "job" -> listOf(Triple("Remind you 2 days before job deadlines you save?", why, draft("Mined: remind me before deadlines of jobs I save", "Job deadlines",
                Trigger("save", kinds = listOf("job")), Action("remind", "A job you saved closes soon", 2, before = true), now)))
            else -> emptyList()
        }
    }

    private fun plural(kind: String) = when (kind) { "food" -> "recipes and food"; "learning" -> "things to learn"; "stay" -> "stays"; "itinerary" -> "trips"; else -> "${kind}s" }

    fun candidates(now: Long): List<Candidate> {
        val out = ArrayList<Candidate>()
        // saves of one kind, week after week
        val since = now - WEEKS * 7 * DAY
        val rows = sql.rows("""SELECT s.shared_at AS at, c.json FROM saves s LEFT JOIN cards c ON c.save_id = s.id WHERE s.shared_at >= ? AND s.shared_at <= ?""", since, now)
            .mapNotNull { r -> (r["json"] as String?)?.let { j -> runCatching { JSONObject(j).optString("kind") }.getOrNull() }?.takeIf { it.isNotBlank() && it != "other" }?.let { it to (r["at"] as Number).toLong() } }
        for ((kind, list) in rows.groupBy({ it.first }, { it.second })) {
            val perWeek = list.groupingBy { week(it) }.eachCount()
            val good = perWeek.count { it.value >= PER_WEEK }
            val recent = list.any { now - it <= 10 * DAY }
            if (good < WEEKS_NEEDED || !recent) continue
            forKind(kind, good, list.size, now).forEach { (title, why, job) ->
                out += Candidate("save:$kind:${job.action.type}:${job.action.what ?: job.action.collection ?: ""}", "save_rhythm", "routine_save", title, why, job,
                    (0.5 + 0.1 * good).coerceAtMost(1.0), list.sorted())
            }
        }
        // a task you finish again and again for the same card, at about the same time of the month
        val done = sql.rows("SELECT goal, recipe, ground, updated FROM tasks WHERE state = 'done' AND updated >= ?", now - 200 * DAY).mapNotNull { r ->
            val card = runCatching { JSONObject(r["ground"] as String).optLong("card", -1) }.getOrDefault(-1).takeIf { it > 0 } ?: return@mapNotNull null
            Triple(r["recipe"] as String to card, r["goal"] as String, (r["updated"] as Number).toLong())
        }
        for ((k, list) in done.groupBy { it.first }) {
            val times = list.map { it.third }.sorted()
            if (times.size < 3 || !regular(times)) continue
            val gap = times.zipWithNext { a, b -> b - a }.average() / DAY
            if (gap !in 24.0..37.0 || now - times.last() > 45 * DAY) continue
            val doms = times.map { day(it).dayOfMonth }
            val dom = doms.sorted()[doms.size / 2]
            val lead = (dom - 2).coerceIn(1, 28)
            val goal = list.maxBy { it.third }.second
            out += Candidate("task:${k.first}:${k.second}", "task_monthly", "routine_task", "Have “${goal.take(60)}” ready each month?",
                "You finished it ${times.size} times, around the ${dom}${th(dom)} each month.",
                draft("Mined: prepare this task every month: $goal", goal.take(Jobs.NAME_MAX), Trigger("time", "month", "09:00", dayOfMonth = lead),
                    Action("prepare", goal, what = "task", cardId = k.second), now), (0.6 + 0.1 * times.size).coerceAtMost(1.0), times)
        }
        out += leadTime(done0 = now)
        out += timeOfDay(now)
        return out
    }

    /** How far ahead of a date you usually start: the median over 3+ tasks that had a due or expiry date. */
    private fun leadTime(done0: Long): List<Candidate> {
        val now = done0
        val leads = sql.rows("SELECT ground, created FROM tasks WHERE state != 'cancelled' AND created >= ?", now - 400 * DAY).mapNotNull { r ->
            val g = runCatching { JSONObject(r["ground"] as String) }.getOrNull() ?: return@mapNotNull null
            if (g.optLong("card", -1) <= 0) return@mapNotNull null
            val b = g.optJSONObject("blanks") ?: return@mapNotNull null
            val date = listOf("due", "expiry", "before").firstNotNullOfOrNull { k -> b.optJSONObject(k)?.optString("v")?.let { v -> runCatching { LocalDate.parse(v.take(10)) }.getOrNull() } }
                ?: return@mapNotNull null
            val started = (r["created"] as Number).toLong()
            java.time.temporal.ChronoUnit.DAYS.between(day(started), date).takeIf { it in 1..120 }?.let { it to started }
        }
        if (leads.size < 3) return emptyList()
        val median = leads.map { it.first }.sorted()[leads.size / 2].toInt()
        val spread = leads.maxOf { it.first } - leads.minOf { it.first }
        if (spread > maxOf(10, median)) return emptyList()           // no steady habit
        val n = (median + 2).coerceIn(3, 120)
        return listOf(Candidate("lead:wallet", "lead_time", "routine_task", "Remind you $n days before Wallet dates, when you usually start?",
            "You started ${leads.size} tasks about $median days before their dates.",
            draft("Mined: remind me $n days before Wallet dates", "Wallet dates, $n days ahead", Trigger("wallet", withinDays = n),
                Action("remind", "A Wallet date is coming up: time to start", 0), now), 0.7, leads.map { it.second }))
    }

    /** When you usually open things in ERA: one part of the day on 3+ different days of the last 14, and most of your opens. */
    private fun timeOfDay(now: Long): List<Candidate> {
        val rows = sql.rows("SELECT ts, slot FROM events WHERE source = 'feedback' AND kind = 'viewed' AND ts >= ? AND slot IS NOT NULL", now - 14 * DAY)
            .map { (it["ts"] as Number).toLong() to (it["slot"] as Number).toInt() }.filter { it.second in 0..7 }
        if (rows.size < 4) return emptyList()
        val byPart = rows.groupBy({ it.second % 4 }, { day(it.first) })
        val (part, days) = byPart.maxByOrNull { it.value.distinct().size } ?: return emptyList()
        if (days.distinct().size < 3 || days.size < 0.6 * rows.size || part == 0) return emptyList()   // mornings already have the 07:15 brief
        val (word, at) = when (part) { 1 -> "afternoon" to "13:00"; 2 -> "evening" to "19:00"; else -> "night" to "21:30" }
        return listOf(Candidate("slot:brief:$part", "time_of_day", "routine_time", "Get your brief in the $word, when you usually read?",
            "You opened things in ERA in the $word on ${days.distinct().size} of the last 14 days.",
            draft("Mined: brief me in the $word", "${word.replaceFirstChar { it.uppercase() }} brief", Trigger("time", "day", at), Action("brief"), now),
            0.6, rows.map { it.first }))
    }

    /** A question you keep asking: offered as a pin at the top of Ask. It is not a job, so nothing runs on its own. */
    fun repeatedQuestions(now: Long): Int {
        val blob = sql.one("SELECT blob FROM model_state WHERE name = 'ask.recent'")?.get("blob") as ByteArray? ?: return 0
        val log = runCatching { JSONObject(String(blob, Charsets.UTF_8)).optJSONArray("log") }.getOrNull() ?: return 0
        val asks = (0 until log.length()).mapNotNull { i -> log.optJSONObject(i)?.let { it.optString("q") to it.optLong("t") } }.filter { now - it.second <= 30 * DAY }
        val pinned = (sql.one("SELECT blob FROM model_state WHERE name = 'ask.pinned'")?.get("blob") as ByteArray?)
            ?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)).optJSONArray("q") }.getOrNull() }?.let { a -> (0 until a.length()).map { topic(a.optString(it)) }.toSet() }.orEmpty()
        var queued = 0
        for ((t, list) in asks.groupBy { topic(it.first) }) {
            if (t.isBlank() || t in pinned || list.size < 3 || now - list.maxOf { it.second } > 10 * DAY) continue
            val q = list.maxBy { it.second }.first.take(120)
            if (queue.offer("routine_ask", "ask:${Jobs.sha1(t).take(16)}", "Pin “$q” to the top of Ask?", "You asked it ${list.size} times this month.", null, 0.65, now,
                    extra = JSONObject().put("pin", q))) queued++
        }
        return queued
    }

    /** The words that make two questions the same question. */
    private fun topic(q: String) = Regex("[\\p{L}\\p{N}]{3,}").findAll(q.lowercase()).map { it.value }
        .filter { it !in setOf("what", "when", "where", "which", "does", "did", "the", "that", "for", "and", "are", "was", "how", "about", "show", "tell", "have") }
        .distinct().sorted().joinToString(" ")

    private fun th(n: Int) = if (n in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

    /** Finds candidates, records them, and queues the ones not already a job, muted or offered. Returns how many were queued. */
    fun run(now: Long): Int {
        val jobs = existing().map { it.trigger.json().toString() + it.action.json().toString() }.toSet()
        var queued = repeatedQuestions(now)
        for (c in candidates(now)) {
            val old = sql.one("SELECT state, muted_until FROM routine_candidates WHERE key = ?", c.key)
            val evidence = JSONObject().put("times", JSONArray(c.evidence.takeLast(40))).put("why", c.why).toString()
            if (old == null) sql.exec("""INSERT INTO routine_candidates(key, pattern, trigger_json, action_json, evidence_json, strength, state, first_seen, updated)
                VALUES (?, ?, ?, ?, ?, ?, 'new', ?, ?)""", c.key, c.pattern, c.job.trigger.json().toString(), c.job.action.json().toString(), evidence, c.strength, now, now)
            else sql.exec("UPDATE routine_candidates SET evidence_json = ?, strength = ?, updated = ? WHERE key = ?", evidence, c.strength, now, c.key)
            if (c.job.trigger.json().toString() + c.job.action.json().toString() in jobs) continue
            val state = old?.get("state") as String?
            val muted = ((old?.get("muted_until") as Number?)?.toLong() ?: 0) > now
            if (muted || state == "accepted") continue
            // a pattern declined once may be offered once more, a cycle later, under a new key
            val offerKey = if (state == "declined") "${c.key}#2" else c.key
            val firstAsked = (sql.one("SELECT created FROM suggestions WHERE key = ?", c.key)?.get("created") as Number?)?.toLong() ?: 0
            if (state == "declined" && now - firstAsked < 14 * DAY) continue
            if (queue.offer(c.kind, offerKey, c.title, c.why, c.job, c.strength, now)) queued++
        }
        sql.exec("DELETE FROM routine_candidates WHERE state != 'accepted' AND updated < ?", now - 180 * DAY)
        queue.retention(now)
        return queued
    }
}
