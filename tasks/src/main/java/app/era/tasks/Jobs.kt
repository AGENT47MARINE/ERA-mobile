package app.era.tasks

import app.era.wallet.SaveCards
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

/*
 * Automations (PLAN.md §8E, R8.1–R8.4; SYSTEM-DESIGN.md §3.6): a job is a trigger and an action, with your own words kept
 * beside them. Rules read the structure; the text model may fill only a name or a message. Every field is rebuilt from known
 * values ([Jobs.bound]) and the fixed fields are signed with the Keystore key `era.jobs`; a job whose signature fails never runs.
 */

/** When a job fires. [type] is time · save · wallet · file. */
data class Trigger(
    val type: String,
    val every: String? = null,              // time: once · day · weekday · week · month
    val at: String? = null,                 // time: "HH:mm"
    val days: List<Int> = emptyList(),      // time/week: ISO days 1 (Mon) – 7 (Sun)
    val dayOfMonth: Int? = null,            // time/month: 1–31 (31 means the last day of shorter months)
    val date: String? = null,               // time/once: yyyy-MM-dd
    val kinds: List<String> = emptyList(),  // save: card kinds
    val interests: List<String> = emptyList(), // save: interest ids
    val words: List<String> = emptyList(),  // save, wallet, file: any of these words
    val collection: String? = null,         // save: only saves in this collection
    val sources: List<String> = emptyList(),// save: instagram · youtube · web
    val withinDays: Int? = null,            // wallet: a key date within this many days
    val folder: String? = null,             // file: the folder's tree URI (from the system picker)
    val folderLabel: String? = null,        // file: the folder's name, as you picked it
) {
    fun json(): JSONObject = JSONObject().put("type", type).also { o ->
        every?.let { o.put("every", it) }; at?.let { o.put("at", it) }; if (days.isNotEmpty()) o.put("days", JSONArray(days))
        dayOfMonth?.let { o.put("day_of_month", it) }; date?.let { o.put("date", it) }
        if (kinds.isNotEmpty()) o.put("kinds", JSONArray(kinds)); if (interests.isNotEmpty()) o.put("interests", JSONArray(interests))
        if (words.isNotEmpty()) o.put("words", JSONArray(words)); collection?.let { o.put("collection", it) }
        if (sources.isNotEmpty()) o.put("sources", JSONArray(sources)); withinDays?.let { o.put("within_days", it) }
        folder?.let { o.put("folder", it) }; folderLabel?.let { o.put("folder_label", it) }
    }

    companion object {
        private fun JSONObject.strs(k: String) = optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        private fun JSONObject.str(k: String) = if (has(k) && !isNull(k)) optString(k) else null
        private fun JSONObject.int(k: String) = if (has(k) && !isNull(k)) optInt(k) else null
        fun from(o: JSONObject) = Trigger(o.optString("type"), o.str("every"), o.str("at"),
            o.optJSONArray("days")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty(), o.int("day_of_month"), o.str("date"),
            o.strs("kinds"), o.strs("interests"), o.strs("words"), o.str("collection"), o.strs("sources"), o.int("within_days"),
            o.str("folder"), o.str("folder_label"))
    }
}

/** What a job does. [type] is notify · remind · brief · agent · collect · prepare (R9.2: makes something ready and stops). */
data class Action(
    val type: String,
    val message: String? = null,
    val days: Int? = null,                  // remind: how many days
    val before: Boolean = false,            // remind: before the save's or card's date (else that many days later)
    val agent: String? = null,              // agent: one of [Agents.ALL]
    val collection: String? = null,         // collect: the collection's name
    val what: String? = null,               // prepare: task · shopping_list · compare
    val cardId: Long? = null,               // prepare/task: the Wallet card the task is about ([message] is the goal)
) {
    fun json(): JSONObject = JSONObject().put("type", type).also { o ->
        message?.let { o.put("message", it) }; days?.let { o.put("days", it) }; if (before) o.put("before", true)
        agent?.let { o.put("agent", it) }; collection?.let { o.put("collection", it) }
        what?.let { o.put("what", it) }; cardId?.let { o.put("card", it) }
    }

    companion object {
        fun from(o: JSONObject) = Action(o.optString("type"), o.optString("message").ifBlank { null },
            if (o.has("days")) o.optInt("days") else null, o.optBoolean("before"), o.optString("agent").ifBlank { null },
            o.optString("collection").ifBlank { null }, o.optString("what").ifBlank { null }, if (o.has("card")) o.optLong("card") else null)
    }
}

