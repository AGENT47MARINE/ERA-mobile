package app.era.trees

import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Sharing a tree, only when you say so and only what you choose (PLAN.md §8B; the laptop's `tree_share.py`, same
 * rules and file format, so a tree goes both ways between the phone and the laptop). ERA sends nothing itself: the
 * app hands text, Markdown, a picture or an `.actiontree` file to the Android share sheet.
 *
 * Dots anyone could open always go (title, gist, quote, link). Your notes go unless switched off. What is only yours
 * (lines about you, saves without a link) stays unless switched on, and then only as a name and a gist. Sentences that
 * draw on what ERA knows about you stay unless switched on. The count of what stays behind comes back every time.
 */
class TreeShare(private val trees: Trees) {
    data class Include(val notes: Boolean = true, val private: Boolean = false, val you: Boolean = false)

    fun bundle(tid: String, include: Include = Include(), by: String = ""): JSONObject {
        val t = trees.get(tid) ?: throw NoSuchElementException(tid)
        val dots = trees.dots(tid)
        val rd = trees.reading(tid) ?: JSONObject()
        val links = trees.links(tid)
        val who = TreeText.clip(by, 40)
        val kept = LinkedHashMap<Long, Trees.Dot>(); val held = ArrayList<Trees.Dot>()
        for (d in dots) when {
            d.public -> kept[d.id] = d
            d.kind == "note" -> if (include.notes) kept[d.id] = d else held += d
            else -> if (include.private) kept[d.id] = d else held += d
        }
        fun wordsOf(d: Trees.Dot, full: Boolean) = TreeText.keys("${d.title} ${d.gist} ${d.quote} ${d.topics.joinToString(" ")} ${if (full) d.text else ""}")
        val leaving = HashSet(TreeText.keys("${t.title} ${t.purpose}"))
        kept.values.forEach { leaving += wordsOf(it, full = it.public || it.kind == "note") }
        val heldWords = HashSet<String>().apply { held.forEach { addAll(wordsOf(it, true)) }; removeAll(leaving) }
        val youWords = HashSet<String>().apply {
            rd.optJSONArray("memory")?.let { a -> (0 until a.length()).forEach { addAll(TreeText.keys(a.getJSONObject(it).optString("text"))) } }
            removeAll(leaving)
        }
        val left = linkedMapOf("dots" to held.size, "sentences_private" to 0, "sentences_you" to 0)

        fun whyHeld(text: String, cites: List<Long> = emptyList(), memory: Int = 0): String {
            val mine = TreeText.keys(text)
            if (cites.any { it !in kept } || (mine intersect heldWords).isNotEmpty()) return "private"
            if (!include.you && (memory > 0 || (mine intersect youWords).isNotEmpty())) return "you"
            return ""
        }
        val order = kept.keys.sorted()
        val num = order.mapIndexed { k, id -> id to k + 1 }.toMap()
        fun claims(items: JSONArray?): JSONArray = JSONArray().apply {
            for (i in 0 until (items?.length() ?: 0)) {
                val c = items!!.getJSONObject(i)
                val cites = c.optJSONArray("dots")?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty()
                val w = whyHeld(c.optString("text"), cites, c.optJSONArray("memory")?.length() ?: 0)
                if (w.isNotEmpty()) { left["sentences_$w"] = left.getValue("sentences_$w") + 1; continue }
                put(JSONObject().put("text", c.optString("text")).put("dots", JSONArray(cites.mapNotNull { num[it] })))
            }
        }
        val outDots = JSONArray(order.map { id ->
            val d = kept.getValue(id)
            JSONObject().put("n", num[id]).put("kind", if (d.kind == "note") "note" else if (d.public) "story" else "private")
                .put("uid", d.uid).put("title", d.title).put("gist", d.gist).put("quote", if (d.public) d.quote else "")
                .put("url", if (d.public) d.url else JSONObject.NULL).put("platform", if (d.public) d.meta.optString("platform") else JSONObject.NULL)
                .put("ts", d.at / 1000.0).put("by", if (d.by in setOf("you", "", "grew")) who.ifBlank { "me" } else d.by)
                .put("text", if (d.kind == "note" || d.kind == "story") d.text.take(1500) else "")
        })
        val says = rd.optJSONObject("thread_says") ?: JSONObject()
        val threadsSrc = rd.optJSONArray("threads")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            ?: trees.threads(tid, dots).map { it.json() }
        val threads = JSONArray()
        for (th in threadsSrc) {
            val ids = th.optJSONArray("dots")?.let { a -> (0 until a.length()).mapNotNull { num[a.optLong(it)] } }.orEmpty()
            if (ids.isEmpty()) continue
            val name = th.optString("name").let { if (whyHeld(it).isEmpty()) it else "Branch ${threads.length() + 1}" }
            val say = says.optString(th.optInt("n").toString())
            threads.put(JSONObject().put("n", threads.length() + 1).put("name", name).put("dots", JSONArray(ids))
                .put("pace", th.optString("pace")).put("says", if (say.isNotBlank() && whyHeld(say).isEmpty()) say else ""))
        }
        val title = rd.optString("title").ifBlank { t.title }.let { if (whyHeld(it).isEmpty()) it else t.title }
        val opens = JSONArray()
        rd.optJSONArray("open")?.let { a -> for (i in 0 until a.length()) { val q = a.optString(i); val w = whyHeld(q)
            if (w.isNotEmpty()) left["sentences_$w"] = left.getValue("sentences_$w") + 1 else opens.put(q) } }
        return JSONObject().put("kind", KIND).put("v", VERSION).put("id", t.id).put("title", t.title).put("purpose", t.purpose)
            .put("made", System.currentTimeMillis() / 1000.0).put("by", who).put("dots", outDots)
            .put("links", JSONArray(links.filter { it.a in num && it.b in num && whyHeld(it.why).isEmpty() }.map {
                JSONObject().put("a", num[it.a]).put("b", num[it.b]).put("kind", it.kind).put("why", it.why).put("strength", it.strength) }))
            .put("threads", threads)
            .put("reading", JSONObject().put("title", title).put("ts", rd.opt("ts") ?: JSONObject.NULL)
                .put("pattern", claims(rd.optJSONArray("pattern"))).put("trend", claims(rd.optJSONArray("trend")))
                .put("direction", claims(rd.optJSONArray("direction"))).put("open", opens))
            .put("included", JSONObject().put("notes", include.notes).put("private", include.private).put("you", include.you))
            .put("left_out", JSONObject(left.toMap()))
    }

