package app.era.trees

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A vector, stored sparsely: slot numbers in rising order and their values (a dense vector lists every slot). */
class Vec(val dim: Int, val idx: IntArray, val v: DoubleArray) {
    companion object {
        fun dense(a: DoubleArray) = Vec(a.size, IntArray(a.size) { it }, a)
        fun of(dim: Int, slots: Map<Int, Double>): Vec {
            val keys = slots.keys.filter { slots.getValue(it) != 0.0 }.sorted().toIntArray()
            return Vec(dim, keys, DoubleArray(keys.size) { slots.getValue(keys[it]) })
        }
    }
}

/**
 * Where meaning vectors come from. The engine only needs unit vectors in which related texts sit closer than
 * unrelated ones; "unusually close" is always judged against your own library, so the source can change (an
 * embedding model once one is pinned, SYSTEM-DESIGN §6) without changing the rules.
 */
interface VectorSource {
    /** Changes when vectors from this source stop being comparable with earlier ones. */
    val id: String
    /** Mostly zeros (word vectors): measured without centring and with a trimmed background (see [Evidence.Space]). */
    val sparse: Boolean get() = false
    fun vector(text: String): Vec
}

/**
 * Until an embedding model is pushed: word vectors. Each specific word (TreeText.words) of your library has its own
 * slot (no hashing: two words sharing a slot made unrelated saves look close), weighted by its rarity in your library
 * (idf), so words all your saves use count for little. A word the library has never seen is hashed into a separate,
 * much larger range.
 */
class WordVectors private constructor(private val idf: Map<String, Double>, private val slot: Map<String, Int>,
                                      private val unseen: Double) : VectorSource {
    override val id = "words-1"
    override val sparse = true

    override fun vector(text: String): Vec {
        val v = HashMap<Int, Double>()
        val tf = HashMap<String, Int>()      // a word said five times weighs a little more than one said once
        TOKEN.findAll(text).forEach { m -> TreeText.keys(m.value).firstOrNull()?.let { tf[it] = (tf[it] ?: 0) + 1 } }
        for ((w, c) in tf) {
            val s = slot[w] ?: (slot.size + (TreeText.sha1(w).substring(0, 7).toLong(16) % UNSEEN_SLOTS).toInt())
            v[s] = (v[s] ?: 0.0) + (1.0 + ln(c.toDouble())) * (idf[w] ?: unseen)
        }
        return Evidence.unit(Vec.of(slot.size + UNSEEN_SLOTS, v))
    }

    companion object {
        const val UNSEEN_SLOTS = 1 shl 20
        private val TOKEN = Regex("[A-Za-z][A-Za-z0-9+#&'-]*")

        /** Fitted on your library: every save and every dot's text. */
        fun fit(library: List<String>): WordVectors {
            val df = HashMap<String, Int>()
            library.forEach { t -> TreeText.keys(t).forEach { df[it] = (df[it] ?: 0) + 1 } }
            val n = library.size.toDouble()
            val slots = HashMap<String, Int>().also { m -> df.keys.sorted().forEachIndexed { i, w -> m[w] = i } }
            return WordVectors(df.mapValues { (_, d) -> ln((n + 1) / (d + 1)) + 1.0 }, slots, ln(n + 1) + 1.0)
        }
    }
}

/** The measure of "unusually close" and the joins (techniques/context-trees.md: the measure, joins, links, signals). */
object Evidence {
    const val OUT_Z = 2.5
    const val LINK_IN = 1.5
    const val LINKS_PER_DOT = 2
    const val BRIDGE_Z = 4.5
    const val BRIDGES_MAX = 3
    const val SPLIT_MIN = 6
    const val SPLIT_SIL = 0.10
    const val FIT_MIN = 3.75
    const val GROW_MIN = 4.25
    const val AIM_Z = 2.5
    const val SELF = 0.985
    const val REF_MAX = 3000
    const val RECENT_DAYS = 14
    const val QUIET_DAYS = 45
    const val DAY = 86_400_000L
    /** The smallest spread a sparse background may have (tuned on the synthetic library in the tests; retuned in M2). */
    const val SPARSE_SD = 0.05
    /** A sparse background leaves out at most this many of a dot's closest saves (a subject rarely has more). */
    const val TRIM_MAX = 50

    fun dot(a: Vec, b: Vec): Double {
        var s = 0.0; var i = 0; var j = 0
        val ai = a.idx; val bi = b.idx
        while (i < ai.size && j < bi.size) when {
            ai[i] == bi[j] -> { s += a.v[i] * b.v[j]; i++; j++ }
            ai[i] < bi[j] -> i++
            else -> j++
        }
        return s
    }

    fun unit(x: Vec): Vec {
        val n = sqrt(dot(x, x)).coerceAtLeast(1e-12)
        return Vec(x.dim, x.idx, DoubleArray(x.v.size) { x.v[it] / n })
    }

