package app.era.trees

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import kotlin.math.max

/**
 * Context trees on the phone (PLAN.md §8B; the laptop's `context/tree.py`): an aim in your words, up to 60 dots,
 * joined by evidence. Everything lives in the encrypted database (tables `trees`, `tree_dots`, `tree_links`,
 * `tree_readings`). Models only write gists, name links and write the reading: see [TreeReader].
 */
class Trees(private val sql: Sql, private val clock: () -> Long = System::currentTimeMillis) {

    data class Tree(val id: String, val title: String, val purpose: String, val created: Long, val updated: Long,
                    val origin: String, val settings: JSONObject) {
        val grow: Boolean get() = settings.optBoolean("grow", false)
        fun branchName(b: Int): String = settings.optJSONObject("branches")?.optString(b.toString()).orEmpty()
    }

    data class Dot(val id: Long, val tree: String, val kind: String, val ref: String?, val uid: String, val title: String,
                   val text: String, val gist: String, val quote: String, val at: Long, val by: String, val meta: JSONObject,
                   val branch: Int?) {
        val url: String? get() = meta.optString("url").takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val topics: List<String> get() = meta.optJSONArray("topics")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        /** A dot anyone could open: a public story or a save with a link. Notes, lines and saves without a link are yours. */
        val public: Boolean get() = kind in setOf("story", "save") && url != null
        fun words(): String = "$title $gist ${topics.joinToString(" ")}"
    }

    data class Thread(val n: Int, val b: Int, val dots: List<Long>, val name: String, val words: List<String>,
                      val first: Long?, val last: Long?, val recent: Int, val pace: String) {
        fun json(): JSONObject = JSONObject().put("n", n).put("dots", JSONArray(dots)).put("name", name).put("words", JSONArray(words))
            .put("first", first ?: JSONObject.NULL).put("last", last ?: JSONObject.NULL).put("recent", recent).put("pace", pace)
    }

    data class Link(val a: Long, val b: Long, val kind: String, val why: String, val strength: Double, val z: Double, val by: String) {
        val label: String get() = RELATIONS[kind] ?: kind
    }

    /** A save of yours, as the trees see it. */
    data class Save(val id: Long, val title: String, val summary: String, val text: String, val url: String?, val at: Long,
                    val kind: String, val tags: List<String>, val modelCard: Boolean, val quotes: List<String>) {
        val platform: String get() = url?.substringAfter("//")?.substringBefore('/')?.removePrefix("www.")?.removePrefix("m.") ?: "a note"
        val uid: String get() = url?.let { TreeText.uidUrl(it) } ?: "save:$id"
        fun words(): String = "$title $summary ${tags.joinToString(" ")}"
    }

    data class Suggestion(val save: Save, val why: String, val near: Long?, val z: Double)
    data class Fit(val tree: String, val title: String, val z: Double, val word: String, val sure: Boolean, val grow: Boolean)
    data class Seed(val key: String, val name: String, val saveIds: List<Long>, val recent: Int)

    // -- trees ---------------------------------------------------------------------------------------------------

