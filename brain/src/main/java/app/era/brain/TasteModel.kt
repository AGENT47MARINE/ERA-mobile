package app.era.brain

import app.era.trees.Evidence
import app.era.trees.VectorSource
import app.era.trees.WordVectors
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.tanh

/**
 * The taste model (PLAN.md §6.3, the laptop's `engine/taste.py`, after PAL): you are a signed weight per prototype
 * taste, learned in milliseconds from pairs "chose A over B". A single signal becomes pairs against a background of
 * ordinary items you didn't pick. An item's score is its taste profile (closeness to each prototype, centred per
 * item) weighted by you.
 *
 * Prototypes: the laptop's 16 general tastes plus the 35 interest categories (name and keywords), so that word
 * vectors, used until an embedding model is pinned, still give most items a profile.
 */
class TasteModel(val weights: DoubleArray, val signals: Int, val pairs: Int, val heldout: Double?, val src: String = Space.WORDS) {

    fun score(text: String, space: Space): Double = dot(weights, space.profile(text))

    fun json(): JSONObject = JSONObject().put("v", JSONArray(weights.toList())).put("kind", KIND).put("protos", PROTO_HASH)
        .put("signals", signals).put("pairs", pairs).put("heldout", heldout ?: JSONObject.NULL).put("src", src)

    /** The prototypes and the background, as vectors from one source. */
    class Space(extra: List<String> = emptyList(), embed: VectorSource? = null) {
        private val texts = PROTOTYPES.map { it.second }
        private val source: VectorSource = embed ?: WordVectors.fit(texts + BACKGROUND + extra)
        /** Which vectors the profiles come from: weights learned on one source mean nothing on another. */
        val src: String = embed?.id ?: WORDS
        private val q = texts.map { source.vector(it) }
        val k: Int get() = q.size
        val background: List<DoubleArray> = BACKGROUND.map { profile(it) }

        companion object { const val WORDS = "words" }

        fun profile(text: String): DoubleArray {
            val x = source.vector(text)
            val p = DoubleArray(q.size) { Evidence.dot(x, q[it]) }
            val m = p.average()
            return DoubleArray(p.size) { p[it] - m }
        }
    }

