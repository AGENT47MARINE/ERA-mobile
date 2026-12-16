package app.era.tasks

import app.era.wallet.CardView
import app.era.wallet.Dates
import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

/** Something an agent wrote for For You. [actions] are offers only: an agent never pays, books, sends or deletes. */
data class AgentCard(val key: String, val agent: String, val title: String, val lines: List<String>, val priority: Int,
                     val created: Long, val expires: Long, val actions: List<AgentAction> = emptyList(), val count: Int = lines.size) {
    fun body(): String = JSONObject().put("lines", JSONArray(lines)).put("count", count)
        .put("actions", JSONArray(actions.map { JSONObject().put("label", it.label).put("kind", it.kind).put("ref", it.ref) })).toString()

    companion object {
        fun from(r: Map<String, Any?>): AgentCard {
            val b = runCatching { JSONObject(r["body_json"] as String) }.getOrDefault(JSONObject())
            val l = b.optJSONArray("lines"); val a = b.optJSONArray("actions")
            return AgentCard(r["key"] as String, r["agent"] as String, r["title"] as String,
                l?.let { x -> (0 until x.length()).map { x.optString(it) } }.orEmpty(), (r["priority"] as Number).toInt(),
                (r["created"] as Number).toLong(), (r["expires"] as Number).toLong(),
                a?.let { x -> (0 until x.length()).map { x.getJSONObject(it).let { o -> AgentAction(o.optString("label"), o.optString("kind"), o.optString("ref")) } } }.orEmpty(),
                b.optInt("count", l?.length() ?: 0))
        }
    }
}

/** kind: open_save · open_card · geo · remind_save · task_card · open_wallet · open_tasks */
data class AgentAction(val label: String, val kind: String, val ref: String)

/**
 * The five on-phone agents (PLAN.md §8E): morning brief, evening and weekly digest, save follow-ups, Wallet watch,
 * learning queue. Each reads the database and your Wallet cards, and writes a card with a key (a second brief replaces the
 * first) and an expiry. The brief's words may come from the text model, from the gathered facts only; numbers it writes
 * must be in the facts, or the rules' sentences are used.
 */
class Agents(private val sql: Sql, private val zone: ZoneId, private val cards: () -> List<CardView>, private val model: Model? = null) {
    data class Save(val id: Long, val title: String, val kind: String, val at: Long, val url: String?, val card: JSONObject?)

    companion object {
        val ALL = listOf("brief", "digest", "weekly", "followup", "wallet", "learning")
        const val PREPARED_FOR = 3 * 24 * 3600_000L      // a prepared item nobody opens expires after 3 days (R9.2)
        private const val H = 3600_000L
        private const val DAY = 24 * H
        fun name(a: String?) = when (a) {
            "brief" -> "the morning brief"; "digest" -> "the evening digest"; "weekly" -> "the weekly digest"; "followup" -> "save follow-ups"
            "wallet" -> "Wallet watch"; "learning" -> "the learning queue"; "prepared" -> "ready for you"; else -> "a helper"
        }
        fun title(a: String) = name(a).removePrefix("the ").replaceFirstChar { it.uppercase() }

        /** When each scheduled agent runs, and until when a late run still counts (minutes after midnight). */
        data class Slot(val agent: String, val at: Int, val until: Int, val day: DayOfWeek? = null)
        val SLOTS = listOf(Slot("brief", 7 * 60 + 15, 11 * 60), Slot("wallet", 8 * 60, 21 * 60), Slot("digest", 19 * 60 + 30, 23 * 60),
            Slot("weekly", 18 * 60, 23 * 60, DayOfWeek.SUNDAY), Slot("learning", 10 * 60, 21 * 60, DayOfWeek.SATURDAY))
    }

    private fun today(now: Long) = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    private fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    fun saves(since: Long, limit: Int = 200): List<Save> = sql.rows("""SELECT s.id, s.shared_at, i.title, i.url, c.json FROM saves s JOIN items i ON i.id = s.item_id
        LEFT JOIN cards c ON c.save_id = s.id WHERE s.shared_at >= ? ORDER BY s.shared_at DESC LIMIT ?""", since, limit).map { r ->
        val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
        Save((r["id"] as Number).toLong(), card?.optString("title")?.ifBlank { null } ?: (r["title"] as String?)?.ifBlank { null } ?: "A save",
            card?.optString("kind")?.ifBlank { null } ?: "other", (r["shared_at"] as Number).toLong(), r["url"] as String?, card)
    }

