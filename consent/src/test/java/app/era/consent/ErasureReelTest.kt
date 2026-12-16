package app.era.consent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reel pipeline design §7: Scan sound hangs off Scan; erasing scans clears their queued media first; sound erasure keeps frames. */
class ErasureReelTest {
    @Test fun scanSoundNeedsScan() = assertTrue(Purpose.SCAN_SOUND in Purpose.dependents(Purpose.SCAN))

    @Test fun scanErasesMediaBeforeSaves() {
        val s = Erasure.statements(Purpose.SCAN)
        val media = s.indexOfFirst { "media_queue" in it }
        val reads = s.indexOfFirst { "reel_reads" in it }
        val saves = s.indexOf("DELETE FROM saves WHERE kind = 'scan'")
        assertTrue(media in 0 until saves)
        assertTrue(reads in 0 until saves)
    }

    @Test fun soundErasureKeepsFrames() {
        val s = Erasure.statements(Purpose.SCAN_SOUND).joinToString("\n")
        assertTrue("kind = 'sound'" in s)
        assertFalse("'frame'" in s)
    }
}
