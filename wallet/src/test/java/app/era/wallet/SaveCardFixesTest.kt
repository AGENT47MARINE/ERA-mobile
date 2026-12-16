package app.era.wallet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The three save-card faults found by the laptop bench (scripts/m0/RESULTS-laptop-text.md). */
class SaveCardFixesTest {
    private val today = LocalDate.of(2026, 12, 17)
    private fun raw(vararg f: Pair<String, Pair<String, String>>) =
        JSONObject().apply { f.forEach { (k, v) -> put(k, JSONObject().put("value", v.first).put("quote", v.second)) } }

    // 1: the bench needed 900 tokens for nine fields with quotes; reels add two lines
    @Test fun replyRoomMatchesTheBench() { assertTrue(SaveCards.TOKENS >= 900); assertTrue(SaveCards.REEL_TOKENS > SaveCards.TOKENS) }

    // 2: words from the caption must also fit the field
    @Test fun priceIsNotACity() {
        val src = mapOf("caption" to "Sunset cruise in Goa, ₹3,500 per person")
        val kept = SaveCards.ground(raw("city" to ("₹3,500" to "₹3,500 per person"), "price" to ("₹3,500" to "₹3,500 per person")), src, today)
        assertNull(kept["city"]); assertEquals("₹3,500", kept["price"]?.value)
    }

    @Test fun realCityStays() =
        assertEquals("Goa", SaveCards.ground(raw("city" to ("Goa" to "Sunset cruise in Goa")), mapOf("caption" to "Sunset cruise in Goa"), today)["city"]?.value)

    @Test fun numberIsNotAPlaceOrCountry() {
        val src = mapOf("caption" to "Table for 4 at 8 pm, Bandra")
        val kept = SaveCards.ground(raw("place_name" to ("4" to "Table for 4"), "country" to ("8 pm" to "at 8 pm")), src, today)
        assertNull(kept["place_name"]); assertNull(kept["country"])
    }

    // 3: a date written without its year gets the next such date on or after today, whatever year the model wrote
    @Test fun yearlessDateRollsForward() {
        val src = mapOf("caption" to "Flea market on 20 Dec, Anjuna")
        assertEquals("2026-12-20", SaveCards.ground(raw("event_date" to ("2023-12-20" to "20 Dec")), src, today)["event_date"]?.value)
    }

    @Test fun yearlessPastDateGoesToNextYear() {
        val src = mapOf("caption" to "Workshop on 5 March")
        assertEquals("2027-03-05", SaveCards.ground(raw("event_date" to ("2024-03-05" to "5 March")), src, today)["event_date"]?.value)
    }

    @Test fun writtenYearIsKept() {
        val src = mapOf("caption" to "Gig on 20 Dec 2025, recap")
        assertEquals("2025-12-20", SaveCards.ground(raw("event_date" to ("2025-12-20" to "20 Dec 2025")), src, today)["event_date"]?.value)
    }
}
