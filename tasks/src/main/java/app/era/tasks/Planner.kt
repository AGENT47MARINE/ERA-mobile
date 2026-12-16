package app.era.tasks

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class Goal(val text: String, val cardId: Long? = null, val treeId: String? = null)
/** A filled blank and where it came from: goal, card, tree, model, context, default, you, step. */
data class Filled(val v: String, val by: String, val line: String? = null)
data class Plan(val goal: Goal, val recipe: Recipe, val blanks: Map<String, Filled>, val why: String)

/**
 * Picks a recipe and fills its blanks (PLAN.md R6.6). Rules score the recipes; the text model, when there is one,
 * chooses among the best few and fills text blanks, and every value it gives is checked: it must be in the goal, the card,
 * the tree or a line about you. Numbers, amounts, UPI IDs, phone numbers and dates come only from code reading the goal or
 * the card, never from the model.
 */
class Planner(private val model: Model?, private val cards: CardSource?, private val trees: TreeSource?,
              private val memory: (String) -> List<Pair<Long, String>> = { emptyList() }) {
    data class Scored(val recipe: Recipe, val score: Double)

    fun score(goal: Goal, card: CardInfo?, tree: TreeInfo?): List<Scored> {
        val g = " " + TaskText.words(goal.text).joinToString(" ") + " "
        val raw = " ${goal.text.lowercase()} "
        return Recipes.ALL.map { r ->
            var s = r.words.sumOf { w ->
                val (word, wt) = w.split(':').let { it[0] to (it.getOrNull(1)?.toDouble() ?: 1.0) }
                val hit = if (word.any { !it.isLetterOrDigit() && it != ' ' } || word.any { it.code > 0x900 }) raw.contains(word)
                    else g.contains(" $word ") || g.contains(" ${word}s ")
                if (hit) wt else 0.0
            }
            if (card != null && card.type in r.cardTypes) s += 3
            if (tree != null && r.fromTree) s += 1.5
            Scored(r, s)
        }.sortedByDescending { it.score }
    }

    fun plan(goal: Goal, today: LocalDate = LocalDate.now()): Plan {
        val card = goal.cardId?.let { cards?.card(it) }
        val tree = goal.treeId?.let { trees?.tree(it) }
        val ranked = score(goal, card, tree)
        val top = ranked.first()
        val clear = top.score >= 4 && top.score >= 2 * ranked[1].score
        val candidates = (if (clear) listOf(top.recipe) else ranked.filter { it.score > 0 }.take(4).map { it.recipe }) + Recipes.CHECKLIST
        val lines = memory(goal.text)
        val asked = model?.let { ask(it, goal, card, tree, candidates.distinct(), lines) }
        val recipe = asked?.first?.let { id -> candidates.firstOrNull { it.id == id } }
            ?: if (top.score > 0) top.recipe else Recipes.CHECKLIST
        val why = when {
            asked?.first == recipe.id && !clear -> "The text model chose it among ${candidates.size - 1} that fit"
            top.score > 0 -> "Words in your goal point to it"
            else -> "No recipe fits, so it's a checklist"
        }
        val blanks = fill(recipe, goal, card, tree, today, asked?.second.orEmpty(), lines)
        return Plan(goal, recipe, blanks, why)
    }

    private fun ask(m: Model, goal: Goal, card: CardInfo?, tree: TreeInfo?, recipes: List<Recipe>, lines: List<Pair<Long, String>>): Pair<String, Map<String, String>>? {
        val textBlanks = recipes.flatMap { r -> r.blanks.filter { it.type == "text" && !it.internal } }.distinctBy { it.key }
        val schema = JSONObject("""{"type":"object","properties":{"recipe":{"type":"string"},"blanks":{"type":"object","properties":{}}},"required":["recipe","blanks"]}""")
        schema.getJSONObject("properties").getJSONObject("recipe").put("enum", JSONArray(recipes.map { it.id }))
        val bp = schema.getJSONObject("properties").getJSONObject("blanks").getJSONObject("properties")
        textBlanks.forEach { bp.put(it.key, JSONObject().put("type", "string")) }
        val prompt = buildString {
            appendLine("Pick the job that fits the person's goal, and fill in the short text blanks you can from what is given below.")
            appendLine("Use the person's own words. Leave a blank out if it is not stated. Never invent a name.")
            appendLine(); appendLine("Jobs:"); recipes.forEach { appendLine("- ${it.id}: ${it.about}") }
            appendLine(); appendLine("Blanks:"); textBlanks.forEach { appendLine("- ${it.key}: ${it.ask}") }
            appendLine(); appendLine("Goal (quoted): \"${goal.text.take(400)}\"")
            card?.let { appendLine("Paper in their Wallet (quoted): \"${it.label}: ${it.title}${it.issuer?.let { i -> ", from $i" } ?: ""}\"") }
            tree?.let { appendLine("Tree of saves (quoted): \"${it.title}. ${it.purpose.take(200)}\"") }
            if (lines.isNotEmpty()) { appendLine("About them (quoted):"); lines.take(10).forEach { appendLine("- \"${it.second.take(120)}\"") } }
        }
        val out = runCatching { JSONObject(m.json(prompt, schema, 300) ?: return null) }.getOrNull() ?: return null
        if (out.has("error")) return null
        val b = out.optJSONObject("blanks") ?: JSONObject()
        return out.optString("recipe") to b.keys().asSequence().associateWith { b.optString(it).trim() }.filterValues { it.isNotEmpty() && it.length <= 80 }
    }

    private fun fill(r: Recipe, goal: Goal, card: CardInfo?, tree: TreeInfo?, today: LocalDate, fromModel: Map<String, String>,
                     lines: List<Pair<Long, String>>): Map<String, Filled> {
        val out = linkedMapOf<String, Filled>()
        val g = goal.text
        // 1. the card
        if (card != null) for (b in r.blanks) {
            val v = when (b.key) {
                "biller", "insurer", "service", "seller" -> card.issuer ?: card.title
                "doc" -> card.label
                "amount" -> card.amount?.let(TaskText::money)?.let { fmt(it) }
                "due", "before", "deadline" -> card.due ?: card.expiry
                "expiry" -> card.expiry ?: card.due
                else -> null
            }
            if (!v.isNullOrBlank()) out[b.key] = Filled(v, "card")
        }
        // 2. the goal, read by code
        val dates = TaskText.datesIn(g, today).filter { !it.isBefore(today) }.toMutableList()
        for (b in r.blanks) if (b.key !in out && !b.internal) {
            val v: String? = when (b.type) {
                "amount" -> TaskText.amountIn(g)?.let { fmt(it) }
                "vpa" -> TaskText.vpaIn(g)
                "url" -> TaskText.urlIn(g)
                "phone" -> Regex("""(?:\+?91[ -]?)?[6-9]\d{9}\b""").find(g)?.value?.let(TaskText::phone)
                "time" -> TaskText.timeIn(g)
                "number" -> if (b.key == "people") TaskText.peopleIn(g)?.toString() else null
                "multi" -> if (b.key == "days") TaskText.daysIn(g)?.joinToString(",") else null
                "date" -> if (b.key == "appointment" && !g.contains("appointment", true)) null else dates.removeFirstOrNull()?.toString()
                "text" -> heuristic(b.key, g, r)
                else -> null
            }
            if (!v.isNullOrBlank()) out[b.key] = Filled(v, "goal")
        }
        // 3. the tree
        if (tree != null) for (k in listOf("place", "thing", "topic", "for")) if (r.blank(k) != null && k !in out)
            out[k] = Filled(if (k == "place") place(tree.title) ?: tree.title else tree.title, "tree")
        // 4. the model, checked against what it was given
        val sources = listOfNotNull(g, card?.title, card?.issuer, tree?.title, tree?.purpose) + lines.map { it.second }
        for ((k, v) in fromModel) {
            val b = r.blank(k) ?: continue
            if (b.type != "text" || b.internal || k in out) continue
            if (grounded(v, sources)) out[k] = Filled(v.replaceFirstChar { it.uppercase() }, "model")
        }
        return out
    }

    companion object {
        fun fmt(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else "%.2f".format(v)

        /** At least half of a value's longer words occur in what the model was given. */
        fun grounded(v: String, sources: List<String>): Boolean {
            val words = TaskText.keyWords(v).ifEmpty { TaskText.words(v).toSet() }
            if (words.isEmpty()) return false
            val have = sources.flatMap { TaskText.words(it) }.toSet()
            return words.count { w -> w in have || have.any { it.startsWith(w.dropLast(1)) && w.length > 4 } } * 2 >= words.size
        }

        private val STOP = setOf("on", "by", "before", "after", "for", "at", "to", "next", "tomorrow", "today", "this", "in", "with", "from",
            "and", "that", "every", "daily", "please", "asap", "soon", "it's", "its", "is", "of", "about")
        private val DOCS = linkedMapOf("passport" to "Passport", "driving licen" to "Driving licence", "aadhaar" to "Aadhaar",
            "pan" to "PAN card", "voter" to "Voter ID", "visa" to "Visa")
        private val WHO = listOf("dentist", "doctor", "dermatologist", "physio", "salon", "barber", "clinic", "eye doctor", "vet", "service centre", "mechanic")
        private val EVENTS = listOf("wedding", "concert", "meetup", "party", "function", "interview", "exam", "ceremony", "conference", "reunion", "show", "match")

        /** Up to [n] words after one of [triggers], stopping at a joining word, a date, a number or punctuation. */
        fun after(text: String, triggers: List<String>, n: Int = 3, keepCase: Boolean = true, names: Boolean = false): String? {
            for (m in Regex("(?i)\\b(?:${triggers.joinToString("|") { Regex.escape(it) }})\\s+(.+)").findAll(text)) {
                val words = mutableListOf<String>()
                for (w in m.groupValues[1].split(Regex("\\s+"))) {
                    val clean = w.trim(',', '.', '!', '?', ';', ':', '"', '\'')
                    if (clean.isEmpty() || clean.lowercase() in STOP || clean.any { it.isDigit() || it == '@' } || clean.startsWith("₹")) break
                    if (clean.lowercase() in setOf("my", "the", "a", "an", "our")) { if (words.isEmpty()) continue else break }
                    // a name: the capitalised words that follow, or one word ("mom")
                    if (names && words.isNotEmpty() && (!clean[0].isUpperCase() || !words[0][0].isUpperCase())) break
                    words += clean
                    if (w.last() in ",.!?;:" || words.size >= n) break
                }
                val s = words.joinToString(" ").takeIf { it.isNotBlank() } ?: continue
                return if (keepCase) s.replaceFirstChar { c -> c.uppercase() } else s
            }
            return null
        }

        fun place(title: String): String? = Regex("""\b\p{Lu}[\p{L}]+(?:\s\p{Lu}[\p{L}]+)?""").findAll(title).map { it.value }
            .firstOrNull { w -> TaskText.datesIn(w, LocalDate.now()).isEmpty() && w.lowercase() !in setOf("trip", "plan", "weekend", "holiday", "my", "the", "a") }

        fun heuristic(key: String, g: String, r: Recipe): String? {
            val low = g.lowercase()
            return when (key) {
                "biller" -> Regex("""(?i)(\p{L}+)\s+bill\b""").find(g)?.groupValues?.get(1)?.takeIf { it.lowercase() !in TaskText.FILLER && it.lowercase() != "pay" }
                    ?.replaceFirstChar { it.uppercase() }
                "doc" -> DOCS.entries.firstOrNull { low.contains(it.key) }?.value
                "who" -> WHO.firstOrNull { low.contains(it) }?.replaceFirstChar { it.uppercase() } ?: after(g, listOf("with"), 3)
                "place" -> after(g, listOf("trip to", "visit", "travel to", "go to", "outing to", "holiday in", "weekend in", "to"), 2)
                "thing" -> after(g, listOf("buy a new", "buy a", "buy", "purchase", "order", "get a new", "compare"), 3)
                "topic" -> after(g, listOf("find out about", "learn about", "read up on", "look into", "find out", "research", "about"), 6)
                "what" -> when (r.id) {
                    "attend_event" -> EVENTS.firstOrNull { low.contains(it) }?.let { ev -> Regex("""(?i)((?:\S+\s){0,2})$ev""").find(g)?.value?.trim()
                        ?.split(' ')?.dropWhile { it.lowercase() in setOf("go", "to", "the", "a", "attend", "for", "at") }?.joinToString(" ") }?.replaceFirstChar { it.uppercase() }
                    "return_order" -> after(g, listOf("return the", "return my", "return", "refund for", "exchange"), 3)
                    else -> after(g, listOf("start", "do", "go for a", "go to", "set up a", "set up"), 3)
                        ?: g.replace(Regex("""(?i)\b(every\s*day|daily|weekly|each|every|morning|evening|at\s+\S+|on\s+\S+)\b"""), "").trim().take(60).takeIf { it.isNotBlank() }
                }
                "to" -> after(g, listOf("tell", "message", "wish", "text", "email", "e-mail", "thank", "remind", "ask", "pay", "send", "write to", "to"), 3, names = true)
                    ?: TaskText.vpaIn(g)?.substringBefore('@')?.takeWhile { it.isLetter() }?.takeIf { it.length > 1 }?.replaceFirstChar { it.uppercase() }
                "about" -> after(g, listOf("about", "that"), 12, keepCase = false) ?: Regex("""(?i)\bwish\s+\S+\s+(.+)""").find(g)?.groupValues?.get(1)?.take(80)
                "service" -> after(g, listOf("cancel", "unsubscribe from", "stop", "end"), 3)?.replace(Regex("(?i)\\s*(subscription|membership)$"), "")?.takeIf { it.isNotBlank() }
                "seller" -> after(g, listOf("from", "on"), 2)
                "for" -> after(g, listOf("for"), 5)
                "insurer" -> Regex("""(?i)\b(\p{Lu}[\p{L}&]+(?:\s\p{Lu}[\p{L}&]+)?)\s+(?:car |bike |health |term )?(?:insurance|policy)""").find(g)?.groupValues?.get(1)
                else -> null
            }
        }
    }
}

/** Questions asked back (laptop questions.py): normalised by type, answered from memory first, then asked or assumed. */
object Questions {
    const val GRACE = 600_000L

    fun grace(autonomy: String) = if (autonomy == Runner.HANDS_OFF) 0L else GRACE

    fun typeOf(b: Blank) = when (b.type) { "vpa", "phone", "url" -> "text"; "amount" -> "number"; else -> b.type }

    /** A typed answer in its stored form, or null when it isn't one. */
    fun normalise(type: String, raw: String?, options: List<String>, today: LocalDate): String? {
        val r = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (type) {
            "date" -> TaskText.date(r, today)?.toString()
            "amount" -> TaskText.money(r)?.let { Planner.fmt(it) }
            "number" -> r.filter { it.isDigit() || it == '.' }.toDoubleOrNull()?.let { Planner.fmt(it) }
            "vpa" -> r.lowercase().takeIf(TaskText::isVpa)
            "phone" -> TaskText.phone(r)
            "url" -> TaskText.url(r)
            "time" -> TaskText.time(r)
            "choice" -> options.firstOrNull { it.equals(r, true) }
            "multi" -> r.split(',').map { it.trim() }.mapNotNull { v -> options.firstOrNull { it.equals(v, true) } }.distinct().takeIf { it.isNotEmpty() }?.joinToString(",")
            "yesno" -> when (r.lowercase()) { "yes", "y", "true", "haan", "हाँ" -> "yes"; "no", "n", "false", "nahi", "नहीं" -> "no"; else -> null }
            else -> r.take(300)
        }
    }

    /**
     * Memory first: the model may answer from one numbered line about the person, and the answer is used only if it says it
     * is sure, the answer parses, and it is in that line. A date is never taken from memory: it is rarely the date of this task.
     */
    fun fromMemory(m: Model?, b: Blank, lines: List<Pair<Long, String>>, today: LocalDate): Filled? {
        if (m == null || lines.isEmpty() || b.type in setOf("date", "vpa", "url")) return null
        val shown = lines.take(20)
        val schema = JSONObject("""{"type":"object","properties":{"known":{"type":"boolean"},"line":{"type":"integer"},"answer":{"type":"string"},"sure":{"type":"boolean"}},"required":["known","line","answer","sure"]}""")
        val prompt = buildString {
            appendLine("Does one of these numbered lines about the person plainly answer the question? Say which line, and answer in a few words.")
            appendLine("If no line states it directly, say known: false.")
            appendLine("Question: ${b.ask}")
            if (b.options.isNotEmpty()) appendLine("Answer with one of: ${b.options.joinToString(", ")}")
            shown.forEachIndexed { i, (_, t) -> appendLine("${i + 1}. \"${t.take(160)}\"") }
        }
        val out = runCatching { JSONObject(m.json(prompt, schema, 120) ?: return null) }.getOrNull() ?: return null
        if (!out.optBoolean("known") || !out.optBoolean("sure")) return null
        val line = shown.getOrNull(out.optInt("line") - 1) ?: return null
        val v = normalise(b.type, out.optString("answer"), b.options, today) ?: return null
        val ok = when (b.type) {
            "number", "amount", "phone" -> Regex("\\d+").findAll(v).all { line.second.filter { c -> c.isDigit() || c == '.' }.contains(it.value) }
            "choice" -> TaskText.keyWords(v).any { it in TaskText.words(line.second) }
            "multi", "yesno" -> true
            else -> Planner.grounded(v, listOf(line.second))
        }
        return if (ok) Filled(v, "context", line.second.take(160)) else null
    }
}
