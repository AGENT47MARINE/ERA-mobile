package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class PauseTextTest {
    private val z = ZoneOffset.UTC
    private val at1430 = 14 * 3_600_000L + 30 * 60_000L

    @Test fun off() = assertEquals("Off", SourceStatus.line(false, null, null, z))
    @Test fun needsAccess() = assertEquals("Needs notification access", SourceStatus.line(true, "notification access", null, z))
    @Test fun pausedUntil() = assertEquals("Paused until 14:30", SourceStatus.line(true, null, at1430, z))
    @Test fun pausedForGood() = assertEquals("Paused", SourceStatus.line(true, null, Long.MAX_VALUE, z))
    @Test fun on() = assertEquals("On", SourceStatus.line(true, null, null, z))
}
