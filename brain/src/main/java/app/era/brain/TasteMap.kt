package app.era.brain

import app.era.trees.Evidence
import app.era.trees.TreeText
import app.era.trees.Vec
import app.era.trees.VectorSource
import app.era.trees.WordVectors
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Your taste map (PLAN.md §6.3, the laptop's `context/tastemap.py`): the fine-grained tastes inside what you engage
 * with. Liked items (saves, kept stories, "more like this", opened stories) are grouped by average-linkage
 * clustering; a taste's weight decays over 4, 45 and 365 days; its name is taken from words its own items share and is
 * never negative. Scoring an item: for each taste, how unusually close the item is to it (30 % its centre, 70 % its
 * nearest item) against everyday public stories, plus the taste's weight; tastes combine as a log-sum-exp; "not for
 * me" items push nearby items down. The result is a percentile against the public stories: 0.95 = closer to your taste
 * than 95 % of them.
 *
 * Vectors come from [source] when an embedding model is pinned; until then, word vectors fitted on your items and the
 * public stories (trees' [WordVectors]). Built in memory: nothing here is written but the named tastes.
 */
class TasteMap private constructor(
    val tastes: List<Taste>,
    private val source: VectorSource,
    private val sp: Evidence.Space,
    private val negatives: List<Vec>,
    private val bgScores: DoubleArray,
    private val calib: List<Pair<Double, Double>>,
    private val negCalib: Pair<Double, Double>,
) {
    data class Taste(val key: String, val name: String, val auto: String, val size: Int, val w4: Double, val w45: Double, val w365: Double,
                     val share: Double, val centre: Vec, val near: List<Vec>, val words: List<String>, val since: Long, val shown: Boolean)

    data class Score(val pct: Double, val raw: Double, val taste: Taste?)

    val empty: Boolean get() = tastes.isEmpty()

    fun score(text: String): Score {
        if (tastes.isEmpty()) return Score(0.5, 0.0, null)
        val (raw, best) = rawScore(sp.of(source.vector(text)))
        val pct = if (bgScores.isEmpty()) 0.5 else bgScores.count { it < raw }.toDouble() / bgScores.size
        return Score(pct, raw, best)
    }

    private fun rawScore(x: Vec): Pair<Double, Taste?> {
        val zs = DoubleArray(tastes.size) { k ->
            val t = tastes[k]
            val s = BETA * Evidence.dot(x, t.centre) + (1 - BETA) * (t.near.maxOfOrNull { Evidence.dot(x, it) } ?: 0.0)
            val (mu, sd) = calib[k]
            (s - mu) / sd + GAMMA * ln(max(t.share, 1e-3))
        }
        val m = zs.max()
        val lse = m + ln(zs.sumOf { exp(it - m) })
        val neg = negatives.maxOfOrNull { Evidence.dot(x, it) }?.let { (it - negCalib.first) / negCalib.second } ?: 0.0
        val best = tastes[zs.indices.maxBy { zs[it] }]
        return (lse - NEG_LAMBDA * max(0.0, neg)) to best
    }

    companion object {
        const val DAY = 86_400_000L
        const val TAU = 0.10          // merge level for word vectors (centred embeddings use the laptop's 0.20)
        const val TAU_DENSE = 0.20
        const val BETA = 0.3
        const val GAMMA = 1.2
        const val NEG_LAMBDA = 0.6
        const val SHOW_MIN = 2
        const val MAX_POINTS = 300
        const val NEAR_MAX = 64
        const val BG_MAX = 1500
        const val OPEN_WEIGHT = 0.35
        private val HORIZON = Triple(0.10, 0.45, 0.45)   // lately, last weeks, long run
        private val GENERIC = setOf("stuff", "thing", "content", "video", "post", "reel", "idea", "tip", "misc", "various", "general",
            "best", "new", "top", "latest", "news", "update", "today", "week", "watch", "read", "click", "link", "share", "save")
        private val NEGATIVE = Regex("^(no|not|non|never|less|dont|don't|avoid\\w*|without|anti)$", RegexOption.IGNORE_CASE)

        /**
         * [liked]: positive signals (weight > 0) by item; [disliked]: "not for me"; [background]: everyday public
         * stories (the feed); [names]: your edits, auto name → your name ("" = hidden).
         */
        fun build(liked: List<Signal>, disliked: List<Signal>, background: List<String>, now: Long,
                  names: Map<String, String> = emptyMap(), embed: VectorSource? = null): TasteMap {
            // one point per item: its weights summed; the most recent text
            val items = liked.filter { it.weight > 0 }.groupBy { it.key }.map { (_, g) -> g.maxBy { it.ts } to g }
                .sortedByDescending { (s, g) -> g.sumOf { it.weight * SignalReader.decay(now - it.ts, 45.0) } + s.ts / 1e15 }
                .take(MAX_POINTS)
            val bg = background.take(BG_MAX)
            val source = embed ?: WordVectors.fit(items.map { it.first.text } + bg + disliked.map { it.text })
            val dense = !source.sparse
            val refRaw = bg.map { source.vector(it) }
            val sp = Evidence.Space(refRaw.takeIf { it.size >= 20 }, own = items.map { source.vector(it.first.text) }, sparse = source.sparse)
            val ref = refRaw.map { sp.of(it) }
            val x = items.map { sp.of(source.vector(it.first.text)) }
            val groups = if (x.isEmpty()) emptyList() else Evidence.cluster(x, if (dense) TAU_DENSE else TAU)

            fun horizon(g: List<Int>, half: Double) = g.sumOf { i -> items[i].second.sumOf { it.weight * SignalReader.decay(now - it.ts, half) } }
            val raw = groups.map { g -> Triple(horizon(g, 4.0), horizon(g, 45.0), horizon(g, 365.0)) }
            val blend = raw.map { (a, b, c) -> HORIZON.first * a + HORIZON.second * b + HORIZON.third * c }
            val total = blend.sum().takeIf { it > 0 } ?: 1.0

            val tastes = groups.mapIndexed { k, g ->
                val members = g.map { items[it].first }
                val auto = autoName(members.map { it.text })
                val key = TreeText.sha1(auto.lowercase()).take(10)
                val edited = names[auto]
                val near = g.map { x[it] }.take(NEAR_MAX)
                Taste(key, edited?.takeIf { it.isNotBlank() } ?: auto, auto, g.size, raw[k].first, raw[k].second, raw[k].third, blend[k] / total,
                    Evidence.unit(Evidence.mean(near)), near, words(members.map { it.text }).take(6), members.minOf { it.ts },
                    // two items sharing one word ("cold" brew, "cold" windows) are not yet a taste
                    shown = edited != "" && auto.isNotBlank() && (g.size >= 3 || (g.size >= SHOW_MIN && words(members.map { it.text }).size >= 2)))
            }
            val negatives = disliked.map { sp.of(source.vector(it.text)) }
            // calibration: how close everyday stories come to each taste (fallback spread on a fresh install)
            val calib = tastes.map { t ->
                if (ref.size < 20) 0.0 to 0.12 else {
                    val s = ref.map { r -> BETA * Evidence.dot(r, t.centre) + (1 - BETA) * t.near.maxOf { Evidence.dot(r, it) } }
                    val m = s.average(); m to max(sqrt(s.sumOf { (it - m) * (it - m) } / s.size), 0.03)
                }
            }
            val negCalib = if (ref.size < 20 || negatives.isEmpty()) 0.0 to 0.12 else {
                val s = ref.map { r -> negatives.maxOf { Evidence.dot(r, it) } }; val m = s.average()
                m to max(sqrt(s.sumOf { (it - m) * (it - m) } / s.size), 0.03)
            }
            val partial = TasteMap(tastes, source, sp, negatives, DoubleArray(0), calib, negCalib)
            val bgScores = if (tastes.isEmpty()) DoubleArray(0) else ref.map { partial.rawScore(it).first }.sorted().toDoubleArray()
            return TasteMap(tastes, source, sp, negatives, bgScores, calib, negCalib)
        }

        /** Words the items share, most shared first (each item counts a word once); never negative or generic. */
        fun words(texts: List<String>): List<String> {
            val df = HashMap<String, Int>(); val shown = HashMap<String, String>()
            texts.forEach { t -> TreeText.words(t).forEach { (k, w) -> df[k] = (df[k] ?: 0) + 1; shown.putIfAbsent(k, w) } }
            return df.entries.filter { (k, n) -> (n >= 2 || texts.size == 1) && k !in GENERIC && !NEGATIVE.matches(k) }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length }.thenBy { it.key })
                .map { shown.getValue(it.key) }
        }

        /** A taste's name: its two most shared words ("Swing trading", "Goa beaches"), "" when its items share none. */
        fun autoName(texts: List<String>): String {
            val top = words(texts).take(2)
            // in the order your own items say them ("Palolem beach", "Guitar chords")
            val both = texts.firstOrNull { tx -> top.all { tx.contains(it, ignoreCase = true) } }
            val w = if (both == null) top else top.sortedBy { both.indexOf(it, ignoreCase = true) }
            if (w.isEmpty() || texts.size < SHOW_MIN) return w.firstOrNull()?.let { cap(it) }.orEmpty()
            return cap(w.joinToString(" ") { if (it.all { c -> !c.isLetter() || c.isUpperCase() }) it else it.lowercase() })
        }

        private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
    }
}
