package app.era.brain

import app.era.wallet.Sql
import org.json.JSONArray
import java.time.ZoneId

/**
 * One thing a watching source saw (PLAN.md §5.1, M4A). [key] names the thing when there is one (a song, a post, a
 * screenshot): it becomes an `items` row. Topic-only and timing-only records (notification topics, app sessions) have
 * no key and are only an event. [source] is the erasure name: media, notification, usage, ocr, import.
 */
data class Seen(val source: String, val app: String, val kind: String, val weight: Double, val ts: Long, val key: String? = null,
                val title: String? = null, val text: String? = null, val url: String? = null, val topics: List<String> = emptyList(),
                val handles: List<String> = emptyList(), val dwellMs: Long? = null, val imported: Long? = null)

/** Stores [Seen] records. [allowed] (source → consent granted and not paused) is checked on every write. */
class SeenWriter(private val sql: Sql, private val zone: ZoneId, private val allowed: (String) -> Boolean) {

    fun write(s: Seen): Boolean = sql.tx { put(s) }

    /** In one transaction; returns how many were stored. */
    fun writeAll(list: List<Seen>): Int = if (list.isEmpty()) 0 else sql.tx { list.count { put(it) } }

    private fun put(s: Seen): Boolean {
        if (!allowed(s.source)) return false
        val itemId = s.key?.let { key ->
            val found = (sql.one("SELECT id FROM items WHERE item_key = ?", key)?.get("id") as Number?)?.toLong()
            if (found != null && sql.one("SELECT 1 AS x FROM events WHERE item_id = ? AND ts = ? AND source = ?", found, s.ts, s.source) != null) return false
            if (found != null) {
                sql.exec("UPDATE items SET last_seen = max(coalesce(last_seen, 0), ?), times_seen = times_seen + 1 WHERE id = ?", s.ts, found); found
            } else {
                sql.exec("INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    s.app, key, s.url, s.title?.take(300), s.text?.take(4000), s.ts, s.ts)
                sql.lastId()
            }
        }
        if (itemId == null && sql.one("SELECT 1 AS x FROM events WHERE item_id IS NULL AND source = ? AND app = ? AND kind = ? AND ts = ?",
                s.source, s.app, s.kind, s.ts) != null) return false
        // an import's surface records when it was imported: its activity is kept 90 days from then (SeenLog.retain)
        sql.exec("""INSERT INTO events(ts, app, surface, kind, item_id, dwell_ms, weight, topics, handles, lang, source, slot)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)""", s.ts, s.app, s.imported?.let { "imported:$it" }, s.kind, itemId, s.dwellMs, s.weight,
            s.topics.takeIf { it.isNotEmpty() }?.joinToString(", "), s.handles.takeIf { it.isNotEmpty() }?.let { JSONArray(it).toString() },
            s.source, Slots.of(s.ts, zone))
        return true
    }
}

/** A pause per source (or [ALL]): new records stop, stored ones stay. `until = null` means until you resume. */
object Pauses {
    const val ALL = "all"
    val SOURCES = listOf("media", "notification", "usage", "ocr", "import")
    private fun name(source: String) = "watch.pause.$source"

    fun pause(sql: Sql, source: String, until: Long?) =
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", name(source), (until ?: Long.MAX_VALUE).toString())

    fun resume(sql: Sql, source: String) = sql.exec("DELETE FROM model_state WHERE name = ?", name(source))

    /** When [source]'s own pause ends (null when not paused); Long.MAX_VALUE = until resumed. */
    fun until(sql: Sql, source: String, now: Long): Long? =
        (sql.one("SELECT metrics FROM model_state WHERE name = ?", name(source))?.get("metrics") as String?)?.toLongOrNull()?.takeIf { it > now }

    fun paused(sql: Sql, source: String, now: Long): Boolean = until(sql, source, now) != null || until(sql, ALL, now) != null
}

/** "What ERA saw today" (PLAN §8F Seen log): every record, why it counted, and a delete. */
object SeenLog {
    data class Row(val eventId: Long, val itemId: Long?, val ts: Long, val source: String, val app: String, val kind: String, val title: String?, val why: String)

    const val KEEP_DAYS = 90
    private val SOURCES = Pauses.SOURCES.joinToString(",") { "'$it'" }

    fun day(sql: Sql, start: Long, end: Long, limit: Int = 500): List<Row> =
        sql.rows("""SELECT e.id, e.item_id, e.ts, e.source, e.app, e.kind, e.dwell_ms, e.topics, i.title FROM events e LEFT JOIN items i ON i.id = e.item_id
            WHERE e.ts >= ? AND e.ts < ? AND e.source IN ($SOURCES) ORDER BY e.ts DESC LIMIT ?""", start, end, limit).map { r ->
            val dwell = (r["dwell_ms"] as Number?)?.toLong()
            Row((r["id"] as Number).toLong(), (r["item_id"] as Number?)?.toLong(), (r["ts"] as Number).toLong(), r["source"] as String,
                (r["app"] as String?).orEmpty(), r["kind"] as String, (r["title"] as String?) ?: (r["topics"] as String?), why(r["source"] as String, r["kind"] as String, dwell))
        }

    fun why(source: String, kind: String, dwellMs: Long?): String {
        val min = dwellMs?.let { maxOf(1L, (it + 30_000) / 60_000) }
        return when (source) {
            "media" -> if (min != null) "played for $min min" else "played"
            "usage" -> if (min != null) "used for $min min" else "used"
            "notification" -> "notification topic"
            "ocr" -> "screenshot text"
            "import" -> when (kind) { "saved" -> "saved, from your data export"; "liked" -> "liked, from your data export"
                "visited" -> "visited, from your Chrome history"; else -> "seen, from your data export" }
            else -> kind
        }
    }

    /** Deletes what the watching sources recorded about this item (or this one event); a saved item itself stays. */
    fun forget(sql: Sql, itemId: Long?, eventId: Long) = sql.tx {
        if (itemId == null) { sql.exec("DELETE FROM events WHERE id = ?", eventId); return@tx }
        sql.exec("DELETE FROM events WHERE item_id = ? AND source IN ($SOURCES)", itemId)
        if (sql.one("SELECT 1 AS x FROM saves WHERE item_id = ?", itemId) == null && sql.one("SELECT 1 AS x FROM events WHERE item_id = ?", itemId) == null)
            sql.exec("DELETE FROM items WHERE id = ?", itemId)
    }

    /** Watching events are kept [KEEP_DAYS] days (PLAN §9); items left with nothing go too. */
    fun retain(sql: Sql, now: Long) = sql.tx {
        val cut = now - KEEP_DAYS * 86_400_000L
        // imported saves and likes stay until you delete them; imported activity 90 days from the import (Notice: Data imports)
        sql.exec("DELETE FROM events WHERE source IN ($SOURCES) AND source <> 'import' AND ts < ?", cut)
        sql.exec("""DELETE FROM events WHERE source = 'import' AND kind NOT IN ('saved', 'liked')
            AND CAST(substr(coalesce(surface, 'imported:0'), 10) AS INTEGER) < ?""", cut)
        sql.exec("""DELETE FROM items WHERE (item_key LIKE 'media:%' OR item_key LIKE 'shot:%' OR item_key LIKE 'import:%')
            AND id NOT IN (SELECT item_id FROM events WHERE item_id IS NOT NULL) AND id NOT IN (SELECT item_id FROM saves WHERE item_id IS NOT NULL)""")
    }
}
