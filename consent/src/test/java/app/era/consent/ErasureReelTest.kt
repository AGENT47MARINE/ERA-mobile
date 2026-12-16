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

    private fun db() = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:").also { c -> c.createStatement().use { s -> app.era.store.Schema.statements.forEach { s.execute(it) } } }
    private fun count(c: java.sql.Connection, q: String) = c.createStatement().use { s -> s.executeQuery(q).use { it.next(); it.getInt(1) } }

    // Final review #5: cards built with the transcript are rewritten when Scan sound is withdrawn
    @Test fun soundErasureRewritesCardsThatUsedSpeech() = db().use { c ->
        c.createStatement().use { s ->
            s.execute("INSERT INTO saves(id, item_id, status, kind) VALUES (1, 1, 'carded', 'scan')")
            s.execute("INSERT INTO cards(save_id, json) VALUES (1, '{\"summary\":\"from speech\"}')")
            s.execute("INSERT INTO jobs(kind, ref_id, state) VALUES ('card', 1, 'done')")
            s.execute("INSERT INTO reel_reads(save_id, transcript, said) VALUES (1, 'words', 'said')")
            Erasure.statements(Purpose.SCAN_SOUND).forEach { s.execute(it) }
        }
        assertTrue(count(c, "SELECT count(*) FROM cards") == 0)
        assertTrue(count(c, "SELECT count(*) FROM jobs WHERE state = 'pending'") == 1)
        assertTrue(count(c, "SELECT count(*) FROM reel_reads WHERE transcript IS NOT NULL OR said IS NOT NULL") == 0)
    }

    // Final review #2: reads left by a deleted save go with any scan or saves erasure
    @Test fun saveErasuresClearOrphanReads() {
        for (p in listOf(Purpose.SCAN, Purpose.SAVES)) db().use { c ->
            c.createStatement().use { s ->
                s.execute("INSERT INTO reel_reads(save_id, transcript) VALUES (99, 'x')")
                s.execute("INSERT INTO media_queue(save_id, kind, path, created) VALUES (99, 'sound', 'p', 0)")
                Erasure.statements(p).forEach { s.execute(it) }
            }
            assertTrue(p.name, count(c, "SELECT count(*) FROM reel_reads") == 0 && count(c, "SELECT count(*) FROM media_queue") == 0)
        }
    }

    // Final review #3: withdrawing a source forgets where it had read up to, so turning it on again starts from then
    @Test fun withdrawalForgetsCursors() {
        assertTrue(Erasure.statements(Purpose.APP_USAGE).any { "usage.cursor" in it })
        assertTrue(Erasure.statements(Purpose.SCREENSHOTS).any { "shots.%" in it })
    }
}
