package app.era.brain

import app.era.trees.Evidence
import app.era.trees.TreeText
import app.era.trees.Vec
import app.era.trees.VectorSource
import app.era.trees.WordVectors
import app.era.wallet.CardView
import app.era.wallet.Sql
import app.era.wallet.WalletAnswer
import app.era.wallet.WalletList
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.sqrt

/** The phone's text model for Ask (blocking; null when there is none or it failed). */
fun interface AskModel { fun json(prompt: String, schema: String, maxTokens: Int): String? }

/** Something of yours Ask can point at: a save, an item you saw (M4), a story you kept, a line about you, a tree. */
data class Source(val kind: String, val id: Long, val title: String, val text: String, val url: String?, val app: String,
                  val handle: String?, val at: Long, val itemKind: String?, val saveId: Long? = null) {
    /** "Open in Instagram" when the link is an Instagram one. */
    val opensIn: String? get() = when { url == null -> null; kind == "photo" -> "Photos"; kind == "file" -> "its app"
        app == "instagram" -> "Instagram"; app == "youtube" -> "YouTube"; else -> "browser" }
}

/** One Ask answer: the sentence, how sure, the sources (each with why it matched), the steps taken. */
data class AskAnswer(
    val text: String,
    val confidence: String,            // high · medium · low · list · none
    val sources: List<Source>,
    val steps: List<String>,
    val by: String,                    // code · model · wallet · none
    val quote: String? = null,
    val wallet: WalletAnswer.Answer? = null,
    val walletList: WalletList.ListAnswer? = null,
    val lines: List<String> = emptyList(),
)

/**
 * Ask (PLAN.md §8, SYSTEM-DESIGN.md §2.2 D), the laptop's `ask()` without the cloud:
 *  1. Understand: rules (and, for a long question the rules can't read, the text model, grounded in the question).
 *  2. Gather: BM25 over FTS5 (with the romanised Hindi column) ∥ meaning vectors over your items ∥ title words,
 *     merged by reciprocal rank fusion (k = 60). Reel frame pictures join in M4 with the image vectors.
 *  3. Choose: a clear match is "the" answer; otherwise the closest few, said as such.
 *  4. Answer and ground: the model writes only from what was found; its quote must be in the source and every number
 *     in its answer must be in the source or the question, or the answer is dropped and code says what was found.
 * Wallet questions are answered by code from the cards (masked numbers), as on the laptop.
 */
