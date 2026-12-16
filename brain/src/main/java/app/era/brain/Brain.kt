package app.era.brain

import app.era.feed.Article
import app.era.feed.Source
import app.era.feed.Sources
import app.era.trees.Trees
import app.era.trees.VectorSource
import app.era.wallet.CardView
import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One card in For You. [actions] are what its buttons do (see [Brain.act]). */
data class Card(val kind: String, val key: String, val title: String, val body: String, val because: List<String>, val url: String?,
                val source: String, val category: String?, val ts: Long, val actions: List<String>, val ref: Long? = null,
                val features: DoubleArray? = null)

/**
 * The phone's personalisation (PLAN.md M5): interests, the taste map, the taste model, time-of-day profiles, combining
 * apps, the feed and its ranking, For You with "because" lines, feedback, spotting intent, the life-admin radar and
 * the widgets' snapshot. Everything stays in the encrypted database; only the fixed public feeds are fetched.
 *
 * What each part may read follows your consent: [gates] says, at the moment of asking, whether saves, the feed, the
 * vault and trees are on.
 */
class Brain(
    private val sql: Sql,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val gates: () -> Gates = { Gates() },
    private val cards: () -> List<CardView> = { emptyList() },
    private val trees: () -> Trees? = { null },
    /** The pinned embedding table when it is installed (R9.4); word vectors otherwise. */
    private val vectors: () -> VectorSource? = { null },
) {
    data class Gates(val saves: Boolean = true, val feed: Boolean = true, val vault: Boolean = false, val trees: Boolean = false)

    val state = State(sql, clock)
    val interests = Interests(sql, state)
    private val reader = SignalReader(sql, zone)

    /** Everything ranking needs, built from the database and kept until something it was built from changes. */
    class Model(val key: String, val profile: Interests.Profile, val taste: TasteMap, val tasteModel: TasteModel?, val space: TasteModel.Space,
                val learned: Ranker.Learned?, val crossApp: Map<String, String>, val sourcePrior: Map<String, Double>, val signals: List<Signal>)

    @Volatile private var cached: Model? = null

    private fun key(): String {
        val r = sql.one("""SELECT (SELECT count(*) FROM saves) AS s, (SELECT max(id) FROM saves) AS sm, (SELECT count(*) FROM events) AS e,
            (SELECT max(id) FROM events) AS em, (SELECT count(*) FROM feed_items) AS f, (SELECT count(*) FROM cards) AS c,
            (SELECT group_concat(name || version) FROM model_state WHERE name LIKE 'brain.%' OR name IN ('taste_model', 'ranker')) AS v,
            (SELECT count(*) FROM context_lines WHERE family = 'rules') AS r""")!!
        return "${r.values.joinToString(":")}:${gates()}:${LocalDate.now(zone)}:${vectors()?.id}"
    }

    fun model(now: Long = clock()): Model {
        val k = key()
        cached?.takeIf { it.key == k }?.let { return it }
        val g = gates()
        val signals = reader.all(now, saves = g.saves)
        val profile = interests.build(signals, now, write = false)
        val background = if (g.feed) feedTexts(BG_MAX) else emptyList()
        val names = state.get(State.TASTE_NAMES)?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()
        val liked = signals.filter { it.weight > 0 }.map { if (it.kind == "viewed") it.copy(weight = it.weight * TasteMap.OPEN_WEIGHT / Weights.STAYED_LONG) else it }
        val embed = vectors()
        val taste = TasteMap.build(liked, signals.filter { it.weight <= Weights.NOT_FOR_ME / 2 }, background, now, names, embed)
        val space = TasteModel.Space(embed = embed)
        val tm = TasteModel.load(state.get(State.TASTE_MODEL), space.k, space.src)
        val learned = Ranker.Learned.load(state.get(State.RANKER))
        val m = Model(k, profile, taste, tm, space, learned, crossApp(signals, now), sourcePrior(), signals)
        cached = m
        return m
    }

    fun ranker(m: Model = model(), now: Long = clock()) =
        Ranker(m.profile, m.taste, m.tasteModel, m.space, m.learned, m.crossApp, m.sourcePrior, Slots.of(now, zone), now)

    // -- the nightly rebuild (charging) and after feedback --------------------------------------------------------

    /** Interests (written), taste model and ranker retrained, named tastes written, the feed scored, the insight. */
    fun rebuild(now: Long = clock()): Model {
        val g = gates()
        val signals = reader.all(now, saves = g.saves)
        interests.build(signals, now, write = true)
        val space = TasteModel.Space(embed = vectors())
        state.put(State.TASTE_MODEL, TasteModel.train(signals, space).json())
        Ranker.train(rankerRows())?.let { state.put(State.RANKER, it.json(), "auc ${"%.3f".format(it.auc)} vs ${"%.3f".format(it.baseAuc)}") }
        cached = null
        val m = model(now)
        sql.tx {
            sql.exec("DELETE FROM taste_clusters")
            m.taste.tastes.filter { it.shown }.forEach { t ->
                sql.exec("INSERT INTO taste_clusters(name, centroid, w4, w45, w365, updated) VALUES (?, NULL, ?, ?, ?, ?)", t.name, t.w4, t.w45, t.w365, now)
            }
        }
        if (g.feed) scoreFeed(m, now)
        if (Instant.ofEpochMilli(now).atZone(zone).dayOfWeek == DayOfWeek.SUNDAY) insight(m, now)?.let { state.put(State.INSIGHT, it) }
        return m
    }

    // -- the feed ---------------------------------------------------------------------------------------------------

    /** Stories from one source, stored once (by link). Returns how many were new. */
    fun store(source: Source, articles: List<Article>, now: Long = clock()): Int {
        var n = 0
        sql.tx {
            for (a in articles) {
                if (sql.one("SELECT id FROM feed_items WHERE url = ?", a.link) != null) continue
                val cat = Taxonomy.match("${a.title}. ${a.summary}", 1).firstOrNull()?.takeIf { it.second >= 0.5 }?.first ?: source.interest
                sql.exec("""INSERT INTO feed_items(url, source, category, title, summary, published, base_score, reasons, shown, fetched)
                    VALUES (?, ?, ?, ?, ?, ?, NULL, NULL, 0, ?)""", a.link, source.key, cat, a.title, a.summary, a.published ?: now, now)
                n++
            }
        }
        return n
    }

    /** Stories older than 14 days go, unless you kept them (SYSTEM-DESIGN.md §3.1 retention). */
    fun retention(now: Long = clock()) {
        sql.exec("""DELETE FROM feed_items WHERE fetched < ? AND id NOT IN
            (SELECT target_id FROM feedback WHERE target_kind = 'feed' AND action = 'keep')""", now - FEED_DAYS * DAY)
        sql.exec("DELETE FROM feedback WHERE ts < ?", now - 365 * DAY)
    }

    fun scoreFeed(m: Model = model(), now: Long = clock()) {
        val r = ranker(m, now)
        val rows = sql.rows("SELECT id, url, source, category, title, summary, published FROM feed_items WHERE fetched >= ?", now - FRESH_DAYS * DAY)
        sql.tx {
            rows.forEach { row ->
                val s = r.score(story(row))
                sql.exec("UPDATE feed_items SET base_score = ?, reasons = ? WHERE id = ?", s.score, JSONArray(s.because).toString(), row["id"])
            }
        }
    }

    private fun story(r: Map<String, Any?>) = Candidate("story", "feed:${r["id"]}", r["title"] as String? ?: "", r["summary"] as String? ?: "",
        r["url"] as String?, r["source"] as String? ?: "", r["category"] as String?, (r["published"] as Number?)?.toLong() ?: 0)

    private fun feedTexts(n: Int): List<String> = sql.rows("SELECT title, summary FROM feed_items ORDER BY fetched DESC LIMIT ?", n)
        .map { "${it["title"]}. ${it["summary"] ?: ""}" }

    fun sourceName(key: String): String = Sources.ALL.firstOrNull { it.key == key }?.name ?: key

    // -- For You ----------------------------------------------------------------------------------------------------

    /** The ranked feed: this week's insight, a radar card or an intent near the top, then stories and old saves coming back. */
    fun forYou(now: Long = clock(), limit: Int = 40): List<Card> {
        val g = gates()
        val m = model(now)
        val r = ranker(m, now)
        val hidden = sql.rows("SELECT target_kind, target_id FROM feedback WHERE action IN ('not_for_me', 'keep', 'dismiss')")
            .map { "${it["target_kind"]}:${it["target_id"]}" }.toSet()
        val dismissed = state.dismissed()
        val out = ArrayList<Card>()
        insightCard(now)?.takeIf { it.key !in dismissed }?.let { out += it }
        if (g.vault) out += radar(m, now).filter { it.key !in dismissed }.take(2)
        if (g.trees && g.saves) out += intents(now).filter { it.key !in dismissed }.take(1)
        val cands = ArrayList<Candidate>()
        if (g.feed) sql.rows("""SELECT id, url, source, category, title, summary, published FROM feed_items WHERE fetched >= ?
            ORDER BY coalesce(base_score, 0) DESC, published DESC LIMIT 150""", now - FRESH_DAYS * DAY)
            .filter { "feed:${it["id"]}" !in hidden }.forEach { cands += story(it) }
        if (g.saves) cands += resurface(m, now)
        val ranked = r.rank(cands)
        ranked.take(limit).forEach { s ->
            val c = s.c
            out += Card(c.kind, c.id, c.title, c.summary, s.because, c.url, if (c.kind == "story") sourceName(c.source) else "Your save",
                s.category, c.ts, listOf(Feedback.KEEP, Feedback.NOT_FOR_ME, Feedback.MORE, Feedback.OPEN),
                c.id.substringAfter(':').toLongOrNull(), s.features)
        }
        val shown = ranked.take(limit).filter { it.c.kind == "story" }.mapNotNull { it.c.id.substringAfter(':').toLongOrNull() }
        if (shown.isNotEmpty()) sql.exec("UPDATE feed_items SET shown = shown + 1 WHERE id IN (${shown.joinToString(",")})")
        return out
    }

    /**
     * Feedback on a card (Keep · Not for me · More like this · Open), or "dismiss" on a radar, intent or insight card.
     * Becomes an event (§6.2 weights) that interests, the taste map and the taste model learn from, and a row for the
     * learned ranker. The taste model retrains right away (milliseconds).
     */
    fun act(card: Card, action: String, now: Long = clock()) {
        val slot = Slots.of(now, zone)
        if (action == Feedback.DISMISS || card.kind in setOf("radar", "intent", "insight")) { state.dismiss(card.key); cached = null; return }
        val (kind, weight) = Weights.feedback(action) ?: return
        val itemId: Long? = when (card.kind) {
            "story" -> sql.one("SELECT id FROM items WHERE item_key = ?", "feed:${card.url}")?.let { (it["id"] as Number).toLong() } ?: run {
                sql.exec("""INSERT INTO items(app, item_key, url, title, card_text, lang, first_seen, last_seen) VALUES ('feed', ?, ?, ?, ?, 'en', ?, ?)""",
                    "feed:${card.url}", card.url, card.title, card.body, now, now)
                sql.lastId()
            }
            "resurface" -> card.ref?.let { sid -> (sql.one("SELECT item_id FROM saves WHERE id = ?", sid)?.get("item_id") as Number?)?.toLong() }
            else -> null
        }
        sql.tx {
            if (itemId != null) sql.exec("""INSERT INTO events(ts, app, surface, kind, item_id, dwell_ms, weight, topics, handles, lang, source, slot)
                VALUES (?, 'era', 'for_you', ?, ?, NULL, ?, ?, NULL, NULL, 'feedback', ?)""", now, kind, itemId, weight,
                card.category?.let { Taxonomy.name(it) }, slot)
            sql.exec("INSERT INTO feedback(target_kind, target_id, action, ts, slot) VALUES (?, ?, ?, ?, ?)",
                if (card.kind == "story") "feed" else "save", card.ref ?: 0, action, now, slot)
        }
        card.features?.let { f -> rankerRow(f, if (action == Feedback.NOT_FOR_ME) 0 else 1, now) }
        // the taste model learns at once; the rest at the nightly rebuild (or the next time For You opens)
        runCatching { state.put(State.TASTE_MODEL, TasteModel.train(reader.all(now, saves = gates().saves), TasteModel.Space(embed = vectors())).json()) }
        cached = null
    }

    private fun rankerRow(f: DoubleArray, label: Int, now: Long) {
        val j = state.get(State.RANKER_DATA) ?: JSONObject().put("rows", JSONArray())
        val rows = j.getJSONArray("rows")
        rows.put(JSONObject().put("x", JSONArray(f.toList())).put("y", label).put("t", now))
        val keep = JSONArray(); val from = maxOf(0, rows.length() - RANKER_ROWS)
        for (i in from until rows.length()) keep.put(rows.get(i))
        state.put(State.RANKER_DATA, JSONObject().put("rows", keep))
    }

    fun rankerRows(): List<Triple<DoubleArray, Int, Long>> {
        val a = state.get(State.RANKER_DATA)?.optJSONArray("rows") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i); val x = o.getJSONArray("x")
            if (x.length() != Ranker.FEATURES.size) null else Triple(DoubleArray(x.length()) { x.getDouble(it) }, o.getInt("y"), o.getLong("t"))
        }
    }

    // -- resurfacing (§11.6) ----------------------------------------------------------------------------------------

    /** Old saves come back at 1, 3, 7 and 21 days, at most 2 a day; the strongest engaged and best fitting first. */
    fun resurface(m: Model, now: Long): List<Candidate> {
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).toString()
        val st = state.get(State.RESURFACE) ?: JSONObject()
        val stages = st.optJSONObject("stage") ?: JSONObject()
        val todays = st.optString("day") == today
        val picked = if (todays) st.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty() else emptyList()
        val engaged = sql.rows("SELECT target_id, count(*) AS n FROM feedback WHERE target_kind = 'save' AND action IN ('keep', 'more') GROUP BY target_id")
            .associate { (it["target_id"] as Number).toLong() to (it["n"] as Number).toInt() }
        val chosen = if (todays) picked else {
            val due = sql.rows("""SELECT s.id, s.shared_at, i.url, i.title, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id
                LEFT JOIN cards c ON c.save_id = s.id WHERE s.shared_at <= ? ORDER BY s.shared_at DESC LIMIT 500""", now - DAY).filter { r ->
                val id = (r["id"] as Number).toLong()
                val s = stages.optJSONObject(id.toString())
                val stage = s?.optInt("s") ?: 0
                // due by its age, and (after the first time) the gap between two intervals since it last came back
                stage < INTERVALS.size && now - (r["shared_at"] as Number).toLong() >= INTERVALS[stage] * DAY &&
                    (s == null || now - s.optLong("t") >= (INTERVALS[stage] - INTERVALS[stage - 1]) * DAY)
            }
            if (due.isEmpty()) emptyList() else {
                due.sortedByDescending { r -> (engaged[(r["id"] as Number).toLong()] ?: 0) + m.taste.score(SignalReader.saveText(r)).pct }
                    .take(RESURFACE_PER_DAY).map { (it["id"] as Number).toLong() }
            }.also { ids ->
                ids.forEach { stages.put(it.toString(), JSONObject().put("s", (stages.optJSONObject(it.toString())?.optInt("s") ?: 0) + 1).put("t", now)) }
                state.put(State.RESURFACE, JSONObject().put("day", today).put("ids", JSONArray(ids)).put("stage", stages))
            }
        }
        return chosen.mapNotNull { id ->
            sql.one("""SELECT s.id, s.shared_at, i.url, i.title, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id
                LEFT JOIN cards c ON c.save_id = s.id WHERE s.id = ?""", id)?.let { r ->
                val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
                val title = card?.optString("title").orEmpty().ifBlank { (r["title"] as String?).orEmpty() }.ifBlank { (r["card_text"] as String?).orEmpty().take(80) }
                Candidate("resurface", "save:$id", title.ifBlank { "A save" }, card?.optString("summary").orEmpty(), r["url"] as String?, "save", null,
                    (r["shared_at"] as Number).toLong(), SignalReader.saveText(r))
            }
        }
    }

    // -- the life-admin radar (§11.8) -------------------------------------------------------------------------------

    /**
     * A Wallet date coming up meets what you've been looking at: car insurance ending in 30 days while you look at
     * cars. Offered as a "compare and renew" task. Only the card's title and date are used, never its number.
     */
    fun radar(m: Model, now: Long): List<Card> {
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        val recent = m.signals.filter { it.weight > 0 && now - it.ts <= RADAR_LOOK_DAYS * DAY }
        return cards().mapNotNull { c ->
            val (verb, d) = c.keyDate() ?: return@mapNotNull null
            val days = ChronoUnit.DAYS.between(today, d)
            if (days < 0 || days > RADAR_DAYS) return@mapNotNull null
            val related = RADAR[c.type].orEmpty().toMutableSet()
            if (c.type == "insurance_policy" && Regex("(?i)car|bike|motor|vehicle").containsMatchIn(c.title)) related += "cars"
            if (c.type == "insurance_policy" && Regex("(?i)health|medi").containsMatchIn(c.title)) related += "health"
            val words = app.era.trees.TreeText.keys(c.title).filter { it !in setOf("policy", "insurance", "card", "bill") }
            val hits = recent.filter { s ->
                Taxonomy.match(s.text).any { (id, r) -> id in related && r >= 0.3 } ||
                    (words.isNotEmpty() && app.era.trees.TreeText.keys(s.text).any { it in words })
            }
            if (hits.size < RADAR_MIN_HITS) return@mapNotNull null
            val about = hits.flatMap { Taxonomy.match(it.text) }.filter { it.first in related }.groupBy { it.first }.maxByOrNull { it.value.size }?.key
            val looking = about?.let { Taxonomy.name(it).lowercase() } ?: "things like it"
            Card("radar", "radar:${c.id}:$d", "${c.title} $verb ${showDate(d, today)}",
                "You've been looking at $looking lately. Compare options and renew before it runs out?",
                listOf("Your ${c.title.lowercase()} $verb in $days days", "${hits.size} things you looked at in the last two weeks"),
                null, "Wallet", about, now, listOf("task", Feedback.DISMISS), ref = c.id)
        }.sortedBy { it.title }
    }

    // -- spotting intent (§11.7) ------------------------------------------------------------------------------------

    /** A burst of related saves becomes "You're researching X", offered as a new Context tree. */
    fun intents(now: Long): List<Card> {
        val t = trees() ?: return emptyList()
        return runCatching { t.seeds(limit = 2, now = now) }.getOrDefault(emptyList()).map { s ->
            Card("intent", "intent:${s.key}", "You're researching ${s.name.lowercase()}",
                "${s.saveIds.size} saves about it, ${s.recent} in the last two weeks. Make it a tree to gather them and get a reading?",
                listOf("${s.recent} related saves in the last two weeks"), null, "Trees", null, now, listOf("tree", Feedback.DISMISS))
        }
    }

    /** "Make it a tree" on an intent card: a tree in ERA's words, holding the burst's saves. Returns the tree's id. */
    fun makeTree(card: Card, now: Long = clock()): String? {
        val t = trees() ?: return null
        val seed = t.seeds(limit = 4, now = now).firstOrNull { "intent:${it.key}" == card.key } ?: return null
        val tree = t.create(seed.name.replaceFirstChar { it.uppercase() }, "What I'm finding out about ${seed.name.lowercase()}", origin = "era")
        seed.saveIds.forEach { t.addSave(tree.id, it, by = "era") }
        state.dismiss(card.key); cached = null
        return tree.id
    }

    // -- combining apps (§11.2) -------------------------------------------------------------------------------------

    /** Creators and topics seen in two apps (Instagram and Chrome, or YouTube) within 7 days: name → "Instagram and Chrome". */
    fun crossApp(signals: List<Signal>, now: Long): Map<String, String> {
        val apps = HashMap<String, MutableSet<String>>(); val last = HashMap<String, Long>()
        signals.filter { now - it.ts <= 7 * DAY && it.weight > 0 }.forEach { s ->
            s.handles.forEach { h -> val k = h.trim().removePrefix("@").lowercase(); if (k.length >= 3) { apps.getOrPut(k) { HashSet() } += s.app; last[k] = maxOf(last[k] ?: 0, s.ts) } }
        }
        val out = apps.filter { (_, a) -> (a intersect WATCHED_APPS).size >= 2 }
            .mapValues { (_, a) -> (a intersect WATCHED_APPS).sorted().joinToString(" and ") { it.replaceFirstChar { c -> c.uppercase() } } }
        if (apps.isNotEmpty()) sql.tx {
            apps.forEach { (k, a) ->
                sql.exec("DELETE FROM entities WHERE kind = 'handle' AND name = ?", k)
                sql.exec("INSERT INTO entities(kind, name, name_alt, apps, score, last_seen) VALUES ('handle', ?, NULL, ?, ?, ?)",
                    k, JSONArray(a.sorted()).toString(), if (k in out) 1.5 else 1.0, last[k])
            }
        }
        return out
    }

    private fun sourcePrior(): Map<String, Double> {
        val rows = sql.rows("""SELECT f.source AS source, b.action AS action, count(*) AS n FROM feedback b JOIN feed_items f ON f.id = b.target_id
            WHERE b.target_kind = 'feed' GROUP BY f.source, b.action""")
        val pos = HashMap<String, Int>(); val neg = HashMap<String, Int>()
        rows.forEach { r -> val s = r["source"] as String; val n = (r["n"] as Number).toInt()
            if (r["action"] == Feedback.NOT_FOR_ME) neg[s] = (neg[s] ?: 0) + n else pos[s] = (pos[s] ?: 0) + n }
        return (pos.keys + neg.keys).associateWith { s -> ((pos[s] ?: 0) - (neg[s] ?: 0)).toDouble() / ((pos[s] ?: 0) + (neg[s] ?: 0) + 3) }
    }

    // -- the weekly insight (Sundays) -------------------------------------------------------------------------------

    fun insight(m: Model, now: Long): JSONObject? {
        val week = m.signals.filter { now - it.ts <= 7 * DAY && it.weight > 0 }
        if (week.size < 3) return null
        val saves = week.count { it.kind == "shared" }
        val kept = week.count { it.kind == "saved" || it.kind == "liked" }
        val up = m.profile.week.keys.filter { it !in m.profile.muted }.map { it to m.profile.trend(it) }.filter { it.second >= 2 }.sortedByDescending { it.second }
        val down = m.profile.lastWeek.keys.map { it to m.profile.trend(it) }.filter { it.second <= -2 }.sortedBy { it.second }
        val newTaste = m.taste.tastes.filter { it.shown && now - it.since <= 7 * DAY }.maxByOrNull { it.w4 }
        val parts = ArrayList<String>()
        parts += listOfNotNull(if (saves > 0) "$saves save${if (saves == 1) "" else "s"}" else null,
            if (kept > 0) "$kept stor${if (kept == 1) "y" else "ies"} kept or liked" else null).joinToString(" and ").ifBlank { "${week.size} things" } + " this week."
        up.firstOrNull()?.let { (id, d) -> parts += "More about ${Taxonomy.name(id).lowercase()} than last week (+$d)." }
        down.firstOrNull()?.let { (id, _) -> parts += "Quieter on ${Taxonomy.name(id).lowercase()}." }
        newTaste?.let { parts += "A new taste: “${it.name}”." }
        val day = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
        return JSONObject().put("week", day.toString()).put("text", parts.joinToString(" ")).put("at", now)
    }

    private fun insightCard(now: Long): Card? {
        val j = state.get(State.INSIGHT) ?: return null
        if (now - j.optLong("at") > 7 * DAY) return null
        return Card("insight", "insight:${j.optString("week")}", "Your week", j.optString("text"), emptyList(), null, "ERA", null,
            j.optLong("at"), listOf(Feedback.DISMISS))
    }

    // -- the widgets' snapshot (§12, SYSTEM-DESIGN.md §2.4: widgets never query the database) ------------------------

    /** "Next for you" (one card) and "Your taste" (top 3 tastes with this week's trend). Sensitive interests left out. */
    fun snapshot(now: Long = clock()): JSONObject {
        val m = model(now)
        val next = runCatching { forYouPeek(now) }.getOrNull()
        val tastes = m.taste.tastes.filter { it.shown }.sortedByDescending { it.share }.take(3).map { t ->
            JSONObject().put("name", t.name).put("trend", when { t.w4 > 0.25 * t.w45 + 0.5 -> "up"; t.w4 < 0.05 * t.w45 -> "quiet"; else -> "steady" })
        }
        val top = m.profile.top(5).filter { Taxonomy.BY_ID[it]?.sensitive != true }.take(3).map { Taxonomy.name(it) }
        return JSONObject().put("at", now).put("next", next ?: JSONObject.NULL).put("tastes", JSONArray(tastes)).put("interests", JSONArray(top))
    }

    private fun forYouPeek(now: Long): JSONObject? {
        val c = forYou(now, limit = 5).firstOrNull { it.kind == "story" || it.kind == "resurface" || it.kind == "radar" } ?: return null
        if (c.category?.let { Taxonomy.BY_ID[it]?.sensitive } == true) return null
        return JSONObject().put("title", c.title).put("because", c.because.firstOrNull() ?: c.source).put("kind", c.kind)
    }

    // -- You: names of your tastes ------------------------------------------------------------------------------------

    fun renameTaste(auto: String, name: String) {
        val j = state.get(State.TASTE_NAMES) ?: JSONObject()
        val clean = name.trim().take(40)
        if (clean.isNotEmpty() && Regex("^(no|not|never|less|don'?t|avoid)\\b", RegexOption.IGNORE_CASE).containsMatchIn(clean)) return
        state.put(State.TASTE_NAMES, j.put(auto, clean)); cached = null
    }

    fun hideTaste(auto: String) { state.put(State.TASTE_NAMES, (state.get(State.TASTE_NAMES) ?: JSONObject()).put(auto, "")); cached = null }

    fun invalidate() { cached = null }

    /** Erase one save (PLAN.md §8D "erase per item"): its card, its events and feedback, its dots in trees, then the item. */
    fun forgetSave(saveId: Long) {
        sql.tx {
            val item = (sql.one("SELECT item_id FROM saves WHERE id = ?", saveId)?.get("item_id") as Number?)?.toLong()
            sql.exec("DELETE FROM cards WHERE save_id = ?", saveId)
            // a tapped reel's queued frames and sound (their files are swept by MediaQueue.housekeep) and what was read from them
            sql.exec("DELETE FROM media_queue WHERE save_id = ?", saveId)
            sql.exec("DELETE FROM reel_reads WHERE save_id = ?", saveId)
            sql.exec("DELETE FROM tree_dots WHERE kind = 'save' AND ref = ?", saveId.toString())
            sql.exec("DELETE FROM feedback WHERE target_kind = 'save' AND target_id = ?", saveId)
            sql.exec("DELETE FROM saves WHERE id = ?", saveId)
            if (item != null) {
                sql.exec("DELETE FROM events WHERE item_id = ? AND source IN ('share', 'feedback')", item)
                if (sql.one("SELECT 1 AS x FROM events WHERE item_id = ?", item) == null) sql.exec("DELETE FROM items WHERE id = ?", item)
            }
        }
        cached = null
    }

    companion object {
        const val DAY = 86_400_000L
        const val FEED_DAYS = 14L
        const val FRESH_DAYS = 3L
        const val BG_MAX = 1500
        const val RANKER_ROWS = 2000
        val INTERVALS = listOf(1L, 3L, 7L, 21L)
        const val RESURFACE_PER_DAY = 2
        const val RADAR_DAYS = 45L
        const val RADAR_LOOK_DAYS = 14L
        const val RADAR_MIN_HITS = 2
        val WATCHED_APPS = setOf("instagram", "chrome", "youtube")

        /** Which interests make a Wallet card's date worth raising. */
        val RADAR: Map<String, Set<String>> = mapOf(
            "vehicle" to setOf("cars"), "driving_licence" to setOf("cars"), "passport" to setOf("travel"), "visa" to setOf("travel"),
            "ticket" to setOf("travel", "events"), "health_insurance" to setOf("health", "money"), "medical" to setOf("health"),
            "insurance_policy" to setOf("money"), "loan" to setOf("money", "property"), "rent_agreement" to setOf("property", "home"),
            "property" to setOf("property", "home"), "subscription" to setOf("movies_tv", "music", "gaming", "tech_ai"),
            "education" to setOf("exams", "learning"), "warranty_invoice" to setOf("gadgets", "home"), "tax" to setOf("money"),
        )

        private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        fun showDate(d: LocalDate, today: LocalDate): String = ChronoUnit.DAYS.between(today, d).let { n ->
            when (n) { 0L -> "today"; 1L -> "tomorrow"; else -> "on ${d.format(SHORT)}" }
        }
    }
}
