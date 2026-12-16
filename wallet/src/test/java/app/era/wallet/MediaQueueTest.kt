package app.era.wallet

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

class MediaQueueTest {
    private val sql = JdbcSql.fresh()
    private val dir: File = Files.createTempDirectory("mq").toFile()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val q = MediaQueue(sql, dir) { key }

    @Test fun putThenOpen() {
        val plain = "PLAIN-FRAME-BYTES-0123456789".toByteArray()
        q.put(7, "frame", plain)
        val e = q.pending("frame", 10).single()
        assertArrayEquals(plain, q.open(e))
        val onDisk = File(e.path).readBytes()
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("PLAIN-FRAME"))
    }

    @Test fun destroyRemovesRowAndFile() {
        q.put(7, "frame", byteArrayOf(1, 2, 3))
        val path = q.pending("frame", 10).single().path
        q.destroy(7)
        assertTrue(q.pending("frame", 10).isEmpty())
        assertFalse(File(path).exists())
    }

    @Test fun destroyKindOnlySound() {
        q.put(7, "frame", byteArrayOf(1)); q.put(7, "sound", byteArrayOf(2), 3.0)
        q.destroy(7, "sound")
        assertEquals(1, q.pending("frame", 10).size)
        assertTrue(q.pending("sound", 10).isEmpty())
    }

    @Test fun expireOlderThanThreeDays() {
        val now = 1_000_000_000_000L
        q.put(1, "frame", byteArrayOf(1), now = now - MediaQueue.MAX_AGE_MS - 1)
        q.put(2, "frame", byteArrayOf(2), now = now - MediaQueue.MAX_AGE_MS + 1000)
        assertEquals(1, q.expire(now))
        assertEquals(listOf(2L), q.pending("frame", 10).map { it.saveId })
    }

    @Test fun sweepRemovesOrphans() {
        File(dir, "stray.bin").writeBytes(byteArrayOf(9))
        q.put(3, "frame", byteArrayOf(1))
        assertEquals(1, q.sweep())
        assertEquals(1, q.pending("frame", 10).size)
        assertTrue(File(q.pending("frame", 10).single().path).exists())
    }

    @Test fun summaryCounts() {
        repeat(3) { q.put(5, "frame", byteArrayOf(it.toByte())) }
        q.put(5, "sound", byteArrayOf(1), 18.0)
        assertEquals(3 to 18.0, q.summary(5))
    }

    // Final review #1, #2: housekeeping outside the night drops expired media and media of saves that no longer exist
    @Test fun housekeepDropsExpiredAndOrphans() {
        val now = 1_000_000_000_000L
        sql.exec("INSERT INTO saves(id, item_id, status, kind) VALUES (6, 1, 'queued', 'scan')")
        q.put(5, "frame", byteArrayOf(1), now = now)                       // save 5 was deleted
        q.put(6, "frame", byteArrayOf(2), now = now - MediaQueue.MAX_AGE_MS - 1)   // too old
        q.put(6, "sound", byteArrayOf(3), 2.0, now = now)                  // keeps
        val orphanPath = q.forSave(5, "frame").single().path
        q.housekeep(now)
        assertEquals(listOf("sound"), sql.rows("SELECT kind FROM media_queue").map { it["kind"] })
        assertFalse(File(orphanPath).exists())
    }
}