    fun create(title: String, purpose: String, origin: String = "you", id: String? = null): Tree {
        require(count() < MAX_TREES) { "You have $MAX_TREES trees, the most ERA keeps." }
        val tid = id ?: ("t" + ByteArray(5).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) })
        val now = clock()
        sql.exec("INSERT INTO trees(id, title, purpose, created, updated, origin, settings) VALUES (?, ?, ?, ?, ?, ?, '{}')",
            tid, TreeText.clip(title, 80).ifBlank { "A tree" }, TreeText.clip(purpose, 600), now, now, origin)
        return get(tid)!!
    }

    fun count(): Int = (sql.one("SELECT count(*) AS n FROM trees")!!["n"] as Number).toInt()

    fun get(id: String): Tree? = sql.one("SELECT * FROM trees WHERE id = ?", id)?.let(::tree)

    fun list(): List<Tree> = sql.rows("SELECT * FROM trees ORDER BY updated DESC").map(::tree)

    private fun tree(r: Map<String, Any?>) = Tree(r["id"] as String, r["title"] as String? ?: "", r["purpose"] as String? ?: "",
        (r["created"] as Number?)?.toLong() ?: 0, (r["updated"] as Number?)?.toLong() ?: 0, r["origin"] as String? ?: "you",
        runCatching { JSONObject(r["settings"] as String? ?: "{}") }.getOrDefault(JSONObject()))

    /** Change the title, the aim or settings (merged key by key). A new aim blanks the gists the model wrote for it. */
    fun update(id: String, title: String? = null, purpose: String? = null, settings: Map<String, Any?> = emptyMap()) {
        val t = get(id) ?: return
        val s = JSONObject(t.settings.toString())
        settings.forEach { (k, v) -> if (v == null) s.remove(k) else s.put(k, v) }
        sql.tx {
            sql.exec("UPDATE trees SET title = ?, purpose = ?, settings = ?, updated = ? WHERE id = ?",
                TreeText.clip(title ?: t.title, 80), TreeText.clip(purpose ?: t.purpose, 600), s.toString(), clock(), id)
            if (purpose != null && purpose != t.purpose)
                sql.exec("UPDATE tree_dots SET gist = '', quote = '' WHERE tree = ? AND kind IN ('save', 'story') AND json_extract(meta, '$.gist_by') = 'model'", id)
        }
    }

    fun delete(id: String) = sql.tx {
        listOf("tree_readings", "tree_links", "tree_dots").forEach { sql.exec("DELETE FROM $it WHERE tree = ?", id) }
        sql.exec("DELETE FROM trees WHERE id = ?", id)
    }

    private fun touch(id: String) = sql.exec("UPDATE trees SET updated = ? WHERE id = ?", clock(), id)

    // -- dots ----------------------------------------------------------------------------------------------------

    fun dots(tid: String): List<Dot> = sql.rows("SELECT * FROM tree_dots WHERE tree = ? ORDER BY id", tid).map {
        Dot((it["id"] as Number).toLong(), it["tree"] as String, it["kind"] as String, it["ref"] as String?, it["uid"] as String,
            it["title"] as String? ?: "", it["text"] as String? ?: "", it["gist"] as String? ?: "", it["quote"] as String? ?: "",
            (it["at"] as Number?)?.toLong() ?: 0, it["added_by"] as String? ?: "you",
            runCatching { JSONObject(it["meta"] as String? ?: "{}") }.getOrDefault(JSONObject()), (it["branch"] as Number?)?.toInt())
    }

    /** Adds a dot; returns its id, or null when the tree already holds it or is full. */
    fun insert(tid: String, kind: String, ref: String?, uid: String, title: String, text: String, at: Long, by: String,
               meta: JSONObject, gist: String = "", quote: String = ""): Long? {
        if (dotCount(tid) >= MAX_DOTS) return null
        if (sql.one("SELECT 1 AS x FROM tree_dots WHERE tree = ? AND uid = ?", tid, uid) != null) return null
        sql.exec("""INSERT INTO tree_dots(tree, kind, ref, uid, title, text, gist, quote, at, added_by, meta, branch)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)""",
            tid, kind, ref, uid.take(60), TreeText.clip(title, 160), text.take(4000), TreeText.clip(gist, 400), TreeText.clip(quote, 240),
            at, TreeText.clip(by, 40).ifBlank { "you" }, meta.toString())
        touch(tid)
        return sql.lastId()
    }

    fun dotCount(tid: String): Int = (sql.one("SELECT count(*) AS n FROM tree_dots WHERE tree = ?", tid)!!["n"] as Number).toInt()

    fun addSave(tid: String, saveId: Long, by: String = "you"): Long? {
        val s = save(saveId) ?: return null
        if (sql.one("SELECT 1 AS x FROM tree_dots WHERE tree = ? AND kind = 'save' AND ref = ?", tid, saveId.toString()) != null) return null
        val text = listOf(s.summary, s.text).filter { it.isNotBlank() }.joinToString("\n")
        val quote = s.quotes.firstNotNullOfOrNull { q -> TreeText.ownWords(q, text).takeIf { it.isNotEmpty() } }.orEmpty()
        val meta = JSONObject().put("url", s.url ?: JSONObject.NULL).put("platform", s.platform).put("topics", JSONArray(s.tags))
            .put("gist_by", if (s.modelCard) "card" else "")
        val id = insert(tid, "save", saveId.toString(), s.uid, s.title, text, s.at, by, meta,
            gist = if (s.modelCard) s.summary else "", quote = quote)
        if (id != null) dropOffer(tid, saveId)
        return id
    }

    fun addNote(tid: String, note: String): Long? {
        val text = TreeText.clip(note, 600)
        if (text.isBlank()) return null
        return insert(tid, "note", null, "note:" + TreeText.sha1(text).take(16), TreeText.clip(text, 80), text, clock(), "you",
            JSONObject(), gist = text)
    }

    /** A line of your Context Wallet (never a vault value: lines never hold one). */
    fun addLine(tid: String, lineId: Long, family: String, text: String): Long? =
        insert(tid, "line", lineId.toString(), "line:$lineId", TreeText.clip(text, 80), text, clock(), "you",
            JSONObject().put("family", family), gist = text)

    fun removeDot(tid: String, dotId: Long) = sql.tx {
        sql.exec("DELETE FROM tree_links WHERE tree = ? AND (a = ? OR b = ?)", tid, dotId, dotId)
        sql.exec("DELETE FROM tree_dots WHERE tree = ? AND id = ?", tid, dotId)
        touch(tid)
    }

    fun setGist(dotId: Long, gist: String, quote: String, by: String) = sql.exec(
        "UPDATE tree_dots SET gist = ?, quote = ?, meta = json_set(coalesce(meta, '{}'), '$.gist_by', ?) WHERE id = ?",
        TreeText.clip(gist, 400), TreeText.clip(quote, 240), by, dotId)

    // -- your saves ----------------------------------------------------------------------------------------------

    private val SAVE_SQL = """SELECT s.id, s.shared_at, s.kind, i.title, i.url, i.card_text, c.json FROM saves s
        JOIN items i ON i.id = s.item_id LEFT JOIN cards c ON c.save_id = s.id"""

    fun save(id: Long): Save? = sql.one("$SAVE_SQL WHERE s.id = ?", id)?.let(::saveOf)

    /** Saves that have been read (a card by rules or by the model), newest first. */
    fun saves(limit: Int = REF_MAX, since: Long = 0): List<Save> =
        sql.rows("$SAVE_SQL WHERE s.status IN ('rules', 'carded') AND s.shared_at >= ? ORDER BY s.shared_at DESC LIMIT ?", since, limit).map(::saveOf)

    private fun saveOf(r: Map<String, Any?>): Save {
        val card = runCatching { JSONObject(r["json"] as String? ?: "{}") }.getOrDefault(JSONObject())
        val raw = (r["card_text"] as String?).orEmpty()
        val quotes = card.optJSONObject("fields")?.let { f -> f.keys().asSequence().mapNotNull { f.optJSONObject(it)?.optString("quote") }.toList() }.orEmpty()
        val title = card.optString("title").ifBlank { (r["title"] as String?).orEmpty() }.ifBlank { TreeText.clip(raw, 80) }.ifBlank { "A save" }
        return Save((r["id"] as Number).toLong(), title, card.optString("summary"), raw, r["url"] as String?,
            (r["shared_at"] as Number?)?.toLong() ?: 0, card.optString("kind").ifBlank { (r["kind"] as String?).orEmpty() },
            card.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            card.optString("writer").let { it.isNotBlank() && it != "rules" }, quotes.filter { it.isNotBlank() })
    }

    // -- the evidence --------------------------------------------------------------------------------------------

    /** The vectors of one moment: fitted on your library, with the reference set to measure "unusually close" by. */
    inner class Space(val key: String) {
        private val library = saves()
        val source: VectorSource = vectors ?: WordVectors.fit(library.map { saveText(it) })
        private val raw = library.associate { it.id to source.vector(saveText(it)) }
        val space = Evidence.Space(raw.values.toList().takeIf { it.isNotEmpty() }, sparse = source.sparse)
        fun of(text: String): Vec = space.of(source.vector(text))
        /** A save's vector is the very one in the reference set, so it is left out of its own measure. */
        fun ofSave(id: Long): Vec? = raw[id]?.let { space.of(it) }
    }

    @Volatile private var cached: Space? = null

    /** The library's vectors, made again only when a save is added, read or deleted (or the vector source changes). */
    fun space(): Space {
        val r = sql.one("""SELECT (SELECT count(*) FROM saves) AS n, (SELECT max(id) FROM saves) AS m,
                           (SELECT count(*) FROM cards) AS c, (SELECT count(*) FROM cards WHERE grounded = 1) AS g""")!!
        val key = "${r["n"]}:${r["m"]}:${r["c"]}:${r["g"]}:${vectors?.id}"
        return cached?.takeIf { it.key == key } ?: Space(key).also { cached = it }
    }

    /** An embedding model's vectors, once one is pinned; null uses word vectors fitted on your library. */
    var vectors: VectorSource? = null

    fun saveText(s: Save) = "${s.title}. ${s.summary} ${s.tags.joinToString(" ")} ${s.text.take(1500)}"
    fun dotText(d: Dot) = "${d.title}. ${d.gist} ${d.topics.joinToString(" ")} ${d.text.take(1500)}"

    class Ev(val dots: List<Dot>, val x: List<Vec>, val z: Array<DoubleArray>, val sp: Space)

    fun evidence(dots: List<Dot>): Ev {
        val sp = space()
        val x = dots.map { d -> (if (d.kind == "save") d.ref?.toLongOrNull()?.let(sp::ofSave) else null) ?: sp.of(dotText(d)) }
        return Ev(dots, x, if (x.isEmpty()) emptyArray() else Evidence.z(x, sp.space), sp)
    }

    /** The branches as they stand, biggest first; a dot joined to nothing is on its own. A dot added since the tree
     *  was last sorted sits with the branch it is nearest (if it is near one) until the next reading. */
    fun threads(tid: String, dots: List<Dot> = dots(tid), now: Long = clock(), ev: Ev = evidence(dots)): List<Thread> {
        val t = get(tid)
        val pos = dots.indices.associateBy { dots[it].id }
        val by = LinkedHashMap<Int, MutableList<Dot>>()
        val loose = ArrayList<Dot>()
        val sortedBefore = dots.any { it.branch != null }
        val outZ = Evidence.OUT_Z
        if (!sortedBefore) {
            groups(ev).forEachIndexed { k, g -> by[k + 1] = g.map { dots[it] }.toMutableList() }
            val used = by.values.flatten().map { it.id }.toSet()
            loose += dots.filter { it.id !in used }
        } else {
            dots.filter { (it.branch ?: 0) > 0 }.forEach { by.getOrPut(it.branch!!) { mutableListOf() } += it }
            for (d in dots.filter { (it.branch ?: 0) == 0 }) {
                if (d.branch == null && by.isNotEmpty()) {
                    val i = pos.getValue(d.id)
                    var best: Int? = null; var score = outZ
                    for ((b, mem) in by) {
                        val zs = mem.filter { it.id != d.id }.map { ev.z[i][pos.getValue(it.id)] }.sortedDescending().take(2)
                        if (zs.isNotEmpty() && zs.average() >= score) { best = b; score = zs.average() }
                    }
                    if (best != null) { by.getValue(best) += d; continue }
                }
                loose += d
            }
        }
        val raw = by.map { (b, mem) -> b to mem.sortedWith(compareBy({ it.at }, { it.id })) } + loose.map { 0 to listOf(it) }
        val ordered = raw.sortedWith(compareBy({ -it.second.size }, { it.second.minOfOrNull { d -> d.at } ?: 0 }))
        val named = names(ordered.map { it.second })
        return ordered.mapIndexed { k, (b, mem) ->
            val ts = mem.map { it.at }.filter { it > 0 }
            val (p, recent) = Evidence.pace(ts, now)
            val given = if (sortedBefore && b > 0) t?.branchName(b).orEmpty() else ""
            Thread(k + 1, b, mem.map { it.id }, given.ifBlank { named[k].first }, named[k].second, ts.minOrNull(), ts.maxOrNull(), recent, p)
        }
    }

    private fun groups(ev: Ev): List<List<Int>> {
        if (ev.dots.size < 2) return emptyList()
        val near = ev.z.map { r -> r.max() }
        val inl = ev.dots.indices.filter { near[it] >= Evidence.OUT_Z }
        return Evidence.byEvidence(ev.x, ev.z, inl).filter { it.size >= 2 }.sortedByDescending { it.size }
    }

    /** Names from each branch's own words: the ones most of its dots use and the other branches don't. */
    private fun names(groups: List<List<Dot>>): List<Pair<String, List<String>>> {
        class W(val all: Map<String, Int>, val titled: Map<String, Int>, val shown: Map<String, String>, val phrase: String)
        val ws = groups.map { mem ->
            val all = HashMap<String, Int>(); val titled = HashMap<String, Int>(); val shown = HashMap<String, String>()
            val phrases = HashMap<String, Int>()
            for (d in mem) {
                TreeText.words(d.title).forEach { (k, w) -> titled[k] = (titled[k] ?: 0) + 1; shown.putIfAbsent(k, w) }
                TreeText.words("${d.title} ${d.gist}").forEach { (k, w) -> all[k] = (all[k] ?: 0) + 1; shown.putIfAbsent(k, w) }
                d.topics.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet().forEach { phrases[it] = (phrases[it] ?: 0) + 1 }
            }
            W(all, titled, shown, phrases.entries.sortedWith(compareBy({ -it.value }, { it.key })).firstOrNull { it.value >= 2 }?.key.orEmpty())
        }
        return groups.mapIndexed { i, mem ->
            val m = mem.size.toDouble()
            val scored = ws[i].all.mapNotNull { (k, c) ->
                val share = c / m
                if (share < 0.5 && c < 2) return@mapNotNull null
                val other = ws.indices.filter { it != i }.maxOfOrNull { o -> (ws[o].all[k] ?: 0) / groups[o].size.toDouble() } ?: 0.0
                listOf(share - other, (ws[i].titled[k] ?: 0).toDouble(), k.length.toDouble()) to k
            }.sortedWith { a, b -> (0..2).map { b.first[it].compareTo(a.first[it]) }.firstOrNull { it != 0 } ?: b.second.compareTo(a.second) }
            val words = scored.filter { it.first[0] > 0.25 }.map { ws[i].shown.getValue(it.second) }.take(4)
            var name = TreeText.clip(mem.first().title, 40)
            if (mem.size > 1) {
                val two = words.take(2).map { w -> if (w.all { !it.isLetter() || it.isUpperCase() }) w else w.lowercase() }
                val n = ws[i].phrase.ifBlank { two.joinToString(" and ") }
                if (n.isNotBlank()) name = n.replaceFirstChar { it.uppercaseChar() }
            }
            name to words
        }
    }

    /** Sorts the tree again by the evidence and stores each dot's branch (0: joined to nothing). A branch keeps the
     *  name it had when most of its dots were in that branch before. */
    fun group(tid: String, dots: List<Dot> = dots(tid), ev: Ev = evidence(dots)): Int {
        val t = get(tid) ?: return 0
        val gs = groups(ev)
        val old = dots.associate { it.id to (it.branch ?: 0) }
        val oldNames = t.settings.optJSONObject("branches") ?: JSONObject()
        val names = JSONObject()
        sql.tx {
            sql.exec("UPDATE tree_dots SET branch = 0 WHERE tree = ?", tid)
            gs.forEachIndexed { k, g ->
                val ids = g.map { dots[it].id }
                ids.forEach { sql.exec("UPDATE tree_dots SET branch = ? WHERE id = ?", k + 1, it) }
                val was = ids.groupingBy { old[it] ?: 0 }.eachCount().filterKeys { it > 0 }.maxByOrNull { it.value }
                if (was != null && was.value * 2 >= ids.size) oldNames.optString(was.key.toString()).takeIf { it.isNotBlank() }?.let { names.put((k + 1).toString(), it) }
            }
        }
        update(tid, settings = mapOf("branches" to names))
        return gs.size
    }

    // -- links ---------------------------------------------------------------------------------------------------

    data class Pair2(val a: Dot, val b: Dot, val j: Evidence.Join)

    /** The links the evidence makes now (within a branch to the nearest two; across branches only when very close). */
    fun joins(tid: String, dots: List<Dot> = dots(tid), ev: Ev = evidence(dots), threads: List<Thread> = threads(tid, dots, ev = ev)): List<Pair2> {
        val branch = HashMap<Long, Int>()
        threads.filter { it.dots.size >= 2 }.forEach { th -> th.dots.forEach { branch[it] = th.n } }
        val of = IntArray(dots.size) { branch[dots[it].id] ?: 0 }
        return Evidence.join(ev.z, of, LongArray(dots.size) { dots[it].at }, dots.map { it.words() })
            .map { Pair2(dots[it.a], dots[it.b], it) }
    }

    fun links(tid: String): List<Link> = sql.rows("SELECT * FROM tree_links WHERE tree = ? ORDER BY strength DESC", tid).map {
        Link((it["a"] as Number).toLong(), (it["b"] as Number).toLong(), it["kind"] as String? ?: "same_thread", it["reason"] as String? ?: "",
            (it["strength"] as Number?)?.toDouble() ?: 0.1, (it["z"] as Number?)?.toDouble() ?: 0.0, it["named_by"] as String? ?: "phone")
    }

    /** Stores the links; [named] holds what the model called a pair (a link it named before keeps its name). */
    fun saveLinks(tid: String, pairs: List<Pair2>, named: Map<Pair<Long, Long>, Pair<String, String>>): List<Link> {
        val old = links(tid).filter { it.by == "model" }.associateBy { setOf(it.a, it.b) }
        val out = pairs.map { p ->
            val (kind, why, by) = named[p.a.id to p.b.id]?.let { Triple(it.first, it.second, "model") }
                ?: old[setOf(p.a.id, p.b.id)]?.let { Triple(it.kind, it.why, "model") }
                ?: Triple(if (p.j.bridge) "other_angle" else "same_thread",
                    if (p.j.word.isNotBlank()) "Both about ${p.j.word}" else "Close in what they say", "phone")
            Link(p.a.id, p.b.id, kind, TreeText.clip(why, 140), p.j.strength, p.j.z, by)
        }
        sql.tx {
            sql.exec("DELETE FROM tree_links WHERE tree = ?", tid)
            out.forEach { sql.exec("INSERT OR REPLACE INTO tree_links(tree, a, b, kind, reason, strength, z, named_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                tid, it.a, it.b, it.kind, it.why, it.strength, it.z, it.by) }
        }
        return out
    }

    /** Which pairs still need a name from the model (a link named before keeps its name). */
    fun unnamed(tid: String, pairs: List<Pair2>): List<Pair2> {
        val old = links(tid).filter { it.by == "model" }.map { setOf(it.a, it.b) }.toSet()
        return pairs.filter { setOf(it.a.id, it.b.id) !in old }
    }

    // -- signals -------------------------------------------------------------------------------------------------

    /** What the dots show when counted: what recurs, what bridges branches, the order, what is picking up or quiet. */
    fun signals(dots: List<Dot>, threads: List<Thread>, links: List<Link>): JSONObject {
        val words = HashMap<String, Int>(); val shown = HashMap<String, String>()
        dots.forEach { d -> TreeText.words(d.words()).forEach { (k, w) -> words[k] = (words[k] ?: 0) + 1; shown.putIfAbsent(k, w) } }
        val need = max(2, (0.3 * dots.size + 0.5).toInt())
        val recurring = words.entries.filter { it.value >= need }
            .sortedWith(compareBy({ -it.value }, { -it.key.length }, { it.key })).take(6)
            .map { JSONObject().put("word", shown[it.key]).put("dots", it.value) }
        val of = threads.flatMap { th -> th.dots.map { it to th.n } }.toMap()
        val reach = HashMap<Long, MutableSet<Int>>()
        for (ln in links) {
            val ta = of[ln.a]; val tb = of[ln.b]
            if (ta != null && tb != null && ta != tb) { reach.getOrPut(ln.a) { mutableSetOf() } += tb; reach.getOrPut(ln.b) { mutableSetOf() } += ta }
        }
        val bridges = reach.entries.sortedWith(compareBy({ -it.value.size }, { it.key })).take(6)
            .map { (i, v) -> JSONObject().put("dot", i).put("threads", JSONArray((v + of.getValue(i)).sorted())) }
        return JSONObject().put("recurring", JSONArray(recurring)).put("bridges", JSONArray(bridges))
            .put("order", JSONArray(threads.filter { it.first != null }.sortedBy { it.first }.map { it.n }))
            .put("picking_up", JSONArray(threads.filter { it.pace in setOf("picking_up", "new") && it.dots.size >= 2 }.map { it.n }))
            .put("quiet", JSONArray(threads.filter { it.pace == "quiet" }.map { it.n }))
    }

    // -- what belongs with a tree --------------------------------------------------------------------------------

    /** For each candidate text: (how well it belongs, the word it shares with its nearest dot, that dot); 0 when it
     *  doesn't. With dots: the mean of how unusually close it is to its two nearest dots and to the tree or one of its
     *  branches (FIT_MIN). With only an aim: how close it is to the aim (AIM_Z). */
    fun fit(dots: List<Dot>, candidates: List<String>, purpose: String = "", ev: Ev = evidence(dots),
            vecs: List<Vec?> = emptyList()): List<Triple<Double, String, Dot?>> {
        if (candidates.isEmpty()) return emptyList()
        val c = candidates.mapIndexed { i, s -> vecs.getOrNull(i) ?: ev.sp.of(s) }
        if (dots.isNotEmpty()) {
            val (mu, sd) = Evidence.background(ev.x, ev.sp.space)
            val parts = LinkedHashMap<Int, List<Int>>()
            dots.indices.filter { (dots[it].branch ?: 0) > 0 }.groupBy { dots[it].branch!! }.forEach { (b, l) -> parts[b] = l }
            if (parts.isEmpty() && dots.size >= 4) groups(ev).forEachIndexed { k, g -> parts[k + 1] = g }
            val cens = listOf(Evidence.unit(Evidence.mean(ev.x))) + parts.values.filter { it.size >= 2 }.map { g -> Evidence.unit(Evidence.mean(g.map { ev.x[it] })) }
            val (cmu, csd) = Evidence.background(cens, ev.sp.space)
            return c.mapIndexed { i, v ->
                val zs = ev.x.indices.map { j -> (Evidence.dot(v, ev.x[j]) - mu[j]) / sd[j] }
                val order = zs.indices.sortedByDescending { zs[it] }
                val k = order[0]
                val top = order.take(2).map { zs[it] }.average()
                val zc = cens.indices.maxOf { j -> (Evidence.dot(v, cens[j]) - cmu[j]) / csd[j] }
                val score = if (dots.size >= 2) (top + zc) / 2.0 else zs[k] - 0.5
                Triple(if (score >= Evidence.FIT_MIN) score else 0.0, TreeText.sharedTopic(dots[k].words(), candidates[i]), dots[k])
            }
        }
        if (purpose.isBlank()) return candidates.map { Triple(0.0, "", null) }
        val a = ev.sp.of(purpose)
        val (mu, sd) = Evidence.background(listOf(a), ev.sp.space)
        return c.mapIndexed { i, v ->
            val z = (Evidence.dot(v, a) - mu[0]) / sd[0]
            Triple(if (z >= Evidence.AIM_Z) z else 0.0, TreeText.sharedTopic(purpose, candidates[i]), null)
        }
    }

    /** Saves of yours that belong with a tree (or with an aim, before there is a tree), best first, each with why. */
    fun suggest(tid: String?, purpose: String = "", limit: Int = 8): List<Suggestion> {
        val dots = tid?.let { dots(it) }.orEmpty()
        val t = tid?.let { get(it) }
        val inside = dots.filter { it.kind == "save" }.mapNotNull { it.ref }.toSet()
        val uids = dots.map { it.uid }.toSet()
        val rows = saves().filter { it.id.toString() !in inside && it.uid !in uids }
        if (rows.isEmpty()) return emptyList()
        val ev = evidence(dots)
        val fit = fit(dots, rows.map(::saveText), purpose.ifBlank { if (dots.isEmpty()) t?.purpose.orEmpty() else "" }, ev,
            rows.map { ev.sp.ofSave(it.id) })
        return rows.indices.sortedByDescending { fit[it].first }.takeWhile { fit[it].first > 0 }.take(limit).map { i ->
            val (z, word, near) = fit[i]
            val why = (if (near != null) "goes with “${TreeText.clip(near.title, 48)}”" else "close to your aim") +
                (if (word.isNotBlank() && near != null) " · both about $word" else if (word.isNotBlank()) " · about $word" else "")
            Suggestion(rows[i], why, near?.id, Math.round(z * 10) / 10.0)
        }
    }

    /** Which of your trees a save belongs with (asked once it has been read). `sure`: close enough for a tree that
     *  grows on its own to take it without asking. */
    fun fits(saveId: Long): List<Fit> {
        val s = save(saveId) ?: return emptyList()
        return list().mapNotNull { t ->
            val dots = dots(t.id)
            if (dots.size < 2 || dots.any { (it.kind == "save" && it.ref == saveId.toString()) || it.uid == s.uid }) return@mapNotNull null
            val ev = evidence(dots)
            val (z, word, _) = fit(dots, listOf(saveText(s)), "", ev, listOf(ev.sp.ofSave(s.id))).first()
            if (z > 0) Fit(t.id, t.title, Math.round(z * 10) / 10.0, word, z >= Evidence.GROW_MIN, t.grow) else null
        }
    }

    /** After a save is read: trees that grow on their own take it when sure; the others are offered it. */
    fun placeSave(saveId: Long): List<Fit> {
        val fits = fits(saveId)
        for (f in fits) {
            if (f.grow && f.sure) addSave(f.tree, saveId, by = "grew")
            else offer(f.tree, saveId)
        }
        return fits
    }

    fun offers(tid: String): List<Long> = get(tid)?.settings?.optJSONArray("offers")?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty()

    private fun offer(tid: String, saveId: Long) {
        val now = offers(tid)
        if (saveId !in now) update(tid, settings = mapOf("offers" to JSONArray((now + saveId).takeLast(12))))
    }

    fun dropOffer(tid: String, saveId: Long) {
        val now = offers(tid)
        if (saveId in now) update(tid, settings = mapOf("offers" to JSONArray(now - saveId)))
    }

    /**
     * Trees forming on their own (PLAN.md §8B, §11 "You're researching X"): a burst of related saves of the last 45
     * days, at least four with two from the last two weeks, that no tree of yours holds most of already.
     */
    fun seeds(limit: Int = 4, now: Long = clock()): List<Seed> {
        val rows = saves(limit = 400, since = now - Evidence.QUIET_DAYS * Evidence.DAY)
        if (rows.size < 4) return emptyList()
        val sp = space()
        val x = rows.map { sp.ofSave(it.id) ?: sp.of(saveText(it)) }
        val z = Evidence.z(x, sp.space)
        val outZ = Evidence.OUT_Z + 0.5
        val inl = rows.indices.filter { i -> z[i].max() >= outZ }
        val inTree = sql.rows("SELECT tree, ref FROM tree_dots WHERE kind = 'save'").groupBy({ it["tree"] as String }, { it["ref"] as String? })
            .mapValues { it.value.filterNotNull().toSet() }
        val groups = Evidence.byEvidence(x, z, inl, outZ).filter { it.size >= 4 }
        val named = names(groups.map { g -> g.map { i -> Dot(rows[i].id, "", "save", null, "", rows[i].title, "", rows[i].summary, "", rows[i].at, "", JSONObject().put("topics", JSONArray(rows[i].tags)), null) } })
        return groups.mapIndexedNotNull { k, g ->
            val ids = g.map { rows[it].id }
            val mine = ids.map { it.toString() }.toSet()
            if (inTree.values.any { (it intersect mine).size * 2 >= mine.size }) return@mapIndexedNotNull null
            val recent = g.count { now - rows[it].at <= Evidence.RECENT_DAYS * Evidence.DAY }
            if (recent < 2) return@mapIndexedNotNull null
            Seed(TreeText.sha1(ids.sorted().take(3).joinToString(",")).take(12), named[k].first, ids.take(24), recent)
        }.sortedByDescending { it.recent + 0.1 * it.saveIds.size }.take(limit)
    }

    // -- readings ------------------------------------------------------------------------------------------------

    /** Changes when the aim or the set of dots changes: a reading with another signature is out of date. */
    fun signature(tid: String): String {
        val t = get(tid) ?: return ""
        val uids = sql.rows("SELECT uid FROM tree_dots WHERE tree = ? ORDER BY uid", tid).joinToString(",") { it["uid"] as String }
        return TreeText.sha1(t.purpose + "|" + uids).take(16)
    }

    fun reading(tid: String): JSONObject? = sql.one("SELECT * FROM tree_readings WHERE tree = ? ORDER BY id DESC LIMIT 1", tid)?.let {
        runCatching { JSONObject(it["json"] as String).put("ts", it["created"]).put("sig", it["signature"]).put("by", it["by"]) }.getOrNull()
    }

    fun stale(tid: String): Boolean = reading(tid)?.optString("sig") != signature(tid)

    fun storeReading(tid: String, sig: String, body: JSONObject) = sql.tx {
        sql.exec("INSERT INTO tree_readings(tree, json, signature, by, created) VALUES (?, ?, ?, ?, ?)",
            tid, body.toString(), sig, body.optString("by", "counts"), clock())
        sql.exec("DELETE FROM tree_readings WHERE tree = ? AND id NOT IN (SELECT id FROM tree_readings WHERE tree = ? ORDER BY id DESC LIMIT 5)", tid, tid)
        touch(tid)
    }

    /** Trees whose reading is out of date, most recently changed first. */
    fun staleTrees(): List<Tree> = list().filter { dotCount(it.id) >= 2 && stale(it.id) }

    companion object {
        const val MAX_DOTS = 60
        const val MAX_TREES = 100
        const val REF_MAX = 3000
        val RELATIONS = linkedMapOf("builds_on" to "builds on", "same_thread" to "same thread", "supports" to "backs it up",
            "other_angle" to "another angle", "applies" to "puts it to use")
        val PACES = mapOf("new" to "new", "picking_up" to "picking up", "steady" to "steady", "quiet" to "gone quiet", "single" to "")
    }
}