    private fun dated(today: LocalDate, days: Int): List<Triple<CardView, String, LocalDate>> = cards().filter { it.status != "rejected" }
        .mapNotNull { c -> c.keyDate()?.let { (v, d) -> Triple(c, v, d) } }
        .filter { (_, _, d) -> !d.isBefore(today) && ChronoUnit.DAYS.between(today, d) <= days }.sortedBy { it.third }

    private fun line(c: CardView, verb: String, d: LocalDate, today: LocalDate) =
        "${c.title}${c.issuer?.let { " ($it)" } ?: ""} $verb ${CardView.inDays(d, today)}, ${CardView.show(d.toString())}"

    // -- morning brief ------------------------------------------------------------------------------------------------

    fun brief(now: Long): AgentCard = brief(now, factsOnly = false)

    private fun brief(now: Long, factsOnly: Boolean): AgentCard {
        val today = today(now)
        val soon = dated(today, 1)
        val fortnight = dated(today, 14).filter { it !in soon }
        val saves = saves(now - 36 * H, 20)
        val waiting = sql.rows("SELECT count(*) AS n FROM task_steps WHERE state IN ('waiting_approval', 'waiting_input', 'your_turn')").first()["n"].let { (it as Number).toInt() }
        val facts = buildList {
            soon.forEach { (c, v, d) -> add(line(c, v, d, today)) }
            fortnight.take(4).forEach { (c, v, d) -> add(line(c, v, d, today)) }
            if (saves.isNotEmpty()) add("You saved ${saves.size} thing${if (saves.size == 1) "" else "s"} since yesterday morning: " + saves.take(4).joinToString("; ") { it.title })
            if (waiting > 0) add("$waiting task step${if (waiting == 1) " is" else "s are"} waiting for you")
        }
        if (factsOnly) return AgentCard("facts", "brief", "", facts, 0, now, now, emptyList())
        val next = when {
            soon.isNotEmpty() -> soon[0].let { (c, v, d) -> AgentAction("Look at ${c.title}", "open_card", c.id.toString()) to "Next: ${c.title} $v ${CardView.inDays(d, today)}." }
            fortnight.isNotEmpty() -> fortnight[0].let { (c, v, d) -> AgentAction("Make a task for ${c.title}", "task_card", c.id.toString()) to "Next: get ahead of ${c.title}, which $v ${CardView.inDays(d, today)}." }
            waiting > 0 -> AgentAction("Open Tasks", "open_tasks", "") to "Next: answer what your tasks are waiting on."
            saves.isNotEmpty() -> AgentAction("Open ${saves[0].title}", "open_save", saves[0].id.toString()) to "Next: go through what you saved."
            else -> AgentAction("Open Ask", "open_ask", "") to "Next: share something you want to come back to, and ERA will keep it."
        }
        val ruled = ruleBrief(soon.size, fortnight.size, saves.size, waiting, facts)
        val written = prepared(facts) ?: modelBrief(facts) ?: ruled
        val lines = (written.second + next.second).take(5)
        return AgentCard("brief:$today", "brief", written.first, lines, 100, now, now + 20 * H, listOf(next.first), count = soon.size + saves.size + waiting)
    }

    /** The brief's facts as they will stand at [at] (the night shift words tomorrow's brief from these). */
    fun briefFacts(at: Long): List<String> = brief(at, factsOnly = true).lines