/** The Rule of Two (R8.6): at most two of untrusted input, your other private data, acting outside the phone. */
data class Flags(val untrusted: Boolean, val privateData: Boolean, val outside: Boolean) {
    val allThree get() = untrusted && privateData && outside
    fun json(): JSONObject = JSONObject().put("untrusted", untrusted).put("private_data", privateData).put("outside", outside)

    companion object {
        fun of(t: Trigger, a: Action) = Flags(untrusted = true, privateData = a.type in setOf("brief", "agent", "prepare"), outside = false)
        fun from(o: JSONObject) = Flags(o.optBoolean("untrusted"), o.optBoolean("private_data"), o.optBoolean("outside"))
    }
}

data class AutoJob(
    val id: String, val request: String, val name: String, val trigger: Trigger, val action: Action, val flags: Flags,
    val created: Long, val enabled: Boolean = true, val nextAt: Long? = null, val lastResult: String? = null,
    val signed: Boolean = false,
)

/** The job parser's answer: a job to preview, or why the words couldn't be read. */
sealed interface Parsed {
    data class Job(val job: AutoJob, val by: String, val notes: List<String>) : Parsed
    data class No(val why: String) : Parsed
}

object Jobs {
    val KINDS = SaveCards.KINDS.toSet()
    val SOURCES = setOf("instagram", "youtube", "web")
    const val NAME_MAX = 60
    const val MESSAGE_MAX = 200
    const val WORDS_MAX = 6
    const val WORD_MAX = 40
    private val I = RegexOption.IGNORE_CASE

    // -- words → job --------------------------------------------------------------------------------------------------

    private val FILE = Regex("""\b(new file|a file|files?|pdfs?|downloads?|document arrives|appears in|lands in|added to (?:the|my) \w+ folder)\b""", I)
    private val WALLET = Regex("""\b(expir\w*|due|renew\w*|wallet)\b""", I)
    private val SAVE = Regex("""\b(when(?:ever)? i (?:save|share)|every (?:time i )?save|each save|new save|i save|i share|saved? (?:a|an|any) )""", I)
    private val TIMEY = Regex("""\b(every|each|daily|weekly|monthly|weekdays?|weekends?|tomorrow|today|tonight|at \d|\d{1,2}(?::\d{2})? ?(?:am|pm)|morning|evening|night|noon|on the \d|on \d{1,2} \w+|mondays?|tuesdays?|wednesdays?|thursdays?|fridays?|saturdays?|sundays?)\b""", I)

    private val JOBLIKE = Regex("""^\s*(every|each|daily|weekly|monthly|on weekdays|on the \d|when(?:ever)? (?:i save|i share|a new file|a file|a pdf|any|my|a card|a bill|something)|if a new file)\b|\b(remind|tell|notify) me every\b""", I)

    /** Whether words typed in Ask read like an automation ("every weekday at 9, brief me"), to offer making one. */
    fun looksLikeJob(q: String) = JOBLIKE.containsMatchIn(q)

