package app.era.android

import app.era.store.EraDb
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/**
 * Share sheet → save (PLAN.md §3 Saves). The card is written later by the text model, overnight or at
 * once while charging; until then the save shows "reading tonight". A save is the strongest signal (1.0).
 */
object SaveIntake {
    private val URL = Regex("""https?://[^\s<>"']+""")
    private val TRACKING = Regex("""^(utm_[a-z]+|igsh|igshid|fbclid|gclid|si|feature)$""")

    /** First link in the text with tracking parameters and the fragment removed, or null. */
    fun canonicalUrl(text: String): String? {
        val raw = URL.find(text)?.value?.trimEnd('.', ',', ')', ']') ?: return null
        val noFrag = raw.substringBefore('#')
        val base = noFrag.substringBefore('?')
        val query = noFrag.substringAfter('?', "").split('&').filter { it.isNotBlank() && !TRACKING.matches(it.substringBefore('=').lowercase()) }
        return (if (query.isEmpty()) base else base + "?" + query.joinToString("&")).trimEnd('/')
    }

    fun itemKey(text: String): String = canonicalUrl(text) ?: ("text:" + sha1(text.trim()))

    /** 0..7: weekday/weekend × four parts of the day (PLAN.md §6.3). */
    fun slot(ts: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
        val t = Instant.ofEpochMilli(ts).atZone(zone)
        val weekend = t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY
        return (if (weekend) 4 else 0) + t.hour / 6
    }

    /** Returns the save id. Saving the same link again counts again but keeps one item. */
    fun save(db: EraDb, text: String, subject: String?, now: Long = System.currentTimeMillis()): Long = db.tx { d ->
        val key = itemKey(text)
        val url = canonicalUrl(text)
        d.execSQL(
            """INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES ('share', ?, ?, ?, ?, ?, ?)
               ON CONFLICT(item_key) DO UPDATE SET last_seen = excluded.last_seen, times_seen = times_seen + 1""",
            arrayOf<Any?>(key, url, subject?.take(300), text.take(4000), now, now))
        val itemId = d.rawQuery("SELECT id FROM items WHERE item_key = ?", arrayOf(key)).use { it.moveToFirst(); it.getLong(0) }
        val saveId = d.insertOrThrow("saves", null, EraDb.values("item_id" to itemId, "shared_at" to now, "status" to "queued",
            "kind" to (if (url != null) "link" else "text")))
        d.insertOrThrow("events", null, EraDb.values("ts" to now, "app" to "share", "kind" to "shared", "item_id" to itemId,
            "weight" to 1.0, "source" to "share", "slot" to slot(now)))
        d.execSQL("INSERT OR IGNORE INTO jobs(kind, ref_id, priority, state, next_at) VALUES ('card', ?, 1, 'pending', ?)", arrayOf<Any>(saveId, now))
        saveId
    }

    /**
     * A scan you chose to keep (R10.1): a save of kind "scan" whose item is from the scanned app. Scanning a link
     * already saved keeps one item and keeps its longer text.
     */
    fun scan(db: EraDb, app: String, title: String, text: String, url: String?, now: Long = System.currentTimeMillis()): Long = db.tx { d ->
        val key = url ?: ("scan:" + sha1(text.trim()))
        d.execSQL(
            """INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(item_key) DO UPDATE SET last_seen = excluded.last_seen, times_seen = times_seen + 1,
                 card_text = CASE WHEN length(excluded.card_text) > length(coalesce(card_text, '')) THEN excluded.card_text ELSE card_text END,
                 title = coalesce(title, excluded.title)""",
            arrayOf<Any?>(app, key, url, title.take(300), text.take(4000), now, now))
        val itemId = d.rawQuery("SELECT id FROM items WHERE item_key = ?", arrayOf(key)).use { it.moveToFirst(); it.getLong(0) }
        val saveId = d.insertOrThrow("saves", null, EraDb.values("item_id" to itemId, "shared_at" to now, "status" to "queued", "kind" to "scan"))
        d.insertOrThrow("events", null, EraDb.values("ts" to now, "app" to app, "kind" to "shared", "item_id" to itemId,
            "weight" to 1.0, "source" to "scan", "slot" to slot(now)))
        d.execSQL("INSERT OR IGNORE INTO jobs(kind, ref_id, priority, state, next_at) VALUES ('card', ?, 1, 'pending', ?)", arrayOf<Any>(saveId, now))
        saveId
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
