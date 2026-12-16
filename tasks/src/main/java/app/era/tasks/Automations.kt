package app.era.tasks

import app.era.wallet.CardView
import app.era.wallet.Dates
import app.era.wallet.Sql
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The jobs table: signing on save, checking on every read, and the exactly-once claim. */
class AutoStore(private val sql: Sql, private val mac: (ByteArray) -> ByteArray, private val zone: ZoneId) {

    private fun verify(j: AutoJob, sig: ByteArray?): Boolean =
        sig != null && runCatching { MessageDigest.isEqual(mac(Jobs.canonical(j)), sig) }.getOrDefault(false)

    private fun row(r: Map<String, Any?>): AutoJob {
        val j = AutoJob(r["id"] as String, r["request"] as String? ?: "", r["name"] as String? ?: "",
            Trigger.from(runCatching { JSONObject(r["trigger_json"] as String) }.getOrDefault(JSONObject())),
            Action.from(runCatching { JSONObject(r["action_json"] as String) }.getOrDefault(JSONObject())),
            Flags.from(runCatching { JSONObject(r["flags"] as String) }.getOrDefault(JSONObject())),
            (r["created"] as Number?)?.toLong() ?: 0, (r["enabled"] as Number?)?.toInt() == 1, (r["next_at"] as Number?)?.toLong(), r["last_result"] as String?)
        return j.copy(signed = verify(j, r["signature"] as ByteArray?))
    }

    fun all(): List<AutoJob> = sql.rows("SELECT * FROM automations ORDER BY created").map(::row)
    fun get(id: String): AutoJob? = sql.rows("SELECT * FROM automations WHERE id = ?", id).firstOrNull()?.let(::row)

    /** Bounds the job again, signs its fixed fields and stores it switched on. The caller has checked your fingerprint. */
    fun save(job: AutoJob, now: Long): AutoJob {
        val j = Jobs.bound(job, now, zone).copy(enabled = true)
        val next = if (j.trigger.type == "time") Schedule.next(j.trigger, maxOf(now, j.created) - 1, zone) else null
        sql.exec("""INSERT OR REPLACE INTO automations(id, request, name, trigger_json, action_json, flags, created, signature, enabled, next_at, last_result)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)""", j.id, j.request, j.name, j.trigger.json().toString(), j.action.json().toString(),
            j.flags.json().toString(), j.created, mac(Jobs.canonical(j)), next, j.lastResult)
        return get(j.id)!!
    }

    fun setEnabled(id: String, on: Boolean, now: Long) {
        val j = get(id) ?: return
        val next = if (on && j.trigger.type == "time") Schedule.next(j.trigger, now, zone) else j.nextAt
        sql.exec("UPDATE automations SET enabled = ?, next_at = ? WHERE id = ?", if (on) 1 else 0, next, id)
    }

    fun delete(id: String) = sql.tx { sql.exec("DELETE FROM automation_fires WHERE job_id = ?", id); sql.exec("DELETE FROM automations WHERE id = ?", id) }

    fun setNext(id: String, next: Long?, enabled: Boolean? = null) =
        if (enabled == null) sql.exec("UPDATE automations SET next_at = ? WHERE id = ?", next, id)
        else sql.exec("UPDATE automations SET next_at = ?, enabled = ? WHERE id = ?", next, if (enabled) 1 else 0, id)

    /** Claims a fire key; true only the first time, after a restart too. */
    fun claim(jobId: String, key: String, now: Long): Boolean = sql.tx {
        if (sql.one("SELECT 1 AS x FROM automation_fires WHERE job_id = ? AND fire_key = ?", jobId, key) != null) false
        else { sql.exec("INSERT INTO automation_fires(job_id, fire_key, ts, outcome) VALUES (?, ?, ?, 'claimed')", jobId, key, now); true }
    }

    fun record(jobId: String, key: String, outcome: String) {
        sql.exec("UPDATE automation_fires SET outcome = ? WHERE job_id = ? AND fire_key = ?", outcome.take(200), jobId, key)
        if (!jobId.startsWith("agent:")) sql.exec("UPDATE automations SET last_result = ? WHERE id = ?", outcome.take(200), jobId)
    }