    /** A tree in words, for a chat (text) or a document (Markdown). */
    fun asText(b: JSONObject, markdown: Boolean = false): String {
        val (h1, h2, li) = if (markdown) Triple("# ", "## ", "- ") else Triple("", "", "• ")
        fun refs(c: JSONObject) = c.optJSONArray("dots")?.takeIf { it.length() > 0 }?.let { a -> " [" + (0 until a.length()).joinToString(", ") { a.optInt(it).toString() } + "]" }.orEmpty()
        val rd = b.getJSONObject("reading")
        val head = rd.optString("title").ifBlank { b.optString("title") }
        val l = arrayListOf("$h1$head")
        if (b.optString("title").isNotBlank() && b.optString("title") != head) l += listOf("", b.optString("title"))
        if (b.optString("purpose").isNotBlank()) l += listOf("", "For: ${b.optString("purpose")}")
        for ((name, key) in listOf("What the dots add up to" to "pattern", "Where it is heading" to "trend", "The direction" to "direction")) {
            val a = rd.optJSONArray(key) ?: continue
            if (a.length() == 0) continue
            l += listOf("", "$h2$name")
            for (k in 0 until a.length()) { val c = a.getJSONObject(k)
                l += if (key == "direction") "${k + 1}. ${c.optString("text")}${refs(c)}" else "$li${c.optString("text")}${refs(c)}" }
        }
        rd.optJSONArray("open")?.takeIf { it.length() > 0 }?.let { a -> l += listOf("", "${h2}Still open"); for (i in 0 until a.length()) l += "$li${a.optString(i)}" }
        val dots = b.getJSONArray("dots")
        if (dots.length() > 0) {
            l += listOf("", "${h2}The dots")
            for (i in 0 until dots.length()) {
                val d = dots.getJSONObject(i)
                val where = d.optString("url").takeIf { it.startsWith("http") }?.let { " ($it)" }.orEmpty()
                val by = d.optString("by")
                val who = if (by.isNotBlank() && by != "me" && by != b.optString("by").ifBlank { "me" }) " — added by $by" else ""
                l += if (d.optString("kind") == "note") "[${d.optInt("n")}] Note: ${d.optString("text").ifBlank { d.optString("title") }}$who"
                else "[${d.optInt("n")}] ${d.optString("title")}$where" + (d.optString("gist").takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()) + who
            }
        }
        l += listOf("", "${dots.length()} dots, joined on " + (if (b.optString("by").isBlank()) "my" else "${b.optString("by")}’s") + " phone with ERA.")
        return l.joinToString("\n")
    }

