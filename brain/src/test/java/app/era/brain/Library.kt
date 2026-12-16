package app.era.brain

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject

/** A made-up library of saves (synthetic, no real person's data) for the brain tests (copied from the trees tests). */
object Library {
    const val DAY = 86_400_000L
    val NOW = 1_797_000_000_000L      // mid-December 2026

    val GOA = listOf(
        "Goa in March: Palolem beach huts under 2000 a night" to "Palolem beach huts are cheap in March, quiet after the season, with kayaking at dawn.",
        "Best Goa beach shacks for seafood" to "Seafood shacks on Palolem and Agonda beach: kingfish thali, prawn curry, sunset tables.",
        "Agonda beach is the calm Goa beach" to "Agonda beach stays calm, turtles nest there, fewer shacks than Palolem, good for a slow Goa trip.",
        "Goa trains: Konkan railway to Canacona" to "The Konkan railway reaches Canacona station, a short ride to Palolem beach; book the Goa train early.",
        "Scooter rental in south Goa" to "Rent a scooter near Palolem for the Goa beaches; carry your licence, helmets are checked in Canacona.",
        "Cola beach lagoon, south Goa" to "Cola beach has a freshwater lagoon between Agonda and Palolem, best reached by scooter in south Goa.",
    )
    val GUITAR = listOf(
        "Learn guitar chords in 30 days" to "Practise open guitar chords daily: G, C, D and E minor, with a metronome at slow tempo.",
        "Guitar strumming patterns for beginners" to "Down-down-up strumming on the guitar, counted with a metronome, then add chords changes.",
        "Barre chords without pain" to "Barre chords on guitar: thumb behind the neck, practise the F chord slowly with a metronome.",
        "Fingerstyle guitar: Travis picking" to "Travis picking on the guitar alternates the thumb on bass strings while fingers pick chords.",
    )
    val LOAN = listOf(
        "Home loan EMI calculator" to "Compare home loan EMI at different interest rates and tenure before choosing a bank.",
        "Prepaying a home loan" to "Prepaying the home loan principal early cuts total interest; check the bank's prepayment rules.",
        "Home loan tax benefit" to "Interest on a home loan gives a tax deduction; keep the bank's interest certificate.",
        "Fixed or floating home loan interest" to "Floating home loan interest follows the repo rate; fixed interest costs more but stays the same.",
    )
    val OTHER = listOf(
        "Sourdough starter in a hot kitchen" to "Feed the sourdough starter twice a day when the kitchen is hot; use cooler water.",
        "Monstera care in winter" to "Water the monstera less in winter and keep it away from cold windows.",
        "Marathon training plan" to "A sixteen week marathon plan with one long run, tempo intervals and rest days.",
        "Python list comprehensions" to "List comprehensions in Python replace loops that build lists; keep them readable.",
        "Budget smartphone camera test" to "Night photos from budget smartphones compared: sensor size matters more than megapixels.",
        "Making cold brew coffee" to "Cold brew coffee steeps coarse grounds for sixteen hours in the fridge.",
        "Bird watching at Sultanpur" to "Winter migrants at Sultanpur bird sanctuary: bar-headed geese and pelicans.",
        "Writing better emails" to "Short emails with one ask get answers; put the ask in the first line.",
        // decoys: a beach elsewhere, a chord of another kind, a loan that isn't a home loan
        "Varkala cliff cafes in Kerala" to "Varkala beach cliff cafes in Kerala serve grilled fish; the cliff walk is best at sunset.",
        "Juhu street food guide" to "Juhu beach street food in Mumbai: pav bhaji, gola and corn stalls in the evening.",
        "Piano chords for songwriting" to "Piano chord progressions for songwriting: the four chord loop in C major.",
        "Education loan for a masters abroad" to "An education loan for a masters abroad needs a co-applicant and an admission letter.",
        "Kerala backwaters houseboat" to "A houseboat night on the Alleppey backwaters in Kerala with a cook on board.",
        "Car service checklist" to "Before a long drive check tyre pressure, coolant, brake pads and the spare wheel.",
        "Learning Spanish with podcasts" to "Spanish podcasts for beginners: slow news, short stories and daily vocabulary drills.",
        "Standing desk posture" to "Set the standing desk at elbow height and alternate sitting every half hour.",
        "Mutual fund SIP basics" to "A monthly SIP in an index fund averages the buying price over market cycles.",
        "Tomato pests on the balcony" to "Neem oil spray keeps aphids off balcony tomato plants; water at the roots.",
        "Photography: golden hour" to "Golden hour light is soft and warm; shoot portraits with the sun behind the subject.",
        "Board games for four players" to "Board games for four: Catan, Ticket to Ride and Codenames for a weekend night.",
        "Rajasthan forts road trip" to "A Rajasthan road trip through Jaipur, Jodhpur and Jaisalmer forts in winter.",
        "Keeping a reading journal" to "A reading journal with one page per book: quotes, questions and what changed your mind.",
        "Interview prep: system design" to "System design interviews: clarify requirements, estimate load, sketch components.",
        "Yoga for lower back pain" to "Cat-cow, child's pose and bridges ease lower back pain when done daily.",
        "Electric scooter range test" to "Electric scooter range in city traffic falls well below the claimed figure.",
        "Saving for an emergency fund" to "Keep six months of expenses in a liquid fund before investing elsewhere.",
    )

    /** Inserts the saves (with model cards); returns {title: save id}. [ago] gives each list's age in days. */
    fun fill(sql: Sql, vararg sets: Pair<List<Pair<String, String>>, Int>): Map<String, Long> {
        val ids = LinkedHashMap<String, Long>()
        var n = ids.size
        for ((set, ago) in sets) for ((k, pair) in set.withIndex()) {
            val (title, text) = pair
            n++
            val at = NOW - (ago + k) * DAY
            sql.exec("INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES ('share', ?, ?, ?, ?, ?, ?)",
                "k$n", "https://example.com/p/$n", title, text, at, at)
            val item = sql.lastId()
            sql.exec("INSERT INTO saves(item_id, shared_at, status, kind) VALUES (?, ?, 'carded', 'link')", item, at)
            val id = sql.lastId()
            sql.exec("INSERT INTO cards(save_id, schema_v, json, quotes, grounded) VALUES (?, 1, ?, '[]', 1)", id,
                JSONObject().put("kind", "idea").put("title", title).put("summary", text).put("fields", JSONObject())
                    .put("tags", JSONArray()).put("writer", "text").toString())
            ids[title] = id
        }
        return ids
    }

    fun all(sql: Sql): Map<String, Long> = fill(sql, GOA to 2, GUITAR to 20, LOAN to 60, OTHER to 30)
}