class Ask(
    private val sql: Sql,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val gates: () -> Gates = { Gates() },
    private val cards: () -> List<CardView> = { emptyList() },
    private val model: AskModel? = null,
    /** The pinned embedding table when it is installed (R9.4); word vectors fitted on the pool otherwise. */
    private val vectors: () -> VectorSource? = { null },
) {
    data class Gates(val saves: Boolean = true, val feed: Boolean = true, val seen: Boolean = true, val vault: Boolean = false, val context: Boolean = false,
                     val files: Boolean = false, val photos: Boolean = false)

    fun ask(question: String, now: Long = clock()): AskAnswer {
        val q = question.trim().take(MAX_QUESTION)
        if (q.isBlank()) return AskAnswer("Ask about something you saved, saw or keep in your Wallet.", "none", emptyList(), emptyList(), "none")
        val g = gates()
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        var u = Understand.read(q, now, zone)
        val steps = ArrayList<String>()

        // the Wallet first, unless the question is plainly about saves or things seen
        if (g.vault && u.wants == null && u.app == null) {
            val all = cards()
            WalletList.answer(q, all, today)?.let { l ->
                return AskAnswer(l.heading, "list", emptyList(), listOf("Read as a list of Wallet cards", "Built by code from ${all.size} cards"), "wallet", walletList = l)
            }
            WalletAnswer.answer(q, all, today)?.let { a ->
                if (a.cards.isNotEmpty() && walletish(q)) return AskAnswer(a.text, "high", emptyList(),
                    listOf("Read as a Wallet question", "Answered by code from the card: numbers stay masked"), "wallet", wallet = a)
            }
        }

        // a long question the rules found no topic in: the model may suggest topic words found in the question
        if (u.terms.isEmpty() && u.window == null && q.split(' ').size >= 4 && model != null) {
            understandByModel(q)?.let { t -> if (t.isNotEmpty()) u = u.copy(terms = t, by = "model") }
        }
        steps += "Understood by ${if (u.by == "rules") "rules" else "the text model (checked against your words)"}: ${u.said()}"

        if (u.intent == "about_me") aboutMe(u, g)?.let { return it.copy(steps = steps + it.steps) }

        val pool = pool(u, g, now)
        if (pool.isEmpty()) {
            val what = listOfNotNull(if (g.saves) "saves" else null, if (g.feed) "kept stories" else null, if (g.seen) "things you saw" else null)
            return AskAnswer(if (what.isEmpty()) "Saves and Feed are off, so there is nothing to search. Turn them on in You → Consent centre."
                else "Nothing of yours to search yet: share something to ERA first.", "none", emptyList(), steps, "none")
        }

        return when (u.intent) {
            "count" -> count(u, pool, steps)
            "recall" -> recall(u, pool, steps)
            else -> find(u, pool, steps, now)
        }
    }

    // -- 2. gather ---------------------------------------------------------------------------------------------------

    /** Everything of yours that may be searched now, with when and where it's from. */
    fun pool(u: Understanding, g: Gates, now: Long): List<Source> {
        val out = ArrayList<Source>()
        val rows = sql.rows("""SELECT i.id, i.app, i.url, i.handle, i.title, i.card_text, i.text_alt, i.first_seen, i.last_seen,
            s.id AS save_id, s.shared_at, s.kind AS skind, c.json,
            (SELECT max(e.ts) FROM events e WHERE e.item_id = i.id AND e.source NOT IN ('feedback', 'share')) AS seen_at,
            (SELECT max(b.ts) FROM feedback b JOIN feed_items f ON f.id = b.target_id WHERE b.target_kind = 'feed' AND f.url = i.url) AS kept_at
            FROM items i LEFT JOIN saves s ON s.item_id = i.id LEFT JOIN cards c ON c.save_id = s.id
            ORDER BY coalesce(s.shared_at, i.last_seen) DESC LIMIT ?""", POOL_MAX)
        for (r in rows) {
            val id = (r["id"] as Number).toLong()
            val saveId = (r["save_id"] as Number?)?.toLong()
            val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val app = (r["app"] as String?).orEmpty()
            val kind = when {
                app == "files" -> if (g.files) "file" else null           // R10.5: documents in folders you picked
                app == "photos" -> if (g.photos) "photo" else null
                saveId != null -> if (g.saves) "save" else null
                app == "feed" -> if (g.feed && r["kept_at"] != null) "story" else null
                r["seen_at"] != null -> if (g.seen) "seen" else null
                else -> null
            } ?: continue
            val at = when (kind) { "save" -> (r["shared_at"] as Number?)?.toLong(); "story" -> (r["kept_at"] as Number?)?.toLong()
                "file", "photo" -> (r["first_seen"] as Number?)?.toLong()
                else -> (r["seen_at"] as Number?)?.toLong() } ?: (r["last_seen"] as Number?)?.toLong() ?: 0
            val title = card?.optString("title").orEmpty().ifBlank { (r["title"] as String?).orEmpty() }
                .ifBlank { TreeText.clip(r["card_text"], 80) }.ifBlank { "Untitled" }
            val tags = card?.optJSONArray("tags")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
            val fields = card?.optJSONObject("fields")?.let { f -> f.keys().asSequence().mapNotNull { k -> f.optJSONObject(k)?.optString("value")?.takeIf { it.isNotBlank() } }.joinToString(". ") }.orEmpty()
            val text = listOf(title, card?.optString("summary").orEmpty(), tags, fields, (r["card_text"] as String?).orEmpty().take(2000),
                (r["text_alt"] as String?).orEmpty().take(600)).filter { it.isNotBlank() }.joinToString(". ")
            val srcApp = when { kind == "story" -> "feed"; kind == "save" -> SignalReader.appOf(r["url"] as String?); else -> app.ifBlank { "web" } }
            out += Source(kind, id, title, text, r["url"] as String?, srcApp, r["handle"] as String?, at,
                card?.optString("kind")?.takeIf { it.isNotBlank() } ?: (r["skind"] as String?), saveId)
        }
        return out
    }

    data class Hit(val s: Source, val rrf: Double, val coverage: Double, val why: List<String>)

    /** BM25 ∥ meaning ∥ title words, fused by reciprocal rank (k = 60). */
    fun gather(u: Understanding, pool: List<Source>): List<Hit> {
        if (u.terms.isEmpty()) return emptyList()
        val byId = pool.associateBy { it.id }
        val lists = ArrayList<Triple<String, Double, List<Long>>>()
        // with the embedding table, meaning leads and words help (scripts/m6c/RESULTS.md: equal votes pulled good
        // meaning results down); word vectors are too weak to lead, so without the table the votes stay equal
        val table = vectors()
        val light = if (table != null) WORDS_WITH_TABLE else 1.0
        val k = if (table != null) RRF_K_TABLE else RRF_K
        // full text (FTS5 over items: title, card text, romanised Hindi)
        val match = u.terms.flatMap { Understand.keys(it) }.distinct().mapNotNull { k ->
            k.filter { it.isLetterOrDigit() }.takeIf { it.length >= 2 }?.let { "\"$it\"*" } }.joinToString(" OR ")
        if (match.isNotBlank()) {
            val fts = runCatching { sql.rows("SELECT rowid AS id FROM items_fts WHERE items_fts MATCH ? ORDER BY bm25(items_fts) LIMIT 60", match) }
                .getOrDefault(emptyList()).map { (it["id"] as Number).toLong() }.filter { it in byId }
            lists += Triple("words", 2.0 * light, fts)
        }
        // card text the index doesn't hold, and meaning (the embedding table, or word vectors until it is pushed)
        val wv = table ?: WordVectors.fit(pool.map { it.text })
        val qv = wv.vector(u.terms.joinToString(" "))
        val stored = if (table != null) vectorsFor(pool, table) else emptyMap()
        val every = pool.map { s -> s.id to Evidence.dot(qv, stored[s.id] ?: wv.vector(s.text)) }
        val sims = every.filter { it.second > 0.02 }.sortedByDescending { it.second }.take(40)
        val meant = if (table != null) meaningCover(every) else emptyMap()
        lists += Triple("meaning", 2.0, sims.map { it.first })
        val keys = u.terms.flatMap { Understand.keys(it) }.toSet()
        val titled = pool.map { s -> s.id to TreeText.words(s.title).keys.count { it in keys || keys.any { k -> it.startsWith(k) } } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        lists += Triple("title", 1.5 * light, titled)

        val rrf = HashMap<Long, Double>(); val why = HashMap<Long, MutableList<String>>()
        lists.forEach { (name, w, ids) -> ids.forEachIndexed { rank, id -> rrf[id] = (rrf[id] ?: 0.0) + w / (k + rank + 1); why.getOrPut(id) { mutableListOf() } += name } }
        return rrf.entries.map { (id, score) ->
            val s = byId.getValue(id)
            Hit(s, score, maxOf(coverage(u, s), meant[id] ?: 0.0), why[id].orEmpty().distinct())
        }.sortedWith(compareByDescending<Hit> { it.coverage }.thenByDescending { it.rrf })
    }

    /**
     * The table's vector for every item in the pool (SYSTEM-DESIGN §3.8): read from `item_vectors` in one query, made
     * and written back when missing or made from other text. The tag is the table's id and a hash of the text.
     */
    private fun vectorsFor(pool: List<Source>, table: VectorSource): Map<Long, Vec> = runCatching {
        val tag = pool.associate { it.id to table.id + ":" + TreeText.sha1(it.text).take(12) }
        val have = HashMap<Long, Vec>()
        sql.rows("SELECT item_id, src, v FROM item_vectors").forEach { r ->
            val id = (r["item_id"] as Number).toLong()
            if (tag[id] == r["src"]) (r["v"] as ByteArray?)?.let { have[id] = unpack(it) }
        }
        val missing = pool.filter { it.id !in have }
        if (missing.isNotEmpty()) sql.tx {
            for (s in missing) {
                val v = table.vector(s.text)
                have[s.id] = v
                sql.exec("INSERT OR REPLACE INTO item_vectors(item_id, src, v) VALUES (?, ?, ?)", s.id, tag[s.id], pack(v))
            }
        }
        have
    }.getOrDefault(emptyMap())

    private fun pack(v: Vec): ByteArray {
        val b = java.nio.ByteBuffer.allocate(v.dim * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val dense = DoubleArray(v.dim).also { d -> v.idx.forEachIndexed { k, i -> d[i] = v.v[k] } }
        dense.forEach { b.putFloat(it.toFloat()) }
        return b.array()
    }

    private fun unpack(a: ByteArray): Vec {
        val b = java.nio.ByteBuffer.wrap(a).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return Vec.dense(DoubleArray(a.size / 4) { b.getFloat().toDouble() })
    }

    /**
     * How far each item stands out by meaning in this pool, as a coverage: standard deviations above the pool's mean,
     * a quarter per deviation, at most [MEANING_MAX]. Below [SURE] on purpose: meaning alone never says "this is it",
     * it lets a match with no shared word (another language, other words) be shown as one of the closest.
     */
    private fun meaningCover(sims: List<Pair<Long, Double>>): Map<Long, Double> {
        if (sims.size < 3) return emptyMap()
        val mu = sims.sumOf { it.second } / sims.size
        val sd = sqrt(sims.sumOf { (it.second - mu) * (it.second - mu) } / sims.size).takeIf { it > 1e-6 } ?: return emptyMap()
        return sims.associate { (id, s) -> id to ((s - mu) / sd / 4).coerceIn(0.0, MEANING_MAX) }
    }

    /** The share of the question's topic words the item holds (the phone's stand-in for a reranker's probability). */
    fun coverage(u: Understanding, s: Source): Double {
        if (u.terms.isEmpty()) return 0.5
        val hay = (s.text + " " + (s.handle ?: "")).lowercase()
        val words = TreeText.words(hay).keys + Regex("[\\p{L}\\p{N}]{3,}").findAll(hay).map { TreeText.stem(it.value) }.toSet()
        val hit = u.terms.count { t -> Understand.keys(t).any { k -> k in words || words.any { w -> w.length >= 4 && k.length >= 4 && (w.startsWith(k) || k.startsWith(w)) } || hay.contains(k) } }
        return hit.toDouble() / u.terms.size
    }

    // -- 3. choose and 4. answer --------------------------------------------------------------------------------------

    private fun filters(u: Understanding, pool: List<Source>, steps: MutableList<String>): List<Source> {
        var p = pool
        // "that photo of…", "the PDF about…": keep to photos or documents when you have them (R10.5)
        val wantKind = when { PHOTO_WORDS.containsMatchIn(u.question) -> "photo"; FILE_WORDS.containsMatchIn(u.question) -> "file"; else -> null }
        wantKind?.let { k -> val f = p.filter { it.kind == k }; if (f.isNotEmpty()) { p = f; steps += "Kept to your ${if (k == "photo") "photos" else "documents"}" } }
        u.wants?.let { w ->
            val kind = when (w) { "saved" -> "save"; "seen" -> "seen"; else -> "story" }
            val f = p.filter { it.kind == kind }
            if (f.isNotEmpty()) { p = f; steps += "Kept to things you ${when (w) { "seen" -> "saw"; else -> w }}" }
        }
        u.app?.let { a ->
            val f = p.filter { it.app == a }
            if (f.isNotEmpty()) { p = f; steps += "Kept to ${Understanding.appName(a)}" } else steps += "Nothing from ${Understanding.appName(a)}: looked everywhere"
        }
        u.window?.let { w ->
            val f = p.filter { it.at in w.from until w.to }
            if (f.isNotEmpty()) { p = f; steps += "Kept to ${w.words}" } else steps += "Nothing from ${w.words}: looked at every time"
        }
        return p
    }

    private fun find(u: Understanding, pool: List<Source>, steps: MutableList<String>, now: Long): AskAnswer {
        val p = filters(u, pool, steps)
        if (u.terms.isEmpty()) return recall(u, pool, steps)
        var hits = gather(u, p)
        u.kind?.let { k -> hits = hits.sortedWith(compareByDescending<Hit> { it.coverage }.thenByDescending { kindFits(it.s, k) }.thenByDescending { it.rrf }) }
        steps += "Searched ${p.size} of your things: ${hits.count { "words" in it.why }} by words, ${hits.count { "meaning" in it.why }} by meaning"
        if (u.app == "instagram" || u.kind == "reel") steps += "Pictures inside reels are not searched yet (they arrive with watching, M4)"
        val good = hits.filter { it.coverage > DROP }
        if (good.isEmpty()) return AskAnswer("Nothing of yours matches “${u.terms.joinToString(" ")}”${u.window?.let { " ${it.words}" } ?: ""}.", "none", emptyList(), steps, "none")
        val top = good[0]; val second = good.getOrNull(1)
        val sure = top.coverage >= SURE && (second == null || top.coverage - second.coverage >= GAP || top.rrf >= 2 * second.rrf)
        val shown = if (sure) listOf(top.s) else good.take(3).map { it.s }
        val conf = when { sure -> "high"; top.coverage >= MAYBE -> "medium"; else -> "low" }
        steps += if (sure) "One clear match" else "No single clear match: the closest ${shown.size}"

        // a question (not "find that reel"): the model may answer from what was found, grounded
        if (model != null && QUESTION.containsMatchIn(u.question) && !FIND.containsMatchIn(u.question)) {
            read(u.question, shown)?.let { (text, quote, idx) ->
                steps += "Read ${shown.size} source${if (shown.size > 1) "s" else ""} with the text model; its quote is in source ${idx + 1}"
                return AskAnswer(text, conf, listOf(shown[idx]) + shown.filterIndexed { i, _ -> i != idx }, steps, "model", quote = quote)
            } ?: run { steps += "The text model's answer couldn't be checked against the sources, so it isn't shown" }
        }
        val s = shown[0]
        val text = if (sure) "This looks like it: “${s.title}”, ${what(s)} ${whenSaid(s.at, now, zone)}${s.handle?.let { " (@${it.removePrefix("@")})" } ?: ""}."
            else "Closest to “${u.terms.joinToString(" ")}”:"
        return AskAnswer(text, conf, shown, steps, "code")
    }

    private fun recall(u: Understanding, pool: List<Source>, steps: MutableList<String>): AskAnswer {
        val p = filters(u, pool, steps).let { list -> u.kind?.let { k -> list.filter { kindFits(it, k) }.ifEmpty { list } } ?: list }
        val label = when (u.wants) { "saved" -> "you saved"; "seen" -> "you saw"; "kept" -> "you kept"; else -> "of yours" }
        val head = "What $label${u.app?.let { " on ${Understanding.appName(it)}" } ?: ""}${u.window?.let { " ${it.words}" } ?: ""} (${p.size}):"
        steps += "Listed by code, newest first"
        return AskAnswer(if (p.isEmpty()) "Nothing $label${u.window?.let { " ${it.words}" } ?: ""}." else head, if (p.isEmpty()) "none" else "list",
            p.sortedByDescending { it.at }.take(LIST_MAX), steps, "code")
    }

    private fun count(u: Understanding, pool: List<Source>, steps: MutableList<String>): AskAnswer {
        var p = filters(u, pool, steps)
        u.kind?.let { k -> p = p.filter { kindFits(it, k) } }
        if (u.terms.isNotEmpty()) p = p.filter { coverage(u, it) >= MAYBE }
        val noun = (u.kind ?: "thing") + if (p.size == 1) "" else "s"
        val verb = when (u.wants) { "seen" -> "saw"; "kept" -> "kept"; else -> "saved" }
        steps += "Counted by code"
        return AskAnswer("You $verb ${p.size} $noun${u.terms.takeIf { it.isNotEmpty() }?.let { " about ${it.joinToString(" ")}" } ?: ""}" +
            "${u.app?.let { " on ${Understanding.appName(it)}" } ?: ""}${u.window?.let { " ${it.words}" } ?: ""}.", "high", p.sortedByDescending { it.at }.take(LIST_MAX), steps, "code")
    }

    /** "What's my blood group?" from your Context Wallet lines (never vault values). Lines are shown with the answer. */
    private fun aboutMe(u: Understanding, g: Gates): AskAnswer? {
        if (!g.context || u.terms.isEmpty()) return null
        val lines = sql.rows("SELECT text, text_alt FROM context_lines WHERE private = 0 ORDER BY weight DESC LIMIT 400")
            .map { (it["text"] as String) to (it["text_alt"] as String?).orEmpty() }
        val keys = u.terms.flatMap { Understand.keys(it) }
        val hits = lines.filter { (t, alt) -> val h = "$t $alt".lowercase(); keys.any { k -> h.contains(k.take(maxOf(4, minOf(k.length, 5)))) } }.map { it.first }.take(6)
        if (hits.isEmpty()) return null
        return AskAnswer("From what you've told ERA:", "medium", emptyList(), listOf("Answered from your Context Wallet lines"), "code", lines = hits)
    }

    // -- the model's part, and its checks ------------------------------------------------------------------------------

    private fun understandByModel(q: String): List<String>? {
        val schema = JSONObject().put("type", "object").put("required", JSONArray(listOf("terms")))
            .put("properties", JSONObject().put("terms", JSONObject().put("type", "array").put("maxItems", 6).put("items", JSONObject().put("type", "string"))))
        val out = runCatching { model?.json("List the topic words of this question, copied exactly from it (no question words, no time words).\nQuestion: $q\nJSON:", schema.toString(), 120) }.getOrNull() ?: return null
        val a = runCatching { JSONObject(out).getJSONArray("terms") }.getOrNull() ?: return null
        return (0 until a.length()).map { a.optString(it).trim() }.filter { Understand.grounded(it, q) }.distinct().take(6)
    }

    /** The model answers from the sources only; returns (answer, quote, source index) if it passes every check. */
    fun read(question: String, sources: List<Source>): Triple<String, String, Int>? {
        val schema = JSONObject().put("type", "object").put("required", JSONArray(listOf("answer", "source", "quote")))
            .put("properties", JSONObject().put("answer", JSONObject().put("type", "string").put("maxLength", 400))
                .put("source", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", sources.size))
                .put("quote", JSONObject().put("type", "string").put("maxLength", 200)))
        val prompt = buildString {
            append("Answer the question using only these sources. Copy a short quote (exact words) from the source you used. ")
            append("If they don't answer it, say so in the answer and quote nothing useful.\n\n")
            sources.forEachIndexed { i, s -> append("Source ${i + 1}: ${s.title}\n${s.text.take(EXCERPT)}\n\n") }
            append("Question: $question\nJSON:")
        }
        val out = runCatching { model?.json(prompt, schema.toString(), 320) }.getOrNull() ?: return null
        val j = runCatching { JSONObject(out) }.getOrNull() ?: return null
        val idx = j.optInt("source", 0) - 1
        val answer = plain(j.optString("answer"))
        val quote = j.optString("quote").trim()
        if (idx !in sources.indices || answer.isBlank()) return null
        val src = sources[idx].text
        if (!quoteIn(quote, src)) return null
        if (!numbersIn(answer, src + " " + question)) return null
        return Triple(answer, quote, idx)
    }

    companion object {
        const val MAX_QUESTION = 400
        const val POOL_MAX = 5000
        const val RRF_K = 60
        private val PHOTO_WORDS = Regex("(?i)\\b(photo|photos|picture|pic|screenshot|image)s?\\b|फ़ोटो|फोटो|तस्वीर")
        private val FILE_WORDS = Regex("(?i)\\b(pdf|document|doc|file|receipt|invoice|notes)s?\\b|दस्तावेज़|फ़ाइल")
        /** With the embedding table (M6C measurement): words and titles vote at 0.3 of meaning, over a sharper k. */
        const val WORDS_WITH_TABLE = 0.3
        const val RRF_K_TABLE = 10
        const val MEANING_MAX = 0.75
        const val SURE = 0.8
        const val GAP = 0.3
        const val MAYBE = 0.4
        const val DROP = 0.05
        const val EXCERPT = 900
        const val LIST_MAX = 20
        private val QUESTION = Regex("""^\s*(what|when|where|who|which|how|why|is|are|does|did|can|kya|kab|kahan|kaun|kaise)\b|\?\s*$""", RegexOption.IGNORE_CASE)
        private val FIND = Regex("""\b(find|show|open|that (reel|post|video|page|article|link)|the (reel|post|video) (about|with|where))\b""", RegexOption.IGNORE_CASE)
        private val WALLETISH = Regex("""\b(expir|renew|valid|due|number|premium|policy|insurance|passport|licen|pan|aadhaa?r|bill|rent|ticket|pnr|emi|loan|account|ifsc|invoice|warranty|visa|voter)""", RegexOption.IGNORE_CASE)

        fun walletish(q: String) = WALLETISH.containsMatchIn(q)

        fun kindFits(s: Source, k: String): Boolean = when (k) {
            "reel" -> s.app == "instagram" || s.url?.contains("/reel") == true
            "video" -> s.app == "youtube" || s.url?.contains("/reel") == true
            "post" -> s.app == "instagram"
            "page" -> s.app == "web" || s.app == "feed"
            "recipe" -> s.text.contains("recipe", ignoreCase = true)
            else -> s.itemKind == k
        }

        /** A quote counts if it's in the source whole, or (4+ words) 90 % of its word 3-grams are; case and spacing folded. */
        fun quoteIn(quote: String, source: String): Boolean {
            val q = fold(quote).take(200); val s = fold(source)
            if (q.length < 3) return false
            if (s.contains(q)) return true
            val w = q.split(' ')
            if (w.size < 4) return false
            val grams = (0..w.size - 3).map { w.subList(it, it + 3).joinToString(" ") }
            return grams.count { s.contains(it) } >= 0.9 * grams.size
        }

        /** Every number of 2+ digits in the answer must be in the source or the question: dates and amounts are never the model's. */
        fun numbersIn(answer: String, source: String): Boolean {
            val have = Regex("\\d[\\d,]*").findAll(source).map { it.value.replace(",", "") }.toSet()
            return Regex("\\d[\\d,]*").findAll(answer).map { it.value.replace(",", "").trimEnd(',') }.filter { it.length >= 2 }.all { it in have }
        }

        private fun fold(s: String) = s.lowercase().replace(Regex("[\\s\\u00a0]+"), " ").replace(Regex("[“”\"‘’']"), "").trim()

        /** Answers leave as plain text: the app renders no Markdown. */
        fun plain(s: String) = s.replace(Regex("[*_`#]+"), "").replace(Regex("\\s+"), " ").trim().take(600)

        fun what(s: Source) = when (s.kind) {
            "save" -> "which you saved" + (if (s.app == "instagram" || s.app == "youtube") " from ${Understanding.appName(s.app)}" else "")
            "story" -> "a story you kept"
            "photo" -> "a photo on your phone, taken or changed"
            "file" -> "a document on your phone, changed"
            else -> "which you saw on ${Understanding.appName(s.app)}"
        }

        private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        fun whenSaid(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
            val d = LocalDate.ofInstant(Instant.ofEpochMilli(at), zone); val t = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
            val n = ChronoUnit.DAYS.between(d, t)
            return when {
                n == 0L -> "today"; n == 1L -> "yesterday"
                n < 7 -> "on ${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
                d.year == t.year -> "on ${d.format(SHORT)}"
                else -> "on ${d.format(SHORT)} ${d.year}"
            }
        }
    }
}