    // -- the file ------------------------------------------------------------------------------------------------

    /** The file another ERA opens. With a passphrase it is sealed exactly as the laptop seals it: Argon2id (libsodium's
     *  "interactive" cost: 2 passes, 64 MiB) and XSalsa20-Poly1305 (NaCl secretbox). */
    fun seal(b: JSONObject, passphrase: CharArray? = null): ByteArray {
        val raw = b.toString().toByteArray(Charsets.UTF_8)
        if (passphrase == null || passphrase.isEmpty()) return raw
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val nonce = ByteArray(24).also(rnd::nextBytes)
        val key = kdf(passphrase, salt)
        return SEALED + Base64.getEncoder().encode(salt + nonce + secretbox(key, nonce, raw))
    }

    /** Reads a shared tree file. Throws [IllegalArgumentException] with words for the person when it isn't one, is too
     *  big, was made by a newer ERA, or the passphrase is wrong or missing. */
    fun unseal(data: ByteArray, passphrase: CharArray? = null): JSONObject {
        require(data.size <= MAX_FILE) { "That file is too big to be a tree." }
        var body = data
        if (isSealed(data)) {
            require(passphrase != null && passphrase.isNotEmpty()) { "This tree is sealed: it needs its passphrase." }
            val blob = runCatching { Base64.getDecoder().decode(data.copyOfRange(SEALED.size, data.size)) }.getOrNull()
                ?: throw IllegalArgumentException(NOT_A_TREE)
            require(blob.size > 16 + 24 + 16) { NOT_A_TREE }
            val key = kdf(passphrase, blob.copyOfRange(0, 16))
            body = open(key, blob.copyOfRange(16, 40), blob.copyOfRange(40, blob.size)) ?: throw IllegalArgumentException("That passphrase doesn't open this tree.")
        }
        val b = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull() ?: throw IllegalArgumentException(NOT_A_TREE)
        require(b.optString("kind") == KIND && b.optJSONArray("dots") != null && b.opt("v") is Int) { NOT_A_TREE }
        require(b.getInt("v") <= VERSION) { "That tree was made by a newer ERA: update this one to open it." }
        return b
    }

    fun isSealed(data: ByteArray) = data.size >= SEALED.size && data.copyOfRange(0, SEALED.size).contentEquals(SEALED)

