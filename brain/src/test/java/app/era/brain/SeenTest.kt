package app.era.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class SeenTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = 1_765_000_000_000L
    private val day = 86_400_000L
    private fun count(sql: JdbcSql, t: String) = (sql.one("SELECT count(*) AS n FROM $t")!!["n"] as Number).toInt()
    private fun song(ts: Long = now) = Seen("media", "spotify", "listened", 0.4, ts, key = "media:spotify:Tum Hi Ho|Arijit", title = "Tum Hi Ho", text = "Arijit Singh", dwellMs = 240_000)

    @Test fun writesItemAndEvent() {
        val sql = JdbcSql.fresh()
        assertTrue(SeenWriter(sql, zone) { true }.write(song()))
        assertEquals(1, count(sql, "items")); assertEquals(1, count(sql, "events"))
        val e = sql.one("SELECT source, kind, weight, dwell_ms, app FROM events")!!
        assertEquals("media", e["source"]); assertEquals("listened", e["kind"]); assertEquals(240_000L, (e["dwell_ms"] as Number).toLong())
    }

    @Test fun repeatBumpsTimesSeen() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song()); w.write(song(now + 1000))
        assertEquals(2, (sql.one("SELECT times_seen FROM items")!!["times_seen"] as Number).toInt())
        assertEquals(2, count(sql, "events"))
    }

    @Test fun sameItemSameTimeWrittenOnce() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        assertEquals(1, w.writeAll(listOf(song(), song())))
        assertEquals(1, count(sql, "events"))
    }

    @Test fun notAllowedWritesNothing() {
        val sql = JdbcSql.fresh()
        assertFalse(SeenWriter(sql, zone) { it != "media" }.write(song()))
        assertEquals(0, count(sql, "events")); assertEquals(0, count(sql, "items"))
    }

    @Test fun topicOnlyEventHasNoItem() {
        val sql = JdbcSql.fresh()
        SeenWriter(sql, zone) { true }.write(Seen("notification", "com.instagram.android", "notified", 0.15, now, topics = listOf("goa"), handles = listOf("@cafe")))
        assertEquals(0, count(sql, "items"))
        assertEquals("goa", sql.one("SELECT topics FROM events")!!["topics"])
    }

    @Test fun pauseUntilExpires() {
        val sql = JdbcSql.fresh()
        Pauses.pause(sql, "media", now + 3_600_000)
        assertTrue(Pauses.paused(sql, "media", now)); assertFalse(Pauses.paused(sql, "media", now + 3_600_001))
        Pauses.pause(sql, "usage", null)
        assertTrue(Pauses.paused(sql, "usage", now + 100 * day))
        Pauses.resume(sql, "usage"); assertFalse(Pauses.paused(sql, "usage", now))
    }

    @Test fun pauseAllCoversEverySource() {
        val sql = JdbcSql.fresh()
        Pauses.pause(sql, Pauses.ALL, now + 1000)
        assertTrue(Pauses.paused(sql, "ocr", now)); assertTrue(Pauses.paused(sql, "notification", now))
    }

    @Test fun logSaysWhy() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song())
        w.write(Seen("usage", "com.instagram.android", "session", 0.0, now + 1, dwellMs = 12 * 60_000L))
        val rows = SeenLog.day(sql, now - day, now + day)
        assertEquals(listOf("used for 12 min", "played for 4 min"), rows.map { it.why })
        assertEquals("Tum Hi Ho", rows[1].title)
    }

    @Test fun forgetRemovesItemAndEvents() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song()); w.write(song(now + 5))
        val r = SeenLog.day(sql, now - day, now + day).first()
        SeenLog.forget(sql, r.itemId, r.eventId)
        assertEquals(0, count(sql, "events")); assertEquals(0, count(sql, "items"))
    }

    @Test fun forgetKeepsSavedItems() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song())
        val id = (sql.one("SELECT id FROM items")!!["id"] as Number).toLong()
        sql.exec("INSERT INTO saves(item_id, status, kind) VALUES (?, 'carded', 'share')", id)
        val r = SeenLog.day(sql, now - day, now + day).first()
        SeenLog.forget(sql, r.itemId, r.eventId)
        assertEquals(0, count(sql, "events")); assertEquals(1, count(sql, "items"))
    }

    @Test fun retainDrops90DayOld() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song(now - 91 * day)); w.write(song(now))
        SeenLog.retain(sql, now)
        assertEquals(1, count(sql, "events"))
    }

    // Final review #2: imported activity is kept 90 days from when it was imported, imported saves and likes until deleted
    @Test fun importsKeptFromImportDate() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        val old = now - 3 * 365 * day
        w.write(Seen("import", "com.android.chrome", "visited", 0.15, old, key = "import:https://e.com/a", imported = now))
        w.write(Seen("import", "com.instagram.android", "saved", 0.7, old, key = "import:https://instagram.com/p/x/", imported = now - 200 * day))
        w.write(Seen("import", "com.android.chrome", "visited", 0.15, old, key = "import:https://e.com/b", imported = now - 91 * day))
        SeenLog.retain(sql, now)
        assertEquals(listOf("import:https://e.com/a", "import:https://instagram.com/p/x/"),
            sql.rows("SELECT i.item_key FROM events e JOIN items i ON i.id = e.item_id ORDER BY e.id").map { it["item_key"] })
    }

    // Final review #8: app sessions don't crowd other signals out of the brain's window
    @Test fun usageSessionsStayOutOfSignals() {
        val sql = JdbcSql.fresh(); val w = SeenWriter(sql, zone) { true }
        w.write(song(now - 10 * day))
        w.writeAll((1..5100).map { Seen("usage", "app$it", "session", 0.0, now - it * 1000L, dwellMs = 60_000) })
        assertTrue(SignalReader(sql, zone).all(now, saves = false).any { it.app == "spotify" })
    }
}