    fun parse(request: String, now: Long, zone: ZoneId, model: Model? = null): Parsed {
        val q = clean(request).take(400)
        if (q.length < 4) return Parsed.No("Say what should happen and when, for example: every weekday at 9, brief me.")
        val ql = q.lowercase()
        val notes = ArrayList<String>()
        val action0 = action(q)
        val trigger = when {
            SAVE.containsMatchIn(q) -> saveTrigger(q)
            FILE.containsMatchIn(q) && !TIMEY.containsMatchIn(ql.replace(Regex("""\bin \d+ days\b"""), "")) -> fileTrigger(q)
            WALLET.containsMatchIn(q) && Regex("""\b(within|before|when|in the next)\b""", I).containsMatchIn(q) && !Regex("""\bevery\b""", I).containsMatchIn(q) -> walletTrigger(q)
            TIMEY.containsMatchIn(q) || action0.type in setOf("brief", "agent") -> timeTrigger(q, now, zone)
            else -> return Parsed.No("I couldn't tell when this should happen. Add a time (\"every day at 8\"), \"when I save…\", \"when a card is due within 30 days\" or \"when a new file appears\".")
        }
        var action = action0
        if (action.type == "collect" && trigger.type != "save") { action = Action("notify", action.message); notes += "Filing into a collection works only for saves, so this job will notify you instead." }
        if (action.type == "prepare" && trigger.type !in setOf("time", "wallet")) { action = Action("notify", action.message); notes += "Preparing something works on a schedule or a Wallet date, so this job will notify you instead." }
        if (trigger.type == "file" && action.type !in setOf("notify", "remind")) { action = Action("notify", action.message); notes += "A new file can only notify or remind you." }
        var name = nameFor(q, trigger, action)
        var by = "rules"
        // the text model may fill only what the rules couldn't: a message for notify/remind
        if (model != null && action.type in setOf("notify", "remind") && action.message == null) {
            val schema = JSONObject().put("type", "object").put("required", JSONArray(listOf("name", "message")))
                .put("properties", JSONObject().put("name", JSONObject().put("type", "string").put("maxLength", NAME_MAX))
                    .put("message", JSONObject().put("type", "string").put("maxLength", MESSAGE_MAX)))
            runCatching { model.json("Give a short name (under 8 words) and the notification message for this automation. Use the person's words.\nRequest: $q\nJSON:", schema, 120) }
                .getOrNull()?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { j ->
                    j.optString("message").let(::clean).takeIf { it.length >= 3 }?.let { action = action.copy(message = it); by = "rules + text model (message)" }
                    j.optString("name").let(::clean).takeIf { it.length >= 3 }?.let { name = it }
                }
        }
        val job = bound(AutoJob(UUID.randomUUID().toString(), q, name, trigger, action, Flags.of(trigger, action), now), now, zone)
        return Parsed.Job(job, by, notes)
    }

    private fun action(q: String): Action {
        val quoted = Regex("[\"“]([^\"”]{3,200})[\"”]").find(q)?.groupValues?.get(1)
        Regex("""\b(?:file|put|add|move|keep)\b.*?\b(?:in|into|to)\s+(?:my |the |a )?(?:\"|“)?([\p{L}\p{N} '&-]{2,40}?)(?:\"|”)?\s+(?:collection|list|folder)\b""", I).find(q)?.let {
            return Action("collect", collection = clean(it.groupValues[1]).replaceFirstChar { c -> c.uppercase() })
        }
        if (Regex("""\b(prepare|make|build|get ready)\b.*\bshopping list\b|\bshopping list\b.*\b(ready|prepared)\b""", I).containsMatchIn(q)) return Action("prepare", what = "shopping_list")
        if (Regex("""\b(compare|comparison of)\b.*\b(products?|things i saved|saves)\b""", I).containsMatchIn(q)) return Action("prepare", what = "compare")
        if (Regex("""\bbrief\b|\bmorning (summary|update)\b""", I).containsMatchIn(q)) return Action("brief")
        Regex("""\b(digest|summary|round-?up|recap)\b""", I).find(q)?.let { return Action("agent", agent = if (Regex("""\bweek""", I).containsMatchIn(q)) "weekly" else "digest") }
        if (Regex("""\b(learning queue|things to learn|what to learn|courses? i saved)\b""", I).containsMatchIn(q)) return Action("agent", agent = "learning")
        if (Regex("""\b(what'?s (due|expiring)|wallet watch|check my wallet)\b""", I).containsMatchIn(q)) return Action("agent", agent = "wallet")
        if (Regex("""\bremind\b""", I).containsMatchIn(q)) {
            val before = Regex("""(\d{1,3}) days? before""", I).find(q)
            val after = Regex("""(?:in|after) (\d{1,3}) days?|(\d{1,3}) days? later""", I).find(q)
            val msg = quoted ?: Regex("""\bremind me (?:to|about|that) (.{3,200}?)(?:\s+(?:every|each|at|on|when|in \d|\d+ days?)\b|[.!]?$)""", I).find(q)?.groupValues?.get(1)
            return when {
                before != null -> Action("remind", msg?.let(::clean), before.groupValues[1].toInt(), before = true)
                after != null -> Action("remind", msg?.let(::clean), (after.groupValues[1].ifBlank { after.groupValues[2] }).toInt())
                else -> Action("remind", msg?.let(::clean), 0)
            }
        }
        val msg = quoted ?: Regex("""\b(?:tell me|notify me|let me know|ping me|alert me|say)\b(?: (?:to|that|about))? (.{3,200}?)(?:\s+(?:every|each|at|on|when)\b|[.!]?$)""", I).find(q)?.groupValues?.get(1)
        return Action("notify", msg?.let(::clean)?.takeIf { it.length >= 3 })
    }

