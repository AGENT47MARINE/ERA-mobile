package app.era.brain

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp

/** Something For You might show: a public story, one of your saves coming back, a radar card, an intent, an insight. */
data class Candidate(val kind: String, val id: String, val title: String, val summary: String, val url: String?, val source: String,
                     val category: String?, val ts: Long, val text: String = "$title. $summary")

/** A candidate with its score, the features it was scored on and the top 1–2 "because" reasons (PLAN.md §11.3). */
data class Scored(val c: Candidate, val score: Double, val features: DoubleArray, val because: List<String>, val category: String?)

/**
 * The For You ranking (PLAN.md §11 "For You ranking (v1 baseline)"):
 *   score = (0.75 · taste-map percentile + 0.25 · interest score) × slot factor + novelty bonus
 * then the learned ranker reorders the top 50 once it has been promoted. The learned ranker is logistic regression
 * over [FEATURES], trained on your feedback; it switches on after [MIN_FEEDBACK] feedback events and is promoted only
 * if it beats the baseline on your newest fifth of feedback, held out (the laptop's L2a rule).
 */
class Ranker(private val profile: Interests.Profile, private val taste: TasteMap, private val model: TasteModel?,
             private val modelSpace: TasteModel.Space?, private val learned: Learned?, private val crossApp: Map<String, String>,
             private val sourcePrior: Map<String, Double>, private val slot: Int, private val now: Long) {

    fun score(c: Candidate): Scored {
        val t = taste.score(c.text)
        val rel = Taxonomy.match(c.text).ifEmpty { c.category?.let { listOf(it to 1.0) }.orEmpty() }
        val muted = rel.firstOrNull()?.first in profile.muted
        val interest = rel.sumOf { (id, r) -> r * profile.blended(id, slot) }
        val main = rel.maxByOrNull { (id, r) -> r * profile.blended(id, slot) }?.first ?: c.category
        val slotF = main?.let { profile.slotFactor(it, slot) } ?: 1.0
        val cross = crossApp.entries.firstOrNull { (name, _) -> name.length >= 3 && Regex("\\b" + Regex.escape(name) + "\\b", RegexOption.IGNORE_CASE).containsMatchIn(c.text) }
        val interestX = (interest * (if (cross != null) 1.5 else 1.0)).coerceAtMost(1.0)
        val top = profile.top(5)
        val novelty = if (main != null && main !in top && t.pct >= 0.85 && !taste.empty) NOVELTY else 0.0
        val fresh = exp(-(now - c.ts).coerceAtLeast(0) / (2.0 * DAY))
        val tm = if (model != null && modelSpace != null) kotlin.math.tanh(model.score(c.text, modelSpace)) else 0.0
        val src = sourcePrior[c.source] ?: 0.0
        val features = doubleArrayOf(if (taste.empty) 0.5 else t.pct, interestX, slotF - 1.0, fresh, tm, src, if (c.kind == "resurface") 1.0 else 0.0)
        var base = (0.75 * features[0] + 0.25 * interestX) * slotF + novelty
        if (muted) base *= 0.1
        val score = learned?.takeIf { it.promoted }?.let { 0.5 * base + 0.5 * it.p(features) } ?: base

        val because = ArrayList<Pair<Double, String>>()
        if (!taste.empty && t.pct >= 0.8 && t.taste?.shown == true) because += t.pct to "Close to your taste for “${t.taste.name}”"
        main?.let { id ->
            val wk = profile.week[id] ?: 0
            val nm = Taxonomy.name(id).lowercase()
            when {
                wk >= 2 -> because += (0.6 + 0.05 * wk) to "You saved or kept $wk things about $nm this week"
                id in top.take(3) -> because += 0.55 to "You're into $nm"
            }
            if (slotF >= 1.1) because += 0.5 to "You often look at $nm on ${Slots.name(slot)}"
        }
        if (cross != null) because += 0.9 to "You saw ${cross.key} in both ${cross.value} this week"
        if (novelty > 0) because += 0.4 to "Something new, near what you like"
        if (c.kind == "resurface") because.add(0, 1.0 to "You saved this ${ago(c.ts)}")
        return Scored(c, score, features, because.sortedByDescending { it.first }.map { it.second }.distinct().take(2), main)
    }

    fun rank(cands: List<Candidate>): List<Scored> {
        val s = cands.map(::score).sortedByDescending { it.score }
        return s
    }

    private fun ago(ts: Long): String {
        val d = ((now - ts) / DAY).toInt()
        return when { d <= 1 -> "yesterday"; d < 7 -> "$d days ago"; d < 14 -> "a week ago"; d < 60 -> "${d / 7} weeks ago"; else -> "${d / 30} months ago" }
    }

    /** The learned ranker: weights over [FEATURES] and whether it beat the baseline on held-out feedback. */
    class Learned(val w: DoubleArray, val b: Double, val promoted: Boolean, val auc: Double, val baseAuc: Double, val n: Int) {
        fun p(x: DoubleArray): Double = TasteModel.sigmoid(b + TasteModel.dot(w, x))
        fun json(): JSONObject = JSONObject().put("w", JSONArray(w.toList())).put("b", b).put("promoted", promoted)
            .put("auc", auc).put("base_auc", baseAuc).put("n", n)

        companion object {
            fun load(j: JSONObject?): Learned? {
                if (j == null) return null
                val a = j.optJSONArray("w") ?: return null
                if (a.length() != FEATURES.size) return null
                return Learned(DoubleArray(a.length()) { a.getDouble(it) }, j.optDouble("b"), j.optBoolean("promoted"),
                    j.optDouble("auc"), j.optDouble("base_auc"), j.optInt("n"))
            }
        }
    }

    companion object {
        const val DAY = 86_400_000L
        const val NOVELTY = 0.05
        const val MIN_FEEDBACK = 50
        const val RERANK_TOP = 50
        val FEATURES = listOf("taste", "interest", "slot", "fresh", "taste_model", "source", "resurface")

        fun baseline(x: DoubleArray): Double = (0.75 * x[0] + 0.25 * x[1]) * (1.0 + x[2])

        /**
         * Rows: (features when shown, label: kept / more / opened = 1, not for me = 0, time). Trains on the older
         * four fifths, tests on the newest fifth; promoted only if its AUC beats the baseline's there.
         */
        fun train(rows: List<Triple<DoubleArray, Int, Long>>): Learned? {
            if (rows.size < MIN_FEEDBACK || rows.map { it.second }.distinct().size < 2) return null
            val sorted = rows.sortedBy { it.third }
            val cut = (sorted.size * 0.8).toInt()
            val (train, test) = sorted.take(cut) to sorted.drop(cut)
            val (w, b) = logistic(train)
            val auc = auc(test.map { TasteModel.sigmoid(b + TasteModel.dot(w, it.first)) to it.second })
            val baseAuc = auc(test.map { baseline(it.first) to it.second })
            val (wAll, bAll) = logistic(sorted)
            return Learned(wAll, bAll, auc > baseAuc + 0.01, auc, baseAuc, rows.size)
        }

        private fun logistic(rows: List<Triple<DoubleArray, Int, Long>>, steps: Int = 400, lr: Double = 0.5, l2: Double = 0.01): Pair<DoubleArray, Double> {
            val k = FEATURES.size
            val w = DoubleArray(k); var b = 0.0
            repeat(steps) {
                val g = DoubleArray(k) { 2 * l2 * w[it] }; var gb = 0.0
                for ((x, y, _) in rows) {
                    val e = TasteModel.sigmoid(b + TasteModel.dot(w, x)) - y
                    for (j in 0 until k) g[j] += e * x[j] / rows.size
                    gb += e / rows.size
                }
                for (j in 0 until k) w[j] -= lr * g[j]
                b -= lr * gb
            }
            return w to b
        }

        /** Area under the ROC curve: the chance a liked item scores above a disliked one (ties count half). */
        fun auc(scored: List<Pair<Double, Int>>): Double {
            val pos = scored.filter { it.second == 1 }.map { it.first }
            val neg = scored.filter { it.second == 0 }.map { it.first }
            if (pos.isEmpty() || neg.isEmpty()) return 0.5
            var s = 0.0
            for (p in pos) for (n in neg) s += if (p > n) 1.0 else if (p == n) 0.5 else 0.0
            return s / (pos.size * neg.size)
        }
    }
}