    data class Fire(val key: String, val ts: Long, val outcome: String)
    fun fires(jobId: String, n: Int = 20): List<Fire> = sql.rows("SELECT fire_key, ts, outcome FROM automation_fires WHERE job_id = ? ORDER BY ts DESC LIMIT ?", jobId, n)
        .map { Fire(it["fire_key"] as String, (it["ts"] as Number).toLong(), it["outcome"] as String? ?: "") }

    fun count(jobId: String, outcome: String, since: Long): Int =
        (sql.one("SELECT count(*) AS n FROM automation_fires WHERE job_id = ? AND outcome = ? AND ts >= ?", jobId, outcome, since)?.get("n") as Number).toInt()

    /** Fires kept a year, at most 5,000 per job. */
    fun retention(now: Long) {
        sql.exec("DELETE FROM automation_fires WHERE ts < ?", now - 365L * 24 * 3600_000)
        sql.exec("""DELETE FROM automation_fires WHERE rowid IN (SELECT rowid FROM (SELECT rowid, row_number() OVER (PARTITION BY job_id ORDER BY ts DESC) AS r
            FROM automation_fires) WHERE r > 5000)""")
    }
}

/**
 * Notifications (R8.5). Rationed items wait for 09:00, 13:00 and 19:00, at most three deliveries a day, up to ten items
 * each; one shows as itself, more as "n updates". Every item is a fixed template with typed fields: nothing from a file's
 * or a post's text becomes a sentence. Reminders you set wait for their moment and then go out at once.
 */
class NotifyQueue(private val sql: Sql, private val zone: ZoneId) {
    data class Batch(val title: String, val text: String, val lines: List<String>, val ids: List<Long>)
    data class Due(val id: Long, val title: String, val text: String, val ref: String?)

    companion object {
        val SLOTS = listOf(9, 13, 19)
        const val PER_DAY = 3
        const val PER_BATCH = 10
        /** template → (title, pattern). Field names say their type. */
        val TEMPLATES = mapOf(
            "brief" to ("Morning brief" to "Your morning brief is ready: {count} things today"),
            "wallet_one" to ("Wallet" to "{card_label} {verb} on {date}"),
            "wallet_many" to ("Wallet" to "{count} Wallet dates in the next 60 days"),
            "file" to ("New file" to "A new file arrived in {file_label} (“{job_name}”)"),
            "needs_you" to ("Needs you" to "“{job_name}” needs you before it can run"),
        )
        private val TYPES = mapOf(
            "count" to Regex("""^\d{1,4}$"""), "date" to Regex("""^\d{4}-\d{2}-\d{2}$"""), "amount" to Regex("""^[\d.,]{1,12}$"""),
            "verb" to Regex("""^(expires|is due)$"""), "card_label" to Regex("""^[^\n\r]{1,60}$"""), "file_label" to Regex("""^[^\n\r]{1,60}$"""),
            "job_name" to Regex("""^[^\n\r]{1,60}$"""),
        )

        fun render(template: String, fields: Map<String, String>): String? {
            val (_, pattern) = TEMPLATES[template] ?: return null
            var ok = true
            val out = Regex("\\{(\\w+)\\}").replace(pattern) { m ->
                val k = m.groupValues[1]; val v = fields[k]
                if (v == null || TYPES[k]?.matches(v) != true) { ok = false; "" }
                else if (k == "date") CardView.show(v) ?: v else v
            }
            return out.takeIf { ok }
        }
    }

    private fun day(now: Long) = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    private fun at(d: LocalDate, h: Int) = d.atTime(LocalTime.of(h, 0)).atZone(zone).toInstant().toEpochMilli()

    /** Queues a rationed item; refuses one whose fields don't fit their types. */
    fun submit(template: String, fields: Map<String, String>, now: Long): Boolean {
        render(template, fields) ?: return false
        sql.exec("INSERT INTO notify_queue(kind, template, fields_json, created, delivered) VALUES ('rationed', ?, ?, ?, NULL)",
            template, JSONObject(fields).toString(), now)
        return true
    }