    companion object {
        const val KIND = "signed-1"
        const val BETA = 10.0
        const val L2 = 0.02
        const val STEPS = 300
        const val LR = 0.5
        const val MAX_SIGNALS = 400
        const val HELDOUT_MAX = 5

        /** (key, description). The description is what is embedded. */
        val PROTOTYPES: List<Pair<String, String>> = listOf(
            "hidden_food" to "Small family-run eateries, street food stalls and local favourites with no sign; authentic regional dishes, night markets",
            "fine_dining" to "Famous restaurants, fine dining, celebrated chefs, cocktail bars, elegant interiors and tasting menus",
            "quiet_slow" to "Quiet teahouses, cafés, bookshops, gardens, temples at dawn, slow mornings and peaceful corners away from crowds",
            "night_city" to "Rooftop bars, city lights at night, skyline views, live music, neon streets and lively crowds",
            "nature" to "Mountains, rivers, lakes, hiking trails, cycling routes, camping and sunrise viewpoints",
            "history" to "Old streets, ancient towns, temples, museums, heritage sites, local traditions and festivals",
            "design" to "Architecture, design studios, art galleries, craft workshops, makers, creative districts and exhibitions",
            "budget" to "Cheap eats, hostels, free things to do, budget tips, public transport hacks and backpacking routes",
            "luxury" to "Boutique hotels, luxury resorts, spas, premium experiences, business class and private tours",
            "events" to "Conferences, meetups, networking evenings, workshops, talks, hackathons and industry events",
            "career" to "Job openings, hiring posts, internships, interview tips, resumes, salaries and professional growth",
            "learning" to "Courses, tutorials, explainers, books, study tips and how-to guides",
            "fitness" to "Workouts, running, yoga, gym routines, healthy recipes, sleep and wellbeing",
            "shopping" to "Products to buy, gadgets, fashion, deals, unboxings and reviews",
            "cooking" to "Recipes, home cooking, kitchen tips, meal prep and baking",
            "tech" to "New AI tools, startups, product launches, programming and technology news",
            "family" to "Family-friendly places, activities for children, parenting tips and family trips",
            "adventure" to "Extreme sports, off-the-beaten-track journeys, road trips, diving, paragliding and unusual experiences",
        ) + Taxonomy.ALL.map { "i:" + it.id to it.name + ": " + it.keywords.joinToString(", ") }

        /** Ordinary things people come across and don't save (the laptop's background). */
        val BACKGROUND: List<String> = listOf(
            "A branch of a coffee chain inside a shopping mall", "A busy restaurant by the main square with an English picture menu",
            "The breakfast buffet of a large hotel", "A crowded landmark with long queues for photos", "A hop-on hop-off city sightseeing bus tour",
            "A big mall with international fashion brands", "A standard business hotel next to the railway station",
            "A burger and fries meal at a fast food chain", "A large theme park with rides and parades",
            "A street of souvenir shops selling magnets and keychains", "A big trade show in a convention centre",
            "A corporate job opening for an accounts assistant", "An online course on spreadsheet basics", "A discounted annual gym membership",
            "A smartphone offer at an electronics store", "A quick tomato pasta recipe", "A news article about an operating system update",
            "A playground and lawn in a city park", "A cocktail bar on top of a five-star hotel", "A quiet public library reading room",
            "A well-marked hiking trail near the city", "A national history museum with audio guides", "A contemporary art gallery opening",
            "A bed in a backpacker hostel dorm", "A day spa package with massage", "A networking breakfast for startup founders",
            "Tips for passing a job interview", "A free beginner programming tutorial", "A twenty-minute home workout video",
            "A discount on wireless headphones", "A video of baking a chocolate cake", "An announcement of a new AI writing tool",
            "A picnic spot by a lake for families", "A road trip route along the coast", "An evening street market with food stalls",
            "A famous temple on the tourist trail", "Stock market closes flat as investors wait for results",
            "Weather: light rain expected over the weekend", "Cricket: the second test ends in a draw", "Petrol prices unchanged today",
        )

        val PROTO_HASH: String = app.era.trees.TreeText.sha1(PROTOTYPES.joinToString("|") { it.first } + BACKGROUND.size).take(12)

        fun load(j: JSONObject?, k: Int, src: String = Space.WORDS): TasteModel? {
            if (j == null || j.optString("protos") != PROTO_HASH || j.optString("kind") != KIND) return null
            if (j.optString("src", Space.WORDS) != src) return null     // learned on other vectors: retrained tonight
            val a = j.optJSONArray("v") ?: return null
            if (a.length() != k) return null
            return TasteModel(DoubleArray(k) { a.getDouble(it) }, j.optInt("signals"), j.optInt("pairs"),
                if (j.isNull("heldout")) null else j.optDouble("heldout"))
        }

        /** Retrain from every signal (milliseconds). Feedback ("not for me", "more like this") counts most. */
        fun train(all: List<Signal>, space: Space): TasteModel {
            val signals = all.take(MAX_SIGNALS)
            val k = space.k
            val m = space.background.size
            val z = ArrayList<DoubleArray>(); val c = ArrayList<Double>()
            for (s in signals) {
                if (s.weight == 0.0) continue
                val pa = space.profile(s.text)
                for (pb in space.background) {
                    z += DoubleArray(k) { if (s.weight > 0) pa[it] - pb[it] else pb[it] - pa[it] }
                    c += kotlin.math.abs(s.weight) / m
                }
            }
            val v = fit(z, c, k)
            // held out: does a model trained without a signal still prefer it to the background? (strong signals only)
            val strong = signals.filter { kotlin.math.abs(it.weight) >= 0.6 && it.kind != "shared" }
            val heldout = if (strong.size < 10) null else strong.indices.filter { it % 5 == 0 }.take(HELDOUT_MAX).map { i ->
                val rest = signals.filter { it !== strong[i] }
                val zz = ArrayList<DoubleArray>(); val cc = ArrayList<Double>()
                rest.forEach { s -> val pa = space.profile(s.text); space.background.forEach { pb ->
                    zz += DoubleArray(k) { if (s.weight > 0) pa[it] - pb[it] else pb[it] - pa[it] }; cc += kotlin.math.abs(s.weight) / m } }
                val vv = fit(zz, cc, k)
                val pa = space.profile(strong[i].text)
                space.background.map { pb -> val d = dot(vv, pa) - dot(vv, pb); val good = if (strong[i].weight > 0) d > 1e-9 else d < -1e-9
                    if (kotlin.math.abs(d) <= 1e-9) 0.5 else if (good) 1.0 else 0.0 }.average()
            }.average()
            return TasteModel(v, signals.size, z.size, heldout, space.src)
        }

        fun fit(z: List<DoubleArray>, c: List<Double>, k: Int, steps: Int = STEPS): DoubleArray {
            val v = DoubleArray(k)
            if (z.isEmpty()) return v
            val csum = c.sum().coerceAtLeast(1e-9)
            repeat(steps) {
                val g = DoubleArray(k) { 2.0 * L2 * v[it] }
                for (r in z.indices) {
                    val d = dot(z[r], v)
                    val s = c[r] * BETA * sigmoid(-BETA * d) / csum
                    for (j in 0 until k) g[j] -= s * z[r][j]
                }
                for (j in 0 until k) v[j] -= LR * g[j]
            }
            return v
        }

        fun sigmoid(x: Double) = 0.5 * (1.0 + tanh(0.5 * x))
        fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }
    }
}