    /**
     * Opens a shared tree. A tree you already hold (the same tree sent back with someone's dots) is merged: a dot is
     * the same dot when it is the same link, note or file, so nothing doubles. Otherwise it becomes a new tree, or its
     * dots join [into]. Everything in the file is someone else's text: stored and shown as text, never acted on.
     */
    fun merge(b: JSONObject, into: String? = null, me: String = ""): JSONObject {
        val who = TreeText.clip(b.optString("by"), 40).ifBlank { "someone" }
        val same = b.optString("id")
        val tidOk = Regex("t[0-9a-f]{6,16}").matches(same)
        val (t, new) = when {
            into != null && trees.get(into) != null -> trees.get(into)!! to false
            tidOk && trees.get(same) != null -> trees.get(same)!! to false
            else -> trees.create(TreeText.clip(b.optString("title"), 80).ifBlank { "A shared tree" }, TreeText.clip(b.optString("purpose"), 600),
                origin = "shared by $who", id = if (tidOk) same else null) to true
        }
        val have = trees.dots(t.id).associate { it.uid to it.id }.toMutableMap()
        val arr = b.getJSONArray("dots")
        val rows = (0 until minOf(arr.length(), Trees.MAX_DOTS)).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("uid").isNotBlank() }
        var added = 0
        for (d in rows.filter { it.optString("uid").take(60) !in have }) {
            var by = TreeText.clip(d.optString("by").ifBlank { who }, 40)
            if (by in setOf("me", "you", "")) by = who
            if (me.isNotBlank() && by == me) by = "you"
            val uid = d.optString("uid").take(60)
            val ts = (d.opt("ts") as? Number)?.let { (it.toDouble() * 1000).toLong() } ?: 0L
            val id = if (d.optString("kind") == "note") {
                val text = TreeText.clip(d.optString("text").ifBlank { d.optString("title") }, 600)
                trees.insert(t.id, "note", null, uid, TreeText.clip(text, 80), text, ts, by, JSONObject(), gist = text)
            } else {
                val url = d.optString("url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                trees.insert(t.id, "story", null, uid, TreeText.clip(d.optString("title"), 160).ifBlank { "A dot" },
                    TreeText.clip(d.optString("text").ifBlank { d.optString("gist") }, 1500), ts, by,
                    JSONObject().put("url", url ?: JSONObject.NULL).put("platform", TreeText.clip(d.optString("platform"), 40).ifBlank { if (url != null) "the web" else "from $who" })
                        .put("private", url == null).put("gist_by", "shared"),
                    gist = TreeText.clip(d.optString("gist"), 400), quote = TreeText.clip(d.optString("quote"), 240))
            }
            if (id != null) { have[uid] = id; added++ }
        }
        // their reading, beside yours: its dot numbers become this tree's dots
        val local = rows.filter { it.opt("n") is Int }.associate { it.getInt("n") to have[it.optString("uid").take(60)] }
        val rd = b.optJSONObject("reading") ?: JSONObject()
        fun claims(items: JSONArray?, n: Int) = JSONArray((0 until minOf(n, items?.length() ?: 0)).mapNotNull { i ->
            val c = items!!.optJSONObject(i) ?: return@mapNotNull null
            if (c.optString("text").isBlank()) return@mapNotNull null
            JSONObject().put("text", TreeText.clip(c.optString("text"), 420))
                .put("dots", JSONArray(c.optJSONArray("dots")?.let { a -> (0 until a.length()).mapNotNull { local[a.optInt(it)] } }.orEmpty()))
        })
        val theirs = JSONObject().put("by", who).put("made", rd.opt("ts") as? Number ?: b.opt("made") as? Number ?: JSONObject.NULL)
            .put("title", TreeText.clip(rd.optString("title"), 70)).put("pattern", claims(rd.optJSONArray("pattern"), 4))
            .put("trend", claims(rd.optJSONArray("trend"), 3)).put("direction", claims(rd.optJSONArray("direction"), 6))
            .put("open", JSONArray(rd.optJSONArray("open")?.let { a -> (0 until minOf(4, a.length())).map { TreeText.clip(a.optString(it), 200) }.filter { it.isNotBlank() } }.orEmpty()))
        if (theirs.getJSONArray("pattern").length() > 0 || theirs.getJSONArray("direction").length() > 0) {
            val prev = trees.get(t.id)!!.settings.optJSONArray("shared")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
                .filter { it.optString("by") != who }.takeLast(3)
            trees.update(t.id, settings = mapOf("shared" to JSONArray(prev + theirs)))
        }
        return JSONObject().put("tree", t.id).put("title", t.title).put("added", added).put("already", rows.size - added).put("from", who).put("new", new)
    }

    companion object {
        const val KIND = "action-ai-context-tree"
        const val VERSION = 1
        const val MAX_FILE = 2_000_000
        val SEALED = "AATREE1\n".toByteArray()
        private const val NOT_A_TREE = "That file isn't a tree shared from ERA."

        private fun kdf(pass: CharArray, salt: ByteArray): ByteArray {
            val g = Argon2BytesGenerator()
            g.init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(2).withMemoryAsKB(65536).withParallelism(1).withSalt(salt).build())
            val out = ByteArray(32)
            val bytes = String(pass).toByteArray(Charsets.UTF_8)
            try { g.generateBytes(bytes, out) } finally { bytes.fill(0) }
            return out
        }

        private fun stream(key: ByteArray, nonce: ByteArray) = XSalsa20Engine().apply { init(true, ParametersWithIV(KeyParameter(key), nonce)) }

        private fun tag(polyKey: ByteArray, c: ByteArray): ByteArray =
            ByteArray(16).also { Poly1305().apply { init(KeyParameter(polyKey)); update(c, 0, c.size); doFinal(it, 0) } }

        /** NaCl crypto_secretbox: the first 32 bytes of the XSalsa20 stream key Poly1305; the rest encrypts. tag ‖ ciphertext. */
        fun secretbox(key: ByteArray, nonce: ByteArray, m: ByteArray): ByteArray {
            val s = stream(key, nonce)
            val pk = ByteArray(32).also { s.processBytes(ByteArray(32), 0, 32, it, 0) }
            val c = ByteArray(m.size).also { s.processBytes(m, 0, m.size, it, 0) }
            return tag(pk, c) + c
        }

        fun open(key: ByteArray, nonce: ByteArray, box: ByteArray): ByteArray? {
            if (box.size < 16) return null
            val s = stream(key, nonce)
            val pk = ByteArray(32).also { s.processBytes(ByteArray(32), 0, 32, it, 0) }
            val c = box.copyOfRange(16, box.size)
            if (!MessageDigest.isEqual(tag(pk, c), box.copyOfRange(0, 16))) return null
            return ByteArray(c.size).also { s.processBytes(c, 0, c.size, it, 0) }
        }
    }
}