    /** A reminder you asked for: [text] is your own job's message. Delivered at [at] by [due]. */
    fun remind(jobName: String, text: String, at: Long, ref: String?, now: Long) {
        sql.exec("INSERT INTO notify_queue(kind, template, fields_json, created, delivered) VALUES ('remind', 'remind', ?, ?, NULL)",
            JSONObject().put("job_name", jobName.take(60)).put("text", text.take(200)).put("at", at).put("ref", ref ?: "").toString(), now)
    }

    fun due(now: Long): List<Due> = sql.rows("SELECT id, fields_json FROM notify_queue WHERE kind = 'remind' AND delivered IS NULL").mapNotNull { r ->
        val f = JSONObject(r["fields_json"] as String)
        if (f.optLong("at") > now) null else Due((r["id"] as Number).toLong(), f.optString("job_name"), f.optString("text"), f.optString("ref").ifBlank { null })
    }

    fun nextReminder(): Long? = sql.rows("SELECT fields_json FROM notify_queue WHERE kind = 'remind' AND delivered IS NULL")
        .map { JSONObject(it["fields_json"] as String).optLong("at") }.minOrNull()

    fun delivered(ids: List<Long>, now: Long) = ids.forEach { sql.exec("UPDATE notify_queue SET delivered = ? WHERE id = ?", now, it) }

    private fun slotsUsed(d: LocalDate): Set<Int> = sql.rows("SELECT blob FROM model_state WHERE name = 'auto.slots'").firstOrNull()
        ?.let { runCatching { JSONObject(String(it["blob"] as ByteArray)) }.getOrNull() }?.takeIf { it.optString("day") == d.toString() }
        ?.optJSONArray("used")?.let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() }.orEmpty()

    private fun useSlot(d: LocalDate, h: Int) {
        val used = slotsUsed(d) + h
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, blob) VALUES ('auto.slots', 1, ?)",
            JSONObject().put("day", d.toString()).put("used", org.json.JSONArray(used.sorted())).toString().toByteArray())
    }

    /** The batch to deliver now, if a slot has come and items were waiting before it. Marks them delivered. */
    fun batch(now: Long): Batch? {
        val d = day(now)
        val slot = SLOTS.lastOrNull { at(d, it) <= now } ?: return null
        val used = slotsUsed(d)
        if (slot in used || used.size >= PER_DAY) return null
        val rows = sql.rows("SELECT id, template, fields_json FROM notify_queue WHERE kind = 'rationed' AND delivered IS NULL AND created <= ? ORDER BY created LIMIT ?",
            at(d, slot), PER_BATCH)
        if (rows.isEmpty()) return null
        val texts = rows.mapNotNull { r ->
            val f = JSONObject(r["fields_json"] as String)
            render(r["template"] as String, f.keys().asSequence().associateWith { f.getString(it) })?.let { r to it }
        }
        val ids = rows.map { (it["id"] as Number).toLong() }
        useSlot(d, slot); delivered(ids, now)
        if (texts.isEmpty()) return null
        return if (texts.size == 1) Batch(TEMPLATES.getValue(texts[0].first["template"] as String).first, texts[0].second, emptyList(), ids)
            else Batch("ERA", "${texts.size} updates", texts.map { it.second }, ids)
    }

    /** When the next delivery could happen, if anything is waiting. */
    fun nextSlot(now: Long): Long? {
        if (sql.one("SELECT 1 AS x FROM notify_queue WHERE kind = 'rationed' AND delivered IS NULL") == null) return null
        val d = day(now)
        return (SLOTS.map { at(d, it) } + SLOTS.map { at(d.plusDays(1), it) }).firstOrNull { it > now }
    }

    fun retention(now: Long) = sql.exec("DELETE FROM notify_queue WHERE delivered IS NOT NULL AND delivered < ?", now - 7L * 24 * 3600_000)
}