    fun mean(rows: List<Vec>): Vec {
        val m = HashMap<Int, Double>()
        rows.forEach { r -> r.idx.forEachIndexed { k, i -> m[i] = (m[i] ?: 0.0) + r.v[k] } }
        return Vec.of(rows.first().dim, m.mapValues { it.value / rows.size })
    }

    /** x − k·m (only the slots either uses). */
    fun minus(x: Vec, m: Vec, k: Double): Vec {
        val out = HashMap<Int, Double>()
        x.idx.forEachIndexed { j, i -> out[i] = x.v[j] }
        m.idx.forEachIndexed { j, i -> out[i] = (out[i] ?: 0.0) - k * m.v[j] }
        return Vec.of(x.dim, out)
    }

    /**
     * Centring on your library: x → unit(x − mean). Removes what all your saves have in common. For sparse word vectors
     * there is nothing dense to remove, so [sparse] skips the centring; and since a small library may hold many saves on
     * one subject, a dot's background then leaves out its closest quarter (otherwise the very saves that belong
     * together would set the bar they are measured against).
     */
    class Space(reference: List<Vec>?, own: List<Vec> = emptyList(), val sparse: Boolean = false) {
        private val mu: Vec?
        private val k: Double
        val ref: List<Vec>?

        init {
            if (!reference.isNullOrEmpty()) {
                mu = if (sparse) null else mean(reference.map(::unit)); k = 1.0
                ref = reference.map { of(it) }
            } else {
                mu = if (!sparse && own.size >= 3) mean(own.map(::unit)) else null; k = 0.5
                ref = null
            }
        }

        fun of(x: Vec): Vec { val u = unit(x); return if (mu == null) u else unit(minus(u, mu, k)) }
    }

    /** For each row (centred): the mean and spread of its closeness to everything else you saved (itself left out). */
    fun background(rows: List<Vec>, sp: Space): Pair<DoubleArray, DoubleArray> {
        val ref = sp.ref
        if (ref == null || ref.size < 20) return DoubleArray(rows.size) to DoubleArray(rows.size) { 0.12 }
        val mu = DoubleArray(rows.size); val sd = DoubleArray(rows.size)
        rows.forEachIndexed { i, r ->
            var sims = ref.map { dot(r, it) }.filter { it <= SELF }
            if (sp.sparse) sims = sims.sorted().let { it.take(it.size - minOf(it.size / 4, TRIM_MAX)) }
            if (sims.isEmpty()) { mu[i] = 0.0; sd[i] = 0.12; return@forEachIndexed }
            val m = sims.average()
            mu[i] = m; sd[i] = max(sqrt(max(sims.sumOf { (it - m) * (it - m) } / sims.size, 0.0)), if (sp.sparse) SPARSE_SD else 0.02)
        }
        return mu to sd
    }

    /** How unusually close each pair is, and both must find the other unusual. The diagonal is −∞. */
    fun z(x: List<Vec>, sp: Space): Array<DoubleArray> {
        val (mu, sd) = background(x, sp)
        val n = x.size
        val zz = Array(n) { i -> DoubleArray(n) { j -> (dot(x[i], x[j]) - mu[i]) / sd[i] } }
        return Array(n) { i -> DoubleArray(n) { j -> if (i == j) Double.NEGATIVE_INFINITY else min(zz[i][j], zz[j][i]) } }
    }

    /** Chains of unusually close dots; a long chain looked at again from its own centre and split where it parts cleanly. */
    fun byEvidence(x: List<Vec>, z: Array<DoubleArray>, inl: List<Int>, outZ: Double = OUT_Z): List<List<Int>> {
        val left = inl.toMutableSet()
        val out = ArrayList<List<Int>>()
        while (left.isNotEmpty()) {
            val first = left.first().also { left.remove(it) }
            val stack = ArrayDeque(listOf(first)); val comp = ArrayList<Int>()
            while (stack.isNotEmpty()) {
                val i = stack.removeLast(); comp += i
                left.filter { z[i][it] >= outZ }.forEach { left.remove(it); stack.addLast(it) }
            }
            out += comp.sorted()
        }
        return out.flatMap { if (it.size >= SPLIT_MIN) split(x, it) else listOf(it) }
    }

    /** Average-linkage clustering on cosine similarity: groups merge while their mean similarity is at least [tau]. */
    fun cluster(l: List<Vec>, tau: Double): List<List<Int>> {
        val s = Array(l.size) { i -> DoubleArray(l.size) { j -> dot(l[i], l[j]) } }
        val groups = l.indices.map { mutableListOf(it) }.toMutableList()
        while (groups.size > 1) {
            var best = -2.0; var bi = -1; var bj = -1
            for (a in groups.indices) for (b in a + 1 until groups.size) {
                var t = 0.0
                for (i in groups[a]) for (j in groups[b]) t += s[i][j]
                val avg = t / (groups[a].size * groups[b].size)
                if (avg > best) { best = avg; bi = a; bj = b }
            }
            if (best < tau) break
            groups[bi].addAll(groups[bj]); groups.removeAt(bj)
        }
        return groups.sortedByDescending { it.size }
    }

