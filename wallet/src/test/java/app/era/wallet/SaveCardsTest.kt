package app.era.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SaveCardsTest {
    private val today = LocalDate.of(2026, 12, 13)
    private val caption = "Sunburn Arena Goa 🎶 28th Dec, gates open 6 pm at Vagator. Early bird ₹1,499. Tickets: insider.in/sunburn-2026"

    @Test fun keepsOnlyWhatTheSharedWordsSay() {
        val reply = """{"kind":"event","title":"Sunburn Arena at Vagator","summary":"A music festival night in Goa.",
            "place_name":{"value":"Vagator","quote":"at Vagator"},"city":{"value":"Goa","quote":"Sunburn Arena Goa"},
            "country":{"value":"India","quote":"India"},"event_date":{"value":"2026-12-28","quote":"28th Dec"},
            "event_time":{"value":"18:00","quote":"gates open 6 pm"},"price":{"value":"₹1,499","quote":"Early bird ₹1,499"},
            "link":{"value":"insider.in/sunburn-2026","quote":"insider.in/sunburn-2026"},"organiser":{"value":"Percept","quote":"by Percept"},
            "deadline":{"value":"","quote":""},"places":[{"name":"Anjuna","city":"Goa","quote":"Anjuna"}],
            "tags":["music","festival","vibe"],"why_guess":"event"}"""
        val m = SaveCards.fromModel(reply, mapOf("caption" to caption), "lfm")!!
        assertEquals(setOf("place_name", "city", "event_date", "event_time", "price", "link"), m.fields.keys)   // India, Percept: not said
        assertTrue(m.places.isEmpty())                                   // Anjuna isn't in the caption
        assertEquals(listOf("music", "festival"), m.tags)                // placeholder tag dropped
        assertEquals("2026-12-28", m.dated)
    }

    @Test fun wrongDatesAndTimesAreDropped() {
        val reply = """{"kind":"event","title":"x y","summary":"","event_date":{"value":"2026-12-29","quote":"28th Dec"},
            "event_time":{"value":"19:00","quote":"6 pm"},"places":[],"tags":[],"why_guess":"event"}"""
        val m = SaveCards.fromModel(reply, mapOf("caption" to caption), "lfm")!!
        assertTrue(m.fields.isEmpty())
        assertNull(SaveCards.fromModel("""{"error":"no_model"}""", mapOf("caption" to caption), "lfm"))
    }

    @Test fun rulesCardWithoutAModel() {
        val m = SaveCards.rules(caption, null, "https://insider.in/sunburn-2026", today)
        assertEquals("event", m.kind)
        assertEquals("₹1,499", m.fields["price"]?.value)
        assertFalse(m.title.contains("http"))
        val note = SaveCards.rules("try the dal tadka recipe", null, null, today)
        assertEquals("idea", note.kind); assertEquals("try the dal tadka recipe", note.title)
    }

    @Test fun schemaIsValidJsonAndPromptHasTheSources() {
        org.json.JSONObject(SaveCards.SCHEMA)
        val p = SaveCards.prompt(mapOf("caption" to caption), "Instagram", today)
        assertTrue("2026-12-13" in p && "Vagator" in p && "Shared from: Instagram" in p)
    }
}