    private fun unquoted(q: String) = q.replace(Regex("[\"“][^\"”]*[\"”]"), " ").replace(Regex("""\b(?:tell|notify|remind) me\b.*$""", I), " ")

    private fun saveTrigger(q0: String): Trigger {
        val q = unquoted(q0)
        val ql = q.lowercase()
        val kinds = buildList {
            if (Regex("""\brecipes?|food|caf[eé]s?|restaurants?\b""").containsMatchIn(ql)) add("food")
            if (Regex("""\bplaces?|spots?\b""").containsMatchIn(ql)) add("place")
            if (Regex("""\bevents?|concerts?|gigs?\b""").containsMatchIn(ql)) add("event")
            if (Regex("""\bjobs?|openings?\b""").containsMatchIn(ql)) add("job")
            if (Regex("""\bproducts?|things? to buy|shopping\b""").containsMatchIn(ql)) add("product")
            if (Regex("""\bcourses?|tutorials?|learning|lessons?\b""").containsMatchIn(ql)) add("learning")
            if (Regex("""\btrips?|itinerar\w+|travel\b""").containsMatchIn(ql)) add("itinerary")
            if (Regex("""\bstays?|hotels?|hostels?\b""").containsMatchIn(ql)) add("stay")
        }
        val sources = buildList {
            if (Regex("""\b(instagram|insta|reels?)\b""").containsMatchIn(ql)) add("instagram")
            if (Regex("""\b(youtube|yt)\b""").containsMatchIn(ql)) add("youtube")
        }
        val words = Regex("""\b(?:about|mentioning|with|containing|on)\s+(?:\"|“)?([\p{L}\p{N}][\p{L}\p{N} &'-]{1,39}?)(?:\"|”)?(?=,|\.|$|\s+(?:to|into|in|from|then|remind|tell|notify|file|put|add)\b)""", RegexOption.IGNORE_CASE)
            .findAll(q).map { clean(it.groupValues[1]) }.filter { w -> w.lowercase() !in setOf("instagram", "youtube", "it", "them", "my") }.toList()
        val collection = Regex("""\bsaves? in (?:my )?(?:\"|“)?([\p{L}\p{N} '&-]{2,40}?)(?:\"|”)? collection\b""", RegexOption.IGNORE_CASE).find(q)?.groupValues?.get(1)?.let(::clean)
        return Trigger("save", kinds = kinds, words = words, sources = sources, collection = collection)
    }

