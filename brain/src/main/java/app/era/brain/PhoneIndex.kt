package app.era.brain

import app.era.wallet.Identifiers
import app.era.wallet.Sql

/**
 * Files and photos on the phone (PLAN R10.5, SYSTEM-DESIGN §3.8): which files exist (`phone_files`), and the text
 * read from them as `items` (app `files` or `photos`) so full-text search and Ask find them. The Android side lists
 * the files and reads them; this decides what is new, what is gone, and what may be kept. A file whose text holds an
 * ID or bank number keeps no text at all and is marked `sensitive`, to be offered to the Wallet instead.
 */
class PhoneIndex(private val sql: Sql, private val clock: () -> Long = System::currentTimeMillis) {
    data class Found(val uri: String, val kind: String, val folder: String?, val name: String, val mime: String?, val size: Long, val modified: Long)
    data class Todo(val uri: String, val kind: String, val name: String, val mime: String?, val modified: Long)
    data class Synced(val added: Int, val changed: Int, val gone: Int)

    /** Brings `phone_files` in line with what is on the phone now for [kind] (and [folder], when a folder was listed). */
    fun sync(kind: String, found: List<Found>, folder: String? = null): Synced {
        var added = 0; var changed = 0; var gone = 0
        sql.tx {
            val known = sql.rows("SELECT uri, size, modified, state FROM phone_files WHERE kind = ?" + (if (folder != null) " AND folder = ?" else ""),
                *listOfNotNull(kind, folder).toTypedArray()).associateBy { it["uri"] as String }
            val now = found.associateBy { it.uri }
            for (f in found) {
                val k = known[f.uri]
                when {
                    k == null -> { added++
                        sql.exec("INSERT INTO phone_files(uri, kind, folder, name, mime, size, modified, state) VALUES (?, ?, ?, ?, ?, ?, ?, 'new')",
                            f.uri, kind, f.folder, f.name, f.mime, f.size, f.modified) }
                    (k["size"] as Number?)?.toLong() != f.size || (k["modified"] as Number?)?.toLong() != f.modified || k["state"] == "gone" -> { changed++
                        sql.exec("UPDATE phone_files SET name = ?, mime = ?, size = ?, modified = ?, state = 'new', tries = 0 WHERE uri = ?",
                            f.name, f.mime, f.size, f.modified, f.uri) }
                }
            }
            for (uri in known.keys - now.keys) {
                if (known.getValue(uri)["state"] == "gone") continue
                gone++
                drop(uri)
                sql.exec("UPDATE phone_files SET state = 'gone', item_id = NULL WHERE uri = ?", uri)
            }
        }
        return Synced(added, changed, gone)
    }

    /** Files waiting to be read, newest first. */
    fun next(limit: Int, kinds: Set<String>): List<Todo> {
        if (kinds.isEmpty()) return emptyList()
        return sql.rows("SELECT uri, kind, name, mime, modified FROM phone_files WHERE state = 'new' AND kind IN (${kinds.joinToString { "?" }}) " +
            "ORDER BY modified DESC LIMIT $limit", *kinds.toTypedArray())
            .map { Todo(it["uri"] as String, it["kind"] as String, it["name"] as String? ?: "file", it["mime"] as String?, (it["modified"] as Number?)?.toLong() ?: 0) }
    }

    /** What reading a file gave. Returns its new state: `done`, `sensitive`, or `done` with nothing kept (a photo with no text). */
    fun read(t: Todo, text: String): String {
        val clean = text.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim().take(MAX_TEXT)
        if (sensitive(clean) != null) {
            sql.tx { drop(t.uri); sql.exec("UPDATE phone_files SET state = 'sensitive', item_id = NULL, indexed = ? WHERE uri = ?", clock(), t.uri) }
            return "sensitive"
        }
        val keep = t.kind == "file" || clean.count(Char::isLetter) >= MIN_LETTERS     // a photo is worth finding only by text in it
        sql.tx {
            if (!keep) { drop(t.uri); sql.exec("UPDATE phone_files SET state = 'done', item_id = NULL, indexed = ? WHERE uri = ?", clock(), t.uri); return@tx }
            val app = if (t.kind == "photo") "photos" else "files"
            sql.exec("""INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(item_key) DO UPDATE SET title = excluded.title, card_text = excluded.card_text, last_seen = excluded.last_seen""",
                app, KEY + t.uri, t.uri, t.name.take(200), clean, t.modified, t.modified)
            val id = (sql.one("SELECT id FROM items WHERE item_key = ?", KEY + t.uri)!!["id"] as Number).toLong()
            sql.exec("UPDATE phone_files SET state = 'done', item_id = ?, indexed = ? WHERE uri = ?", id, clock(), t.uri)
        }
        return "done"
    }

    /** A file that couldn't be read: tried again on the next run, given up after three tries. */
    fun failed(uri: String) = sql.exec("UPDATE phone_files SET tries = tries + 1, state = CASE WHEN tries + 1 >= 3 THEN 'failed' ELSE 'new' END WHERE uri = ?", uri)

    /** Counts by kind and state, for the settings screen. */
    fun counts(): Map<String, Map<String, Int>> = sql.rows("SELECT kind, state, count(*) AS n FROM phone_files GROUP BY kind, state")
        .groupBy { it["kind"] as String }.mapValues { (_, r) -> r.associate { it["state"] as String to (it["n"] as Number).toInt() } }

    /** Files kept out of the index because of what is in them, newest first (offered to the Wallet). */
    fun sensitiveFiles(limit: Int = 20): List<Pair<String, String>> =
        sql.rows("SELECT uri, name FROM phone_files WHERE state = 'sensitive' ORDER BY modified DESC LIMIT $limit").map { it["uri"] as String to (it["name"] as String? ?: "file") }

    private fun drop(uri: String) = sql.exec("DELETE FROM items WHERE item_key = ?", KEY + uri)

    companion object {
        const val KEY = "file:"
        const val MAX_TEXT = 4000
        const val MIN_LETTERS = 12
        private val ID_TYPES = setOf("AADHAAR", "PAN", "CARD", "PASSPORT", "BANK_ACCOUNT")

        /** The kind of identifier that keeps a file out of the index, or null. Checksums must pass (Aadhaar, cards). */
        fun sensitive(text: String): String? = Identifiers.detect(text, ID_TYPES)
            .firstOrNull { it.validated || it.type == "PAN" || it.type == "PASSPORT" || it.type == "BANK_ACCOUNT" }?.type
    }
}