/** A notification for the phone to post. channel: jobs · rationed · reminders. open: a tab, ref: what to open in it. */
data class Note(val id: Int, val channel: String, val title: String, val text: String, val lines: List<String> = emptyList(),
                val open: String = "FOR_YOU", val ref: String? = null)

fun interface Poster { fun post(n: Note) }

/** What a fire is about: the save, card or file that set it off (all optional for a time trigger). */
data class FireCtx(val saveId: Long? = null, val cardId: Long? = null, val date: LocalDate? = null, val label: String? = null, val asleep: Boolean = false)

/** A save, as triggers see it: the shared words as well as the card. */
data class SaveFacts(val id: Long, val kind: String, val text: String, val source: String, val interests: List<String>,
                     val collections: List<String>, val date: LocalDate?, val title: String)

/** A file in a picked folder, as the system lists it. The file itself is never opened by a trigger. */
data class FileFacts(val name: String, val size: Long, val modified: Long)

/**
 * The automation engine (SYSTEM-DESIGN.md §3.6): one [tick] for time jobs, agents, Wallet jobs, reminders and the rationed
 * queue; [onSave] and [onFiles] for the other triggers. Models propose, code decides: nothing here pays, books, sends or deletes.
 */
class AutoEngine(
    private val sql: Sql, mac: (ByteArray) -> ByteArray, private val zone: ZoneId,
    cards: () -> List<CardView>, model: Model?, private val poster: Poster,
    private val agentsOn: () -> Set<String> = { Agents.ALL.toSet() },
    /** Plans a task from a goal and a Wallet card and leaves it waiting for your go-ahead; returns its id (R9.2). */
    private val prepareTask: ((goal: String, cardId: Long?) -> String?)? = null,
    /** Cancels a prepared task nobody approved (the app's runner does it, so its reminders go too). */
    private val cancelTask: ((String) -> Unit)? = null,
    /** Whether Routines is on: follow-ups then go through the one suggestion queue (R9.10) and not straight to For You. */
    private val routines: () -> Boolean = { false },
) {
    val suggest = SuggestionQueue(sql, zone)
    val store = AutoStore(sql, mac, zone)
    val queue = NotifyQueue(sql, zone)
    val agents = Agents(sql, zone, cards, model)
    private val cards = cards

    companion object {
        const val SAVE_NOTIFY_PER_DAY = 20
        const val WALLET_EVERY = 3 * 3600_000L
        private const val MIN = 60_000L
    }

    private fun today(now: Long) = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    private fun dayStart(now: Long) = today(now).atStartOfDay(zone).toInstant().toEpochMilli()
    private fun noteId(s: String) = s.hashCode() and 0x7fffffff

    data class Report(val fired: List<String>, val nextWake: Long?)

    fun tick(now: Long): Report {
        val fired = ArrayList<String>()
        val jobs = store.all()
        // time jobs
        for (j in jobs.filter { it.enabled && it.signed && it.trigger.type == "time" }) {
            val nextAt = j.nextAt ?: Schedule.next(j.trigger, maxOf(j.created, now - MIN), zone).also { store.setNext(j.id, it) } ?: continue
            if (nextAt > now) continue
            val due = Schedule.latest(j.trigger, nextAt - 1, now, zone) ?: nextAt
            val key = "time:${due / MIN}"
            if (store.claim(j.id, key, now)) {
                val late = now - due
                val outcome = if (late <= Schedule.LATE_OK) act(j, FireCtx(asleep = late > 15 * MIN), now) else "missed (the phone was off or asleep for ${late / 3600_000} h)"
                store.record(j.id, key, outcome); fired += "${j.name}: $outcome"
            }
            val once = j.trigger.every == "once"
            store.setNext(j.id, if (once) null else Schedule.next(j.trigger, now, zone), if (once) false else null)
        }
        // agents on their own schedule
        val on = agentsOn()
        val t = today(now); val minute = ((now - dayStart(now)) / MIN).toInt()
        for (s in Agents.SLOTS.filter { it.agent in on }) {
            if (s.day != null && t.dayOfWeek != s.day) continue
            if (minute < s.at || minute > s.until) continue
            val key = "${s.agent}:$t"
            if (!store.claim("agent:${s.agent}", key, now)) continue
            val card = runCatching { agents.run(s.agent, now) }.getOrNull()
            card?.let { agents.upsert(it) }
            when {
                card == null -> {}
                s.agent == "brief" -> queue.submit("brief", mapOf("count" to card.count.coerceIn(0, 9999).toString()), now)
                s.agent == "wallet" -> walletNote(now)
            }
            store.record("agent:${s.agent}", key, card?.let { "card ${it.key}" } ?: "nothing to say"); fired += "${s.agent}: ${card?.title ?: "nothing"}"
        }
        // Wallet jobs, every 3 hours between 08:00 and 21:00
        val lastWallet = (sql.one("SELECT promoted_at FROM model_state WHERE name = 'auto.wallet_check'")?.get("promoted_at") as Number?)?.toLong() ?: 0
        if (minute in 8 * 60..21 * 60 && now - lastWallet >= WALLET_EVERY) {
            sql.exec("INSERT OR REPLACE INTO model_state(name, version, blob, promoted_at) VALUES ('auto.wallet_check', 1, NULL, ?)", now)
            fired += walletJobs(jobs, now)
        }
        // reminders that have come due, then the rationed batch
        queue.due(now).forEach { d ->
            poster.post(Note(noteId("remind:${d.id}"), "reminders", d.title, d.text, open = if (d.ref?.startsWith("card:") == true) "WALLET" else "FOR_YOU", ref = d.ref))
            queue.delivered(listOf(d.id), now)
        }
        queue.batch(now)?.let { b -> poster.post(Note(noteId("batch:${b.ids.first()}"), "rationed", b.title, b.text, b.lines)) }
        fired += expirePrepared(now)
        if (minute < 10) { store.retention(now); queue.retention(now); sql.exec("DELETE FROM agent_cards WHERE expires < ?", now) }
        return Report(fired, nextWake(now))
    }

    // -- prepared tasks: remembered so one nobody approves is cancelled after 3 days (R9.2) ----------------------------------

    private fun preparedIds(): JSONObject = (sql.one("SELECT blob FROM model_state WHERE name = 'auto.prepared'")?.get("blob") as ByteArray?)
        ?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: JSONObject()
    private fun savePrepared(o: JSONObject) = sql.exec("INSERT OR REPLACE INTO model_state(name, version, blob) VALUES ('auto.prepared', 1, ?)", o.toString().toByteArray(Charsets.UTF_8))

    fun expirePrepared(now: Long): List<String> {
        val ids = preparedIds(); val out = ArrayList<String>()
        for (id in ids.keys().asSequence().toList()) {
            if (now - ids.optLong(id) < Agents.PREPARED_FOR) continue
            val t = sql.one("SELECT autonomy, counters, state FROM tasks WHERE id = ?", id)
            val untouched = t != null && t["autonomy"] == "ask_first" && t["state"] !in setOf("done", "cancelled") &&
                !runCatching { JSONObject(t["counters"] as String? ?: "{}").optBoolean("go") }.getOrDefault(true)
            if (untouched) { runCatching { cancelTask?.invoke(id) }; out += "prepared task expired unapproved" }
            ids.remove(id)
        }
        if (out.isNotEmpty() || ids.length() != preparedIds().length()) savePrepared(ids)
        return out
    }

    /** The earliest moment anything here needs the phone awake again. */
    fun nextWake(now: Long): Long? {
        val t = today(now)
        val times = store.all().filter { it.enabled && it.signed && it.trigger.type == "time" }.mapNotNull { it.nextAt } +
            Agents.SLOTS.filter { it.agent in agentsOn() }.flatMap { s -> (0..7L).map { t.plusDays(it) }.filter { s.day == null || it.dayOfWeek == s.day }
                .map { it.atStartOfDay(zone).toInstant().toEpochMilli() + s.at * MIN } } +
            listOfNotNull(queue.nextReminder(), queue.nextSlot(now))
        return times.filter { it > now }.minOrNull()
    }

    private fun walletNote(now: Long) {
        val d = agents.wallet(now) ?: return
        val today = today(now)
        val dated = cards().filter { it.status != "rejected" }.mapNotNull { c -> c.keyDate()?.let { c to it } }
            .filter { (_, kd) -> !kd.second.isBefore(today) && !kd.second.isAfter(today.plusDays(60)) }.sortedBy { it.second.second }
        if (dated.size == 1) dated[0].let { (c, kd) -> queue.submit("wallet_one", mapOf("card_label" to c.title.take(60), "verb" to kd.first, "date" to kd.second.toString()), now) }
        else queue.submit("wallet_many", mapOf("count" to d.count.toString()), now)
    }

    private fun walletJobs(jobs: List<AutoJob>, now: Long): List<String> {
        val out = ArrayList<String>()
        val today = today(now)
        val all = cards().filter { it.status != "rejected" }
        for (j in jobs.filter { it.enabled && it.signed && it.trigger.type == "wallet" }) {
            for (c in all) {
                val (_, date) = c.keyDate() ?: continue
                val days = java.time.temporal.ChronoUnit.DAYS.between(today, date)
                if (days < 0 || days > (j.trigger.withinDays ?: 30)) continue
                val hay = "${c.title} ${c.issuer.orEmpty()} ${c.type}".lowercase()
                if (j.trigger.words.isNotEmpty() && j.trigger.words.none { hay.contains(it.lowercase()) }) continue
                val key = "wallet:${c.id}:$date"
                if (!store.claim(j.id, key, now)) continue
                val o = act(j, FireCtx(cardId = c.id, date = date, label = c.title), now)
                store.record(j.id, key, o); out += "${j.name}: $o"
            }
        }
        return out
    }

    /** A save's card was written: save jobs (once per save) and the follow-up agent. */
    fun onSave(f: SaveFacts, now: Long): List<String> {
        val out = ArrayList<String>()
        for (j in store.all().filter { it.enabled && it.signed && it.trigger.type == "save" }) {
            if (!matches(j.trigger, f)) continue
            val key = "save:${f.id}"
            if (!store.claim(j.id, key, now)) continue
            val o = act(j, FireCtx(saveId = f.id, date = f.date, label = f.title), now)
            store.record(j.id, key, o); out += "${j.name}: $o"
        }
        if ("followup" in agentsOn() && store.claim("agent:followup", "save:${f.id}", now)) {
            val card = runCatching { agents.followUp(f.id, now) }.getOrNull()
            card?.let {
                agents.upsert(it)
                if (routines()) suggest.offer("followup", it.key, it.title, it.lines.firstOrNull().orEmpty(), null, it.priority / 100.0, now,
                    lives = it.expires - now, extra = JSONObject().put("card", it.key))
            }
            store.record("agent:followup", "save:${f.id}", card?.let { "card ${it.key}" } ?: "nothing to suggest")
        }
        return out
    }

    fun matches(t: Trigger, f: SaveFacts): Boolean {
        if (t.kinds.isNotEmpty() && f.kind !in t.kinds) return false
        if (t.sources.isNotEmpty() && f.source !in t.sources) return false
        if (t.interests.isNotEmpty() && t.interests.none { it in f.interests }) return false
        if (t.collection != null && f.collections.none { it.equals(t.collection, true) }) return false
        if (t.words.isNotEmpty()) {
            val hay = f.text.lowercase()
            if (t.words.none { w -> Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w.lowercase()) + "(?:s|es)?(?![\\p{L}\\p{N}])").containsMatchIn(hay) }) return false
        }
        return true
    }

    /**
     * New files in a picked folder: each version (name, size, modified time) fires once. The first look at a folder only
     * notes what's there. Temporary and still-growing files wait for the next look.
     */
    fun onFiles(folder: String, files: List<FileFacts>, now: Long): List<String> {
        val out = ArrayList<String>()
        val first = sql.one("SELECT 1 AS x FROM file_index WHERE folder = ?", folder) == null
        val jobs = store.all().filter { it.enabled && it.signed && it.trigger.type == "file" && it.trigger.folder == folder }
        for (f in files) {
            val n = f.name.lowercase()
            if (n.endsWith(".tmp") || n.endsWith(".part") || n.endsWith(".crdownload") || n.startsWith(".")) continue
            if (now - f.modified < 2 * MIN) continue
            val key = Jobs.sha1("${f.name}|${f.size}|${f.modified}")
            if (sql.one("SELECT 1 AS x FROM file_index WHERE folder = ? AND file_key = ?", folder, key) != null) continue
            sql.exec("INSERT INTO file_index(folder, file_key, name, size, seen) VALUES (?, ?, ?, ?, ?)", folder, key, f.name.take(200), f.size, now)
            if (first) continue
            for (j in jobs) {
                if (j.trigger.words.isNotEmpty() && j.trigger.words.none { n.contains(it.lowercase()) }) continue
                if (!store.claim(j.id, "file:$key", now)) continue
                val o = act(j, FireCtx(label = j.trigger.folderLabel ?: "a folder"), now)
                store.record(j.id, "file:$key", o); out += "${j.name}: $o"
            }
        }
        return out
    }

    /** "Run now": the action once, as a test, with the newest thing the job would have reacted to. */
    fun runNow(id: String, now: Long, newestSave: () -> SaveFacts?): String {
        val j = store.get(id) ?: return "This job is gone."
        if (!j.signed) return "Not signed on this phone: review and sign it first."
        val ctx = when (j.trigger.type) {
            "save" -> newestSave()?.let { FireCtx(saveId = it.id, date = it.date, label = it.title) } ?: return "There is no save to test with yet."
            "wallet" -> cards().filter { it.status != "rejected" }.mapNotNull { c -> c.keyDate()?.let { c to it.second } }.minByOrNull { it.second }
                ?.let { (c, d) -> FireCtx(cardId = c.id, date = d, label = c.title) } ?: return "No Wallet card has a date to test with."
            "file" -> FireCtx(label = j.trigger.folderLabel ?: "a folder")
            else -> FireCtx()
        }
        val key = "test:$now"
        store.claim(j.id, key, now)
        val o = "test: " + act(j, ctx, now)
        store.record(j.id, key, o)
        return o
    }

    /** Carries out a job's action once. Returns what happened, for its history. */
    fun act(j: AutoJob, ctx: FireCtx, now: Long): String {
        if (j.flags.allThree) { queue.submit("needs_you", mapOf("job_name" to j.name.take(60)), now); return "blocked by the Rule of Two" }
        val asleep = if (ctx.asleep) " (late: the phone was asleep)" else ""
        val a = j.action
        val open = when { ctx.cardId != null -> "WALLET"; else -> "FOR_YOU" }
        val ref = ctx.saveId?.let { "save:$it" } ?: ctx.cardId?.let { "card:$it" }
        return when (a.type) {
            "notify" -> when {
                j.trigger.type == "file" -> if (queue.submit("file", mapOf("file_label" to (ctx.label ?: "a folder").take(60), "job_name" to j.name.take(60)), now)) "queued for the next delivery" else "not shown: the label didn't fit"
                j.trigger.type == "save" && store.count(j.id, "notified", dayStart(now)) >= SAVE_NOTIFY_PER_DAY -> "ran quietly (20 notifications today already)"
                else -> {
                    val text = (a.message ?: Jobs.whatText(a).replaceFirstChar { it.uppercase() }) + when {
                        ctx.cardId != null && ctx.date != null -> " · ${ctx.label} on ${CardView.show(ctx.date.toString())}"
                        ctx.saveId != null -> " · from a save of yours"
                        else -> ""
                    } + asleep
                    poster.post(Note(noteId("job:${j.id}:$now"), "jobs", j.name, text, open = open, ref = ref)); "notified"
                }
            }
            "remind" -> {
                val days = (a.days ?: 0).toLong()
                val base = ctx.date
                val atDay = when { a.before && base != null -> base.minusDays(days); else -> today(now).plusDays(days) }
                var at = atDay.atTime(LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
                if (at < now) at = now + MIN
                val text = (a.message ?: j.name) + (ctx.date?.let { " · ${ctx.label ?: "it"} is on ${CardView.show(it.toString())}" } ?: "")
                queue.remind(j.name, text, at, ref, now)
                "reminder set for ${CardView.show(LocalDate.ofInstant(Instant.ofEpochMilli(at), zone).toString())}"
            }
            "brief" -> {
                val c = agents.brief(now); agents.upsert(c)
                poster.post(Note(noteId("brief:$now"), "jobs", j.name, "Your brief is ready: ${c.count} things today$asleep")); "brief written"
            }
            "agent" -> {
                val c = agents.run(a.agent ?: "digest", now)
                if (c == null) "${Agents.name(a.agent)} had nothing to say" else {
                    agents.upsert(c); poster.post(Note(noteId("agent:${c.key}"), "jobs", j.name, c.title + asleep)); "card written: ${c.title}"
                }
            }
            "collect" -> {
                val id = ctx.saveId ?: return "no save to file"
                sql.exec("INSERT OR IGNORE INTO collections(name, save_id, added) VALUES (?, ?, ?)", a.collection ?: "Saved by a job", id, now)
                "filed into “${a.collection}”"
            }
            "prepare" -> when (a.what) {
                "shopping_list", "compare" -> {
                    val c = if (a.what == "compare") agents.compare(now) else agents.shoppingList(now)
                    if (c == null) "nothing to prepare this time" else {
                        agents.upsert(c); poster.post(Note(noteId("prepared:${c.key}"), "jobs", j.name, "Ready: ${c.count} line${if (c.count == 1) "" else "s"}$asleep")); "prepared: ${c.title}"
                    }
                }
                else -> {
                    val id = runCatching { prepareTask?.invoke(a.message ?: j.name, a.cardId ?: ctx.cardId) }.getOrNull()
                    if (id == null) "couldn't plan the task" else {
                        savePrepared(preparedIds().put(id, now))
                        poster.post(Note(noteId("task:$id"), "jobs", j.name, "Planned and waiting for your go-ahead$asleep", open = "TASKS", ref = "task:$id")); "task prepared"
                    }
                }
            }
            else -> "nothing to do"
        }
    }
}