    fun silhouette(s: Array<DoubleArray>, gs: List<List<Int>>): Double {
        var total = 0.0; var n = 0
        gs.forEachIndexed { a, g ->
            for (i in g) {
                val own = g.filter { it != i }
                if (own.isEmpty()) { n++; continue }
                val ai = own.map { 1.0 - s[i][it] }.average()
                val bi = gs.indices.filter { it != a }.minOf { b -> gs[b].map { 1.0 - s[i][it] }.average() }
                total += (bi - ai) / max(max(ai, bi), 1e-9); n++
            }
        }
        return total / max(n, 1)
    }

    fun split(x: List<Vec>, g: List<Int>): List<List<Int>> {
        val xg = g.map { x[it] }
        val n = g.size
        val m = mean(xg)
        val shrink = n / (n + 4.0)
        val l = xg.map { r -> unit(minus(r, m, shrink)) }
        val s = Array(n) { i -> DoubleArray(n) { j -> dot(l[i], l[j]) } }
        var best: Pair<Double, List<List<Int>>>? = null
        for (tau in listOf(0.30, 0.24, 0.18, 0.12, 0.06, 0.0)) {
            val gs = cluster(l, tau)
            val big = gs.filter { it.size >= 2 }.map { it.toMutableList() }
            if (big.size < 2) continue
            for (single in gs.filter { it.size < 2 }) {
                val i = single[0]
                big.maxBy { h -> h.map { s[i][it] }.average() }.add(i)
            }
            if (big.maxOf { it.size } > 0.8 * n) continue
            val sil = silhouette(s, big)
            if (best == null || sil > best.first) best = sil to big
        }
        if (best == null || best.first < SPLIT_SIL) return listOf(g)
        return best.second.map { sub -> sub.map { g[it] } }
    }

    data class Join(val a: Int, val b: Int, val z: Double, val word: String, val bridge: Boolean, val strength: Double)

    /** The links, strongest first, between positions of [texts]; [of] gives each position's branch (0: joined to nothing). */
    fun join(z0: Array<DoubleArray>, of: IntArray, ts: LongArray, texts: List<String>, up: Double = 0.0): List<Join> {
        val n = of.size
        val z = Array(n) { i -> DoubleArray(n) { j -> z0[i][j] - up } }
        val keep = LinkedHashMap<Pair<Int, Int>, Pair<Double, Boolean>>()
        val cross = HashMap<Int, Pair<Double, Int>>()
        for (i in 0 until n) {
            if (of[i] == 0) continue
            (0 until n).filter { it != i && of[it] == of[i] && z[i][it] >= LINK_IN }.sortedByDescending { z[i][it] }.take(LINKS_PER_DOT)
                .forEach { j -> keep.putIfAbsent(min(i, j) to max(i, j), z[i][j] to false) }
            (0 until n).filter { of[it] != 0 && of[it] != of[i] }.maxByOrNull { z[i][it] }?.let { cross[i] = z[i][it] to it }
        }
        val found = cross.filter { (i, v) -> v.first >= BRIDGE_Z && cross[v.second]?.second == i && i < v.second }
            .map { (i, v) -> Triple(v.first, i, v.second) }.sortedByDescending { it.first }.take(BRIDGES_MAX)
        found.forEach { (zz, i, j) -> keep.putIfAbsent(i to j, zz to true) }
        return keep.map { (k, v) ->
            val (i, j) = k
            val (a, b) = if (ts[i] <= ts[j]) i to j else j to i
            Join(a, b, Math.round(v.first * 100) / 100.0, TreeText.sharedTopic(texts[i], texts[j]), v.second,
                (Math.round(min(1.0, max(0.08, (v.first - 1.0) / 5.0)) * 1000) / 1000.0))
        }.sortedByDescending { it.strength }
    }

    /** How a branch is moving, from when its dots are from: (pace, dots in the last two weeks). */
    fun pace(times: List<Long>, now: Long): Pair<String, Int> {
        val ts = times.filter { it > 0 }.sorted()
        val recent = ts.count { now - it <= RECENT_DAYS * DAY }
        if (ts.size <= 1) return "single" to recent
        if (now - ts.last() > QUIET_DAYS * DAY) return "quiet" to recent
        if (recent == ts.size) return "new" to recent
        val before = ts.size - recent
        val span = max(RECENT_DAYS * DAY, (now - RECENT_DAYS * DAY) - ts.first()).toDouble()
        if (recent >= 2 && recent.toDouble() / RECENT_DAYS > 1.5 * before / (span / DAY)) return "picking_up" to recent
        return "steady" to recent
    }
}
