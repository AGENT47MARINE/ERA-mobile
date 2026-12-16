package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class SaveIntakeTest {
    @Test fun trackingParametersAndFragmentsAreRemoved() {
        assertEquals("https://www.instagram.com/reel/ABC123",
            SaveIntake.canonicalUrl("look at this https://www.instagram.com/reel/ABC123/?igsh=xyz&utm_source=ig_web#top"))
        assertEquals("https://example.org/a?id=7", SaveIntake.canonicalUrl("https://example.org/a?utm_medium=x&id=7"))
        assertNull(SaveIntake.canonicalUrl("no link here"))
    }

    @Test fun sameLinkSameKeyTextGetsAHash() {
        assertEquals(SaveIntake.itemKey("https://x.org/p?utm_source=a"), SaveIntake.itemKey("see https://x.org/p"))
        assertTrue(SaveIntake.itemKey("just a note").startsWith("text:"))
    }

    @Test fun slotsSplitWeekdayWeekendAndFourPartsOfTheDay() {
        fun ts(y: Int, m: Int, d: Int, h: Int) = LocalDateTime.of(y, m, d, h, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(1, SaveIntake.slot(ts(2026, 12, 9, 8), ZoneOffset.UTC))    // Wednesday morning
        assertEquals(7, SaveIntake.slot(ts(2026, 12, 13, 22), ZoneOffset.UTC))  // Sunday night
        assertEquals(4, SaveIntake.slot(ts(2026, 12, 12, 2), ZoneOffset.UTC))   // Saturday early hours
    }
}
