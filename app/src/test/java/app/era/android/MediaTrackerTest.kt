package app.era.android

import app.era.brain.Seen
import app.era.brain.Weights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTrackerTest {
    private val out = mutableListOf<Seen>()
    private val t = MediaTracker { out += it }
    private val sp = "com.spotify.music"

    @Test fun shortPlayEmitsNothing() {
        t.meta(sp, "Kesariya", "Arijit Singh", 260_000, 0); t.playing(sp, 0); t.paused(sp, 20_000); t.stopped(sp, 21_000)
        assertTrue(out.isEmpty())
    }

    @Test fun longPlayEmitsStayedLong() {
        t.meta(sp, "Kesariya", "Arijit Singh", 260_000, 0); t.playing(sp, 0); t.stopped(sp, 200_000)
        assertEquals(1, out.size)
        val s = out[0]
        assertEquals("media", s.source); assertEquals("listened", s.kind); assertEquals(Weights.STAYED_LONG, s.weight, 0.0)
        assertEquals("Kesariya", s.title); assertEquals(200_000L, s.dwellMs); assertEquals("media:$sp:kesariya|arijit singh", s.key)
    }

    @Test fun pausesAreNotCounted() {
        t.meta(sp, "Long song", "X", 600_000, 0); t.playing(sp, 0); t.paused(sp, 40_000); t.playing(sp, 500_000); t.stopped(sp, 520_000)
        assertEquals(60_000L, out.single().dwellMs); assertEquals(Weights.STAYED_SHORT, out.single().weight, 0.0)
    }

    @Test fun trackChangeEmitsPrevious() {
        t.meta(sp, "One", "A", 180_000, 0); t.playing(sp, 0)
        t.meta(sp, "Two", "B", 180_000, 120_000)
        assertEquals("One", out.single().title)
        t.stopped(sp, 300_000)
        assertEquals(listOf("One", "Two"), out.map { it.title })
    }

    @Test fun sameMetaAgainIsNotAChange() {
        t.meta(sp, "One", "A", 180_000, 0); t.playing(sp, 0); t.meta(sp, "One", "A", 180_000, 60_000); t.stopped(sp, 100_000)
        assertEquals(1, out.size); assertEquals(100_000L, out[0].dwellMs)
    }
}