    private fun walletTrigger(q: String): Trigger {
        val n = Regex("""(?:within|in the next|in|before)\s+(\d{1,3})\s+(day|week|month)s?""", I).find(q)?.let { m ->
            m.groupValues[1].toInt() * when (m.groupValues[2].lowercase()) { "week" -> 7; "month" -> 30; else -> 1 }
        } ?: 30
        val words = Regex("""\b(insurance|policy|passport|licen[cs]e|pan|aadhaa?r|bill|rent|emi|loan|card|visa|warranty|subscription|ticket)\b""", I)
            .findAll(q).map { it.value.lowercase() }.filter { it != "card" }.distinct().toList()
        return Trigger("wallet", withinDays = n, words = words)
    }

    private fun fileTrigger(q: String): Trigger {
        val words = buildList {
            Regex("""\b(pdf|docx?|xlsx?|csv|jpe?g|png|zip)s?\b""", I).findAll(q).forEach { add(it.groupValues[1].lowercase()) }
            Regex("""\b(?:named|called|with|containing|about)\s+(?:\"|“)?([\p{L}\p{N}_ .-]{2,40}?)(?:\"|”)?(?=,|\.|$|\s+(?:in|appears|arrives|lands|to|then)\b)""", I)
                .findAll(q).forEach { add(clean(it.groupValues[1])) }
        }.distinct()
        val label = Regex("""\b(?:in|to)\s+(?:my |the )?([\p{L}\p{N} _-]{2,30}?)\s+folder\b""", I).find(q)?.groupValues?.get(1)?.let(::clean)
        return Trigger("file", words = words, folderLabel = label)
    }