    /**
     * Night shift (R9.5): the text model words the brief due at [at] from the facts as they will stand then. Kept
     * with a hash of those facts; the brief uses the words only if its facts are still the same. True if written.
     */
    fun briefWords(at: Long): Boolean {
        val facts = briefFacts(at)
        val w = modelBrief(facts) ?: return false
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, blob, promoted_at) VALUES ('auto.brief_words', 1, ?, ?)",
            JSONObject().put("facts", Jobs.sha1(facts.joinToString("\n"))).put("head", w.first).put("lines", JSONArray(w.second))
                .toString().toByteArray(Charsets.UTF_8), at)
        return true
    }

    private fun prepared(facts: List<String>): Pair<String, List<String>>? {
        if (facts.isEmpty()) return null
        val j = (sql.one("SELECT blob FROM model_state WHERE name = 'auto.brief_words'")?.get("blob") as ByteArray?)
            ?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: return null
        if (j.optString("facts") != Jobs.sha1(facts.joinToString("\n"))) return null
        val lines = j.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return j.optString("head").takeIf { it.isNotBlank() && lines.isNotEmpty() }?.let { it to lines }
    }

    private fun ruleBrief(soon: Int, fortnight: Int, saves: Int, waiting: Int, facts: List<String>): Pair<String, List<String>> {
        val head = when {
            soon > 0 -> "$soon Wallet date${if (soon == 1) "" else "s"} today or tomorrow"
            fortnight > 0 -> "$fortnight date${if (fortnight == 1) "" else "s"} in the next two weeks"
            saves > 0 -> "$saves new save${if (saves == 1) "" else "s"} to look at"
            waiting > 0 -> "Your tasks are waiting for you"
            else -> "A quiet day"
        }
        return head to facts.take(4).ifEmpty { listOf("Nothing is due in your Wallet in the next two weeks.") }
    }

    private fun modelBrief(facts: List<String>): Pair<String, List<String>>? {
        val model = model ?: return null
        if (facts.isEmpty()) return null
        val schema = JSONObject().put("type", "object").put("required", JSONArray(listOf("headline", "lines")))
            .put("properties", JSONObject().put("headline", JSONObject().put("type", "string").put("maxLength", 80))
                .put("lines", JSONObject().put("type", "array").put("minItems", 2).put("maxItems", 4).put("items", JSONObject().put("type", "string").put("maxLength", 160))))
        val prompt = "Write a morning brief from these facts only. A headline of at most 10 words and 2 to 4 short lines. Add nothing that isn't in the facts.\n" +
            facts.mapIndexed { i, f -> "${i + 1}. $f" }.joinToString("\n") + "\nJSON:"
        val out = runCatching { model.json(prompt, schema, 260) }.getOrNull() ?: return null
        if (out.contains("\"error\"")) return null
        val j = runCatching { JSONObject(out) }.getOrNull() ?: return null
        val head = Jobs.clean(j.optString("headline")).replace(Regex("[*_#`]"), "")
        val lines = j.optJSONArray("lines")?.let { a -> (0 until a.length()).map { Jobs.clean(a.optString(it)).replace(Regex("[*_#`]"), "") } }.orEmpty().filter { it.isNotBlank() }
        if (head.isBlank() || head.split(' ').size > 10 || lines.size !in 2..4) return null
        val src = facts.joinToString(" ")
        val nums = Regex("\\d[\\d,]*").findAll(src).map { it.value.replace(",", "") }.toSet()
        if ((listOf(head) + lines).any { s -> Regex("\\d[\\d,]*").findAll(s).any { it.value.replace(",", "") !in nums } }) return null
        return head to lines
    }

    // -- digests ------------------------------------------------------------------------------------------------------

    fun digest(now: Long, weekly: Boolean): AgentCard {
        val today = today(now)
        val since = if (weekly) dayStart(today.minusDays(6)) else dayStart(today)
        val saves = saves(since, 200)
        val changes = (sql.one("SELECT count(*) AS n FROM context_history WHERE ts >= ?", since)?.get("n") as Number?)?.toInt() ?: 0
        val dates = dated(today, if (weekly) 14 else 3)
        val byKind = saves.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }
        val lines = buildList {
            add(if (saves.isEmpty()) "No saves ${if (weekly) "this week" else "today"}." else
                "${saves.size} save${if (saves.size == 1) "" else "s"}: " + byKind.take(4).joinToString(", ") { "${it.value} ${it.key}" })
            saves.take(5).forEach { add("• ${it.title}") }
            dates.take(3).forEach { (c, v, d) -> add(line(c, v, d, today)) }
            if (changes > 0) add("$changes change${if (changes == 1) "" else "s"} to your Context Wallet")
        }
        val key = if (weekly) "weekly:${today.get(IsoFields.WEEK_BASED_YEAR)}-W${today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}" else "digest:$today"
        return AgentCard(key, if (weekly) "weekly" else "digest", if (weekly) "Your week" else "Your day", lines, if (weekly) 60 else 50, now,
            now + if (weekly) 6 * DAY else 20 * H, saves.firstOrNull()?.let { listOf(AgentAction("Open the newest", "open_save", it.id.toString())) }.orEmpty(), saves.size)
    }

    // -- save follow-ups ----------------------------------------------------------------------------------------------

    /** One next step for a save: a reminder for a dated save, a shopping list for a recipe, "Open in Maps" for a place. */
    fun followUp(saveId: Long, now: Long): AgentCard? {
        val s = sql.rows("""SELECT s.id, s.shared_at, i.title, i.url, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id
            LEFT JOIN cards c ON c.save_id = s.id WHERE s.id = ?""", saveId).firstOrNull() ?: return null
        val card = (s["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val title = card.optString("title").ifBlank { (s["title"] as String?).orEmpty() }.ifBlank { "your save" }
        val text = (s["card_text"] as String?).orEmpty()
        val fields = card.optJSONObject("fields")
        fun f(k: String) = fields?.optJSONObject(k)?.optString("value")?.takeIf { it.isNotBlank() }
        val today = today(now)
        val date = (f("event_date") ?: f("deadline"))?.let { Dates.parse(it) }?.takeIf { !it.isBefore(today) }
        val key = "followup:$saveId"
        val exp = now + 7 * DAY
        if (date != null) return AgentCard(key, "followup", "“$title” is on ${CardView.show(date.toString())}",
            listOf("${if (f("deadline") != null) "The deadline" else "It"} is ${CardView.inDays(date, today)}."), 70, now, exp,
            listOf(AgentAction("Remind me the day before", "remind_save", "$saveId:${date.minusDays(1)}"),
                AgentAction("Add to calendar", "calendar", "$date|${title.take(80)}")))
        val recipe = Regex("""\b(recipe|ingredients?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text + " " + title)
        if (recipe) {
            val items = ingredients(text)
            if (items.isNotEmpty()) return AgentCard(key, "followup", "Shopping list for “$title”", items.map { "☐ $it" }, 60, now, exp,
                listOf(AgentAction("Open the recipe", "open_save", saveId.toString())))
        }
        val places = card.optJSONArray("places")
        val place = f("place_name") ?: places?.optJSONObject(0)?.optString("name")?.ifBlank { null }
        if (place != null) {
            val city = f("city") ?: places?.optJSONObject(0)?.optString("city")?.ifBlank { null }
            val q = listOfNotNull(place, city).joinToString(", ")
            return AgentCard(key, "followup", "$place${city?.let { ", $it" } ?: ""}", listOf("From “$title”."), 55, now, exp,
                listOf(AgentAction("Open in Maps", "geo", q)))
        }
        return null
    }

    /** Lines of a recipe that look like ingredients: a quantity and a word, or a bullet. Words only, from what you shared. */
    fun ingredients(text: String): List<String> {
        val unit = """(?:g|kg|gm|grams?|ml|l|litres?|cups?|tbsp|tsp|teaspoons?|tablespoons?|pinch|cloves?|pieces?|nos?|inch)"""
        val lines = text.split(Regex("[\\n•·|]|\\s-\\s")).map { it.trim().trimStart('-', '*', '–').trim() }
        return lines.filter { l -> l.length in 3..60 && (Regex("""^\d+(?:[./]\d+)?\s*$unit?\b""", RegexOption.IGNORE_CASE).containsMatchIn(l) ||
            Regex("""\b\d+(?:[./]\d+)?\s*$unit\b""", RegexOption.IGNORE_CASE).containsMatchIn(l)) }.distinct().take(15)
    }

    // -- prepared from your saves (R9.2) ---------------------------------------------------------------------------------

    /** One shopping list from the recipes saved in the last 7 days: each ingredient line once, with the recipe it's from. */
    fun shoppingList(now: Long): AgentCard? {
        val rows = sql.rows("""SELECT s.id, i.title, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id LEFT JOIN cards c ON c.save_id = s.id
            WHERE s.shared_at >= ? ORDER BY s.shared_at DESC LIMIT 60""", now - 7 * DAY)
        val seen = HashSet<String>(); val lines = ArrayList<String>(); var recipes = 0; var first: Long? = null
        for (r in rows) {
            val text = (r["card_text"] as String?).orEmpty()
            val items = ingredients(text)
            if (items.isEmpty()) continue
            recipes++; if (first == null) first = (r["id"] as Number).toLong()
            items.forEach { if (seen.add(it.lowercase().replace(Regex("\\s+"), " "))) lines += "☐ $it" }
        }
        if (lines.isEmpty()) return null
        return AgentCard("prepared:shopping:${today(now)}", "prepared", "Shopping list from $recipes recipe${if (recipes == 1) "" else "s"} you saved this week",
            lines.take(30), 90, now, now + PREPARED_FOR, listOfNotNull(first?.let { AgentAction("Open the newest recipe", "open_save", it.toString()) }), lines.size)
    }

    /** The products saved in the last 30 days, side by side: name, price and where, from each card's own fields. */
    fun compare(now: Long): AgentCard? {
        val p = saves(now - 30 * DAY, 300).filter { it.kind == "product" }
        if (p.size < 2) return null
        fun f(s: Save, k: String) = s.card?.optJSONObject("fields")?.optJSONObject(k)?.optString("value")?.takeIf { it.isNotBlank() }
        val lines = p.take(8).map { s -> listOfNotNull(s.title, f(s, "price"), f(s, "organiser"), f(s, "deadline")?.let { "until $it" }).joinToString(" · ") }
        return AgentCard("prepared:compare:${today(now)}", "prepared", "${p.size} products you saved, side by side", lines, 85, now, now + PREPARED_FOR,
            listOf(AgentAction("Open the newest", "open_save", p[0].id.toString())), p.size)
    }

    // -- Wallet watch and learning queue --------------------------------------------------------------------------------

    fun wallet(now: Long): AgentCard? {
        val today = today(now)
        val d = dated(today, 60)
        if (d.isEmpty()) return null
        return AgentCard("wallet:$today", "wallet", "${d.size} Wallet date${if (d.size == 1) "" else "s"} in the next 60 days",
            d.take(6).map { (c, v, x) -> line(c, v, x, today) }, 80, now, now + DAY,
            listOf(AgentAction("Make a task for ${d[0].first.title}", "task_card", d[0].first.id.toString()), AgentAction("Open the Wallet", "open_wallet", "")), d.size)
    }

    fun learning(now: Long): AgentCard? {
        val today = today(now)
        val l = saves(now - 45 * DAY, 300).filter { it.kind == "learning" }
        if (l.isEmpty()) return null
        return AgentCard("learning:${today.get(IsoFields.WEEK_BASED_YEAR)}-W${today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}", "learning",
            "${l.size} thing${if (l.size == 1) "" else "s"} you meant to learn", l.take(5).map { "• ${it.title}" } +
                "Pick one for this weekend: the oldest is from ${CardView.show(LocalDate.ofInstant(Instant.ofEpochMilli(l.last().at), zone).toString())}.",
            40, now, now + 7 * DAY, listOf(AgentAction("Start with ${l.last().title}", "open_save", l.last().id.toString())), l.size)
    }

    fun run(agent: String, now: Long): AgentCard? = when (agent) {
        "brief" -> brief(now); "digest" -> digest(now, false); "weekly" -> digest(now, true)
        "wallet" -> wallet(now); "learning" -> learning(now)
        "followup" -> saves(0, 1).firstOrNull()?.let { followUp(it.id, now) }
        else -> null
    }

    // -- cards ----------------------------------------------------------------------------------------------------------

    fun upsert(c: AgentCard) = sql.exec("INSERT OR REPLACE INTO agent_cards(key, agent, title, body_json, priority, created, expires) VALUES (?, ?, ?, ?, ?, ?, ?)",
        c.key, c.agent, c.title, c.body(), c.priority, c.created, c.expires)

    fun active(now: Long): List<AgentCard> = sql.rows("SELECT * FROM agent_cards WHERE expires > ? ORDER BY priority DESC, created DESC LIMIT 20", now).map(AgentCard::from)

    fun get(key: String, now: Long): AgentCard? = sql.rows("SELECT * FROM agent_cards WHERE key = ? AND expires > ?", key, now).firstOrNull()?.let(AgentCard::from)

    fun dismiss(key: String) = sql.exec("DELETE FROM agent_cards WHERE key = ?", key)
}