/** Reads a save the way triggers need it. [interestsOf] maps words to interest ids (the brain's taxonomy, on the phone). */
fun saveFacts(sql: Sql, saveId: Long, interestsOf: (String) -> List<String>): SaveFacts? {
    val r = sql.rows("""SELECT s.id, i.title, i.url, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id
        LEFT JOIN cards c ON c.save_id = s.id WHERE s.id = ?""", saveId).firstOrNull() ?: return null
    val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
    val url = (r["url"] as String?).orEmpty().lowercase()
    val source = when { "instagram.com" in url -> "instagram"; "youtube.com" in url || "youtu.be" in url -> "youtube"; else -> "web" }
    val tags = card?.optJSONArray("tags")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
    val text = listOf((r["card_text"] as String?).orEmpty(), (r["title"] as String?).orEmpty(), card?.optString("title").orEmpty(),
        card?.optString("summary").orEmpty(), tags).filter { it.isNotBlank() }.joinToString(" \n")
    val fields = card?.optJSONObject("fields")
    val date = listOf("event_date", "deadline").firstNotNullOfOrNull { k -> fields?.optJSONObject(k)?.optString("value")?.let { Dates.parse(it) } }
    val cols = sql.rows("SELECT name FROM collections WHERE save_id = ?", saveId).map { it["name"] as String }
    return SaveFacts(saveId, card?.optString("kind")?.ifBlank { null } ?: "other", text, source, interestsOf(text), cols, date,
        card?.optString("title")?.ifBlank { null } ?: (r["title"] as String?) ?: "a save")
}