    private val DOW = DayOfWeek.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() }

    fun timeTrigger(q: String, now: Long, zone: ZoneId): Trigger {
        val ql = q.lowercase()
        val at = timeOf(ql)
        val days = DOW.filterKeys { Regex("\\b${it}s?\\b").containsMatchIn(ql) }.values.map { it.value }.sorted()
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        Regex("""\bon the (\d{1,2})(?:st|nd|rd|th)?\b|\b(\d{1,2})(?:st|nd|rd|th) of (?:each|every) month\b""").find(ql)?.let { m ->
            return Trigger("time", every = "month", at = at, dayOfMonth = (m.groupValues[1].ifBlank { m.groupValues[2] }).toInt())
        }
        return when {
            Regex("""\b(weekdays?|every working day|mon(?:day)?\s*(?:-|to)\s*fri(?:day)?)\b""").containsMatchIn(ql) -> Trigger("time", every = "weekday", at = at)
            Regex("""\bweekends?\b""").containsMatchIn(ql) -> Trigger("time", every = "week", at = at, days = listOf(6, 7))
            days.isNotEmpty() && Regex("""\b(every|each|on)\b""").containsMatchIn(ql) && !Regex("""\b(next|this) \w+day\b""").containsMatchIn(ql) -> Trigger("time", every = "week", at = at, days = days)
            Regex("""\b(every week|weekly|each week)\b""").containsMatchIn(ql) -> Trigger("time", every = "week", at = at, days = listOf(if (days.isNotEmpty()) days[0] else 7))
            Regex("""\b(every month|monthly|each month)\b""").containsMatchIn(ql) -> Trigger("time", every = "month", at = at, dayOfMonth = 1)
            Regex("""\btomorrow\b""").containsMatchIn(ql) -> Trigger("time", every = "once", at = at, date = today.plusDays(1).toString())
            Regex("""\b(today|tonight)\b""").containsMatchIn(ql) -> Trigger("time", every = "once", at = at, date = today.toString())
            onDate(ql, today) != null -> Trigger("time", every = "once", at = at, date = onDate(ql, today).toString())
            days.isNotEmpty() -> Trigger("time", every = "once", at = at, date = today.with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.of(days[0]))).toString())
            else -> Trigger("time", every = "day", at = at)
        }
    }

    private fun timeOf(ql: String): String {
        Regex("""\b(\d{1,2})(?::|\.)(\d{2})\s*(am|pm)?\b""").find(ql)?.let { m -> return hm(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3]) }
        Regex("""\b(\d{1,2})\s*(am|pm)\b""").find(ql)?.let { m -> return hm(m.groupValues[1].toInt(), 0, m.groupValues[2]) }
        Regex("""\bat (\d{1,2})\b(?! days?)""").find(ql)?.let { m ->
            val h = m.groupValues[1].toInt()
            val pm = Regex("""\b(evening|night|afternoon|tonight)\b""").containsMatchIn(ql)
            return hm(if (pm && h in 1..11) h + 12 else h, 0, "")
        }
        return when {
            "noon" in ql || "lunch" in ql -> "12:00"
            "afternoon" in ql -> "15:00"
            "evening" in ql -> "19:00"
            "night" in ql || "tonight" in ql -> "21:00"
            "morning" in ql -> "08:00"
            else -> "09:00"
        }
    }

    private fun hm(h0: Int, m: Int, ampm: String): String {
        var h = h0
        if (ampm == "pm" && h in 1..11) h += 12
        if (ampm == "am" && h == 12) h = 0
        return "%02d:%02d".format(h.coerceIn(0, 23), m.coerceIn(0, 59))
    }

    private val MONTHS = java.time.Month.entries.flatMap { mo -> listOf(mo.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() to mo, mo.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase() to mo) }.toMap()
    private fun onDate(ql: String, today: LocalDate): LocalDate? {
        Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""").find(ql)?.let { return runCatching { LocalDate.parse(it.value) }.getOrNull() }
        Regex("""\bon (\d{1,2}) ([a-z]{3,9})\b|\bon ([a-z]{3,9}) (\d{1,2})\b""").find(ql)?.let { m ->
            val d = (m.groupValues[1].ifBlank { m.groupValues[4] }).toIntOrNull() ?: return null
            val mo = MONTHS[(m.groupValues[2].ifBlank { m.groupValues[3] })] ?: return null
            var date = runCatching { LocalDate.of(today.year, mo, d) }.getOrNull() ?: return null
            if (date.isBefore(today)) date = date.plusYears(1)
            return date
        }
        return null
    }

    private fun nameFor(q: String, t: Trigger, a: Action): String {
        val base = when (a.type) {
            "brief" -> "Morning brief"
            "agent" -> Agents.name(a.agent)
            "collect" -> "File into ${a.collection}"
            "prepare" -> when (a.what) { "shopping_list" -> "Shopping list from my recipes"; "compare" -> "Compare the products I saved"; else -> a.message ?: "Prepare a task" }
            "remind" -> a.message?.let { "Remind: $it" } ?: "Reminder"
            else -> a.message ?: q
        }
        return clean(base).take(NAME_MAX).replaceFirstChar { it.uppercase() }
    }

    // -- bounding: every field rebuilt from known values --------------------------------------------------------------

    fun clean(s: String?): String = s.orEmpty().replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").replace(Regex("\\s+"), " ").trim()

    fun bound(j: AutoJob, now: Long, zone: ZoneId): AutoJob {
        val t0 = j.trigger
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        fun words(l: List<String>) = l.map { clean(it).take(WORD_MAX) }.filter { it.length >= 2 }.distinctBy { it.lowercase() }.take(WORDS_MAX)
        val at = t0.at?.takeIf { Regex("""^([01]\d|2[0-3]):[0-5]\d$""").matches(it) } ?: "09:00"
        val t = when (t0.type) {
            "time" -> {
                val every = t0.every?.takeIf { it in setOf("once", "day", "weekday", "week", "month") } ?: "day"
                val date = if (every == "once") (t0.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today.plusDays(1))
                    .let { d -> if (d.isBefore(today.minusDays(1)) || d.isAfter(today.plusYears(2))) today.plusDays(1) else d }.toString() else null
                Trigger("time", every, at, if (every == "week") t0.days.filter { it in 1..7 }.distinct().sorted().ifEmpty { listOf(7) } else emptyList(),
                    if (every == "month") (t0.dayOfMonth ?: 1).coerceIn(1, 31) else null, date)
            }
            "save" -> Trigger("save", kinds = t0.kinds.filter { it in KINDS }.distinct(), interests = t0.interests.map { clean(it).take(40) }.filter { it.isNotBlank() }.take(WORDS_MAX),
                words = words(t0.words), collection = t0.collection?.let { clean(it).take(WORD_MAX) }?.ifBlank { null }, sources = t0.sources.filter { it in SOURCES }.distinct())
            "wallet" -> Trigger("wallet", withinDays = (t0.withinDays ?: 30).coerceIn(0, 365), words = words(t0.words))
            "file" -> Trigger("file", words = words(t0.words), folder = t0.folder?.takeIf { it.startsWith("content://") }?.take(500),
                folderLabel = t0.folderLabel?.let { clean(it).take(NAME_MAX) }?.ifBlank { null })
            else -> Trigger("time", every = "day", at = at)
        }
        val a0 = j.action
        var a = when (a0.type) {
            "notify" -> Action("notify", a0.message?.let { clean(it).take(MESSAGE_MAX) }?.ifBlank { null })
            "remind" -> Action("remind", a0.message?.let { clean(it).take(MESSAGE_MAX) }?.ifBlank { null }, (a0.days ?: 0).coerceIn(0, 365),
                a0.before && t.type in setOf("save", "wallet"))
            "brief" -> Action("brief")
            "agent" -> Action("agent", agent = a0.agent?.takeIf { it in Agents.ALL } ?: "digest")
            "collect" -> Action("collect", collection = a0.collection?.let { clean(it).take(WORD_MAX) }?.ifBlank { null } ?: "Saved by a job")
            "prepare" -> when (a0.what) {
                "shopping_list", "compare" -> Action("prepare", what = a0.what)
                "task" -> a0.message?.let { clean(it).take(MESSAGE_MAX) }?.takeIf { it.length >= 4 }?.let { Action("prepare", it, what = "task", cardId = a0.cardId?.takeIf { c -> c > 0 }) } ?: Action("notify", null)
                else -> Action("notify", null)
            }
            else -> Action("notify", null)
        }
        if (a.type == "prepare" && t.type !in setOf("time", "wallet")) a = Action("notify", a.message)
        if (t.type == "file" && a.type !in setOf("notify", "remind")) a = Action("notify", a.message)
        if (a.type == "collect" && t.type != "save") a = Action("notify", null)
        val name = clean(j.name).take(NAME_MAX).ifBlank { "Automation" }
        return j.copy(request = clean(j.request).take(400), name = name, trigger = t, action = a, flags = Flags.of(t, a))
    }

    // -- signing ------------------------------------------------------------------------------------------------------

    /** The signed bytes: canonical JSON (sorted keys) of request, name, trigger, action, created and flags. */
    fun canonical(j: AutoJob): ByteArray = canon(JSONObject().put("request", j.request).put("name", j.name).put("trigger", j.trigger.json())
        .put("action", j.action.json()).put("created", j.created).put("flags", j.flags.json())).toByteArray(Charsets.UTF_8)

    fun canon(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> v.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + canon(v.opt(k)) }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canon(v.opt(it)) }
        is String -> JSONObject.quote(v)
        is Boolean, is Int, is Long -> v.toString()
        is Number -> JSONObject.numberToString(v)
        else -> JSONObject.quote(v.toString())
    }

    // -- describing ---------------------------------------------------------------------------------------------------

    fun describe(j: AutoJob): String = "${whenText(j.trigger)}: ${whatText(j.action)}."

    fun whenText(t: Trigger): String = when (t.type) {
        "time" -> when (t.every) {
            "once" -> "On ${t.date?.let { LocalDate.parse(it).let { d -> "${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${d.year}" } }} at ${t.at}"
            "weekday" -> "Every weekday at ${t.at}"
            "week" -> "Every ${t.days.joinToString(" and ") { DayOfWeek.of(it).getDisplayName(TextStyle.FULL, Locale.ENGLISH) }} at ${t.at}"
            "month" -> "On the ${ordinal(t.dayOfMonth ?: 1)} of every month${if ((t.dayOfMonth ?: 1) > 28) " (or its last day)" else ""} at ${t.at}"
            else -> "Every day at ${t.at}"
        }
        "save" -> "When you save " + listOfNotNull(
            t.kinds.takeIf { it.isNotEmpty() }?.joinToString(" or ") { "a $it" } ?: "anything",
            t.words.takeIf { it.isNotEmpty() }?.let { "about ${it.joinToString(" or ") { w -> "“$w”" }}" },
            t.sources.takeIf { it.isNotEmpty() }?.let { "from ${it.joinToString(" or ") { s -> s.replaceFirstChar { c -> c.uppercase() } }}" },
            t.collection?.let { "in “$it”" }).joinToString(" ")
        "wallet" -> "When a Wallet date${t.words.takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(", ")})" } ?: ""} is within ${t.withinDays} days"
        "file" -> "When a new file${t.words.takeIf { it.isNotEmpty() }?.let { " matching ${it.joinToString(" or ") { w -> "“$w”" }}" } ?: ""} appears in ${t.folderLabel?.let { "“$it”" } ?: "a folder you pick"}"
        else -> "Never"
    }

    fun whatText(a: Action): String = when (a.type) {
        "notify" -> "notify you" + (a.message?.let { ": “$it”" } ?: "")
        "remind" -> "remind you" + when { a.before -> " ${a.days} days before its date"; (a.days ?: 0) > 0 -> " ${a.days} days later"; else -> "" } + (a.message?.let { ": “$it”" } ?: "")
        "brief" -> "make the morning brief now and notify you"
        "agent" -> "run ${Agents.name(a.agent)} and notify you"
        "collect" -> "file the save into “${a.collection}”"
        "prepare" -> when (a.what) {
            "shopping_list" -> "have one shopping list ready from the recipes you saved that week"
            "compare" -> "have a side-by-side of the products you saved ready"
            else -> "have the task “${a.message}” planned and waiting for your go-ahead (nothing is paid or sent without you)"
        }
        else -> "do nothing"
    }

    private fun ordinal(n: Int) = "$n" + if (n in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

    fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * When a time trigger is due. Up to two hours late a fire still runs (the phone was asleep); later it is recorded as missed.
 * A monthly job set for the 29th–31st fires on the last day of shorter months.
 */
object Schedule {
    const val LATE_OK = 2 * 3600_000L

    private fun matches(t: Trigger, d: LocalDate): Boolean = when (t.every) {
        "once" -> t.date == d.toString()
        "weekday" -> d.dayOfWeek.value <= 5
        "week" -> d.dayOfWeek.value in t.days
        "month" -> d.dayOfMonth == minOf(t.dayOfMonth ?: 1, d.lengthOfMonth())
        else -> true
    }

    private fun at(t: Trigger, d: LocalDate, zone: ZoneId): ZonedDateTime = d.atTime(LocalTime.parse(t.at ?: "09:00")).atZone(zone)

    /** The first moment strictly after [after]. */
    fun next(t: Trigger, after: Long, zone: ZoneId): Long? {
        if (t.type != "time") return null
        var d = LocalDate.ofInstant(Instant.ofEpochMilli(after), zone)
        repeat(800) {
            if (matches(t, d)) { val m = at(t, d, zone).toInstant().toEpochMilli(); if (m > after) return m }
            d = d.plusDays(1)
        }
        return null
    }

    /** The latest moment in (from, to], or null. */
    fun latest(t: Trigger, from: Long, to: Long, zone: ZoneId): Long? {
        if (t.type != "time" || to <= from) return null
        var d = LocalDate.ofInstant(Instant.ofEpochMilli(to), zone)
        val stop = LocalDate.ofInstant(Instant.ofEpochMilli(from), zone).minusDays(1)
        while (!d.isBefore(stop)) {
            if (matches(t, d)) { val m = at(t, d, zone).toInstant().toEpochMilli(); if (m in (from + 1)..to) return m }
            d = d.minusDays(1)
            if (ChronoUnit.DAYS.between(d, LocalDate.ofInstant(Instant.ofEpochMilli(to), zone)) > 800) break
        }
        return null
    }
}
