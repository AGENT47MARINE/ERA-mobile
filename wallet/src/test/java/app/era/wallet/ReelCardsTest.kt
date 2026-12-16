package app.era.wallet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReelCardsTest {
    private fun reply(shown: String, said: String) = JSONObject(mapOf("kind" to "place", "title" to "Beach café in Anjuna", "summary" to "A café.",
        "places" to emptyList<Any>(), "tags" to listOf("cafe"), "why_guess" to "food", "shown" to shown, "said" to said) +
        SaveCards.FIELDS.associateWith { mapOf("value" to "", "quote" to "") }).toString()

    @Test fun schemaHasShownSaid() {
        val a = JSONObject(SaveCards.REEL_SCHEMA).getJSONArray("required"); val req = (0 until a.length()).map { a.getString(it) }
        assertTrue("shown" in req && "said" in req)
    }

    @Test fun promptMentionsFrameCount() =
        assertTrue(SaveCards.reelPrompt(mapOf("caption" to "Goa café"), 3, "instagram", LocalDate.of(2026, 12, 16)).contains("The 3 pictures above"))

    @Test fun promptCarriesTranscript() =
        assertTrue(SaveCards.reelPrompt(mapOf("caption" to "x", "said" to "best brunch in Goa"), 1, "instagram", LocalDate.of(2026, 12, 16)).contains("best brunch in Goa"))

    @Test fun fromReelParses() {
        val r = SaveCards.fromReel(reply("a beach café", ""), mapOf("caption" to "Beach café in Anjuna"), "text+vision")
        assertNotNull(r)
        assertEquals("a beach café", r!!.second)
        assertEquals("", r.third)
    }

    @Test fun fromReelTrims() =
        assertEquals(200, SaveCards.fromReel(reply("x".repeat(500), ""), mapOf("caption" to "Beach café in Anjuna"), "w")!!.second.length)
}
