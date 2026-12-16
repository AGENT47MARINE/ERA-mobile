package app.era.wallet

import app.era.store.MediaCrypto
import java.io.File
import java.util.UUID
import javax.crypto.SecretKey

/**
 * Frames and sound of tapped reels waiting for the night shift (reel pipeline design §5, §7). Each item is sealed with
 * its own key; the wrapped key lives in the row, so deleting the row destroys the item and the file is removed after.
 * Nothing here is ever logged.
 */
class MediaQueue(private val sql: Sql, private val dir: File, private val wrapKey: () -> SecretKey) {
    class Entry(val id: Long, val saveId: Long, val kind: String, val path: String, val wrapped: ByteArray, val seconds: Double,
                val created: Long, val attempts: Int)

    init { dir.mkdirs() }

    fun put(saveId: Long, kind: String, plain: ByteArray, seconds: Double = 0.0, now: Long = System.currentTimeMillis()): Long {
        require(kind == FRAME || kind == SOUND) { "kind" }
        val s = MediaCrypto.seal(plain, wrapKey())
        val f = File(dir, UUID.randomUUID().toString() + ".bin")
        f.writeBytes(s.cipherText)
        sql.exec("INSERT INTO media_queue (save_id, kind, path, wrapped_key, seconds, created) VALUES (?, ?, ?, ?, ?, ?)",
            saveId, kind, f.path, s.wrappedKey, seconds, now)
        return sql.lastId()
    }

    fun pending(kind: String, limit: Int): List<Entry> =
        sql.rows("SELECT * FROM media_queue WHERE kind = ? ORDER BY created, id LIMIT ?", kind, limit).map(::entry)

    fun forSave(saveId: Long, kind: String): List<Entry> =
        sql.rows("SELECT * FROM media_queue WHERE save_id = ? AND kind = ? ORDER BY id", saveId, kind).map(::entry)

    fun open(e: Entry): ByteArray = MediaCrypto.open(File(e.path).readBytes(), e.wrapped, wrapKey())

    /** Row first (it holds the key), then the file. */
    fun destroy(saveId: Long, kind: String? = null) {
        val rows = if (kind == null) sql.rows("SELECT path FROM media_queue WHERE save_id = ?", saveId)
            else sql.rows("SELECT path FROM media_queue WHERE save_id = ? AND kind = ?", saveId, kind)
        if (kind == null) sql.exec("DELETE FROM media_queue WHERE save_id = ?", saveId)
        else sql.exec("DELETE FROM media_queue WHERE save_id = ? AND kind = ?", saveId, kind)
        rows.forEach { File(it["path"] as String).delete() }
    }

    fun bump(e: Entry) = sql.exec("UPDATE media_queue SET attempts = attempts + 1 WHERE id = ?", e.id)

    /** Everything older than [MAX_AGE_MS] goes; returns how many reels lost media. */
    fun expire(now: Long): Int {
        val old = sql.rows("SELECT DISTINCT save_id FROM media_queue WHERE created < ?", now - MAX_AGE_MS).map { (it["save_id"] as Number).toLong() }
        val paths = sql.rows("SELECT path FROM media_queue WHERE created < ?", now - MAX_AGE_MS)
        sql.exec("DELETE FROM media_queue WHERE created < ?", now - MAX_AGE_MS)
        paths.forEach { File(it["path"] as String).delete() }
        return old.size
    }

    /**
     * Runs outside the night too (final review #1): expired media, media of saves that no longer exist, and stray files.
     * Returns how many rows went.
     */
    fun housekeep(now: Long): Int {
        val expired = expire(now)
        val orphans = sql.rows("SELECT DISTINCT save_id FROM media_queue WHERE save_id NOT IN (SELECT id FROM saves)").map { (it["save_id"] as Number).toLong() }
        orphans.forEach { destroy(it) }
        sweep()
        return expired + orphans.size
    }

    /** Files no row points to (left by an erase or a crash): useless without their key, deleted anyway. */
    fun sweep(): Int {
        val known = sql.rows("SELECT path FROM media_queue").map { File(it["path"] as String).canonicalPath }.toSet()
        return (dir.listFiles() ?: emptyArray()).count { it.isFile && it.canonicalPath !in known && it.delete() }
    }

    /** Frames kept and seconds of sound for one save. */
    fun summary(saveId: Long): Pair<Int, Double> {
        val r = sql.one("""SELECT SUM(CASE WHEN kind = 'frame' THEN 1 ELSE 0 END) AS f,
            SUM(CASE WHEN kind = 'sound' THEN seconds ELSE 0 END) AS s FROM media_queue WHERE save_id = ?""", saveId)
        return ((r?.get("f") as Number?)?.toInt() ?: 0) to ((r?.get("s") as Number?)?.toDouble() ?: 0.0)
    }

    private fun entry(r: Map<String, Any?>) = Entry((r["id"] as Number).toLong(), (r["save_id"] as Number).toLong(), r["kind"] as String,
        r["path"] as String, r["wrapped_key"] as ByteArray, (r["seconds"] as Number?)?.toDouble() ?: 0.0, (r["created"] as Number).toLong(),
        (r["attempts"] as Number?)?.toInt() ?: 0)

    companion object {
        const val FRAME = "frame"
        const val SOUND = "sound"
        const val MAX_AGE_MS = 259_200_000L
        const val MAX_ATTEMPTS = 3
    }
}
