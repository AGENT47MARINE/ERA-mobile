package app.era.android

import app.era.android.UsageSessions.Ev
import app.era.android.UsageSessions.RESUMED
import app.era.android.UsageSessions.PAUSED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class UsageSessionsTest {
    private val z = ZoneOffset.UTC
    private val m = 60_000L
    private val ig = "com.instagram.android"; private val yt = "com.google.android.youtube"

    @Test fun pairsResumePause() {
        val r = UsageSessions.fold(listOf(Ev(ig, RESUMED, 10 * m), Ev(ig, PAUSED, 22 * m)), 30 * m, z)
        assertEquals(listOf(UsageSessions.Session(ig, 10 * m, 22 * m)), r.sessions); assertNull(r.openSince)
    }

    @Test fun unendedClosedByNextApp() {
        val r = UsageSessions.fold(listOf(Ev(ig, RESUMED, 0), Ev(yt, RESUMED, 5 * m), Ev(yt, PAUSED, 9 * m)), 10 * m, z)
        assertEquals(listOf(5 * m, 4 * m), r.sessions.map { it.end - it.start })
    }

    @Test fun capsRunaway() {
        val r = UsageSessions.fold(listOf(Ev(ig, RESUMED, 0), Ev(yt, RESUMED, 5 * 60 * m), Ev(yt, PAUSED, 5 * 60 * m + 2 * m)), 6 * 60 * m, z)
        assertEquals(UsageSessions.MAX_SESSION_MS, r.sessions[0].end - r.sessions[0].start)
    }

    @Test fun stillOpenIsLeftForNextTime() {
        val r = UsageSessions.fold(listOf(Ev(ig, RESUMED, 0)), 20 * m, z)
        assertEquals(0, r.sessions.size); assertEquals(0L, r.openSince)
    }

    @Test fun splitsAtMidnight() {
        val day = 24 * 60 * m
        val r = UsageSessions.fold(listOf(Ev(ig, RESUMED, day - 10 * m), Ev(ig, PAUSED, day + 5 * m)), day + 60 * m, z)
        assertEquals(listOf(10 * m, 5 * m), r.sessions.map { it.end - it.start })
    }

    @Test fun dropsBlips() =
        assertEquals(0, UsageSessions.fold(listOf(Ev(ig, RESUMED, 0), Ev(ig, PAUSED, 3_000)), m, z).sessions.size)
}
