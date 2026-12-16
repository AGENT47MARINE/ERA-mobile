package app.era.android

import android.content.ContentValues
import android.net.Uri
import android.os.StatFs
import android.provider.MediaStore
import app.era.store.BackupCrypto
import app.era.store.BackupFile
import app.era.store.EraDb
import app.era.store.Schema
import app.era.store.Sealer
import app.era.wallet.CipherSql
import app.era.wallet.DbCopy
import app.era.wallet.EraSql
import kotlinx.coroutines.flow.MutableStateFlow
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Backup and restore over USB (PLAN.md R7.3, SYSTEM-DESIGN.md §4.4.1). A backup is one encrypted file in
 * Download/ERA that scripts/backup.ps1 copies to the laptop; nothing goes over a network. Models, screen frames,
 * caches, keys and settings are left out. Run off the main thread.
 */
object Backup {
    const val DIR = "Download/ERA"
    private const val FORMAT = 1

    /** What the screen shows while a backup or restore runs; null when idle. */
    val progress = MutableStateFlow<String?>(null)

    class Failed(message: String) : Exception(message)

    data class Made(val name: String, val bytes: Long, val rows: Int, val withoutNumbers: Int)

    private fun temp(app: EraApp, name: String) = File(app.noBackupFilesDir, "backup").apply { mkdirs() }.let { File(it, name) }
    private fun deleteDb(f: File) { for (s in listOf("", "-journal", "-wal", "-shm")) File(f.path + s).delete() }
    private fun log(app: EraApp, action: String, file: String?, bytes: Long, result: String) = runCatching {
        EraSql(app.db).exec("INSERT INTO backup_log(ts, action, file_name, bytes, result) VALUES (?, ?, ?, ?, ?)",
            System.currentTimeMillis(), action, file, bytes, result)
    }

    /** Recent backups and restores, newest first: "13 Dec 2026, 14:05 · backup · era-backup-…erab · ok". */
    fun history(app: EraApp, n: Int = 5): List<String> = EraSql(app.db).rows(
        "SELECT ts, action, file_name, bytes, result FROM backup_log ORDER BY id DESC LIMIT ?", n).map { r ->
        val at = java.time.Instant.ofEpochMilli((r["ts"] as Number).toLong()).atZone(java.time.ZoneId.systemDefault())
        listOfNotNull(at.format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")), r["action"] as String?, r["file_name"] as String?,
            (r["bytes"] as Number?)?.toLong()?.takeIf { it > 0 }?.let { "%.1f MB".format(it / 1_048_576.0) }, r["result"] as String?).joinToString(" · ")
    }

    /** Makes era-backup-YYYYMMDD-HHMM.erab in Download/ERA, then reads it back to check every chunk. */
    fun make(app: EraApp, passphrase: CharArray): Made {
        val keys = app.backupKeys
        val info = keys.current() ?: throw Failed("Set a backup passphrase first.")
        progress.value = "Checking your passphrase…"
        val passKey = try { keys.passKey(passphrase, info) } finally { passphrase.fill('\u0000') }
        val name = "era-backup-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))}.erab"
        val tmp = temp(app, "export.db"); deleteDb(tmp)
        var uri: Uri? = null
        try {
            val priv = keys.unwrap(passKey, info)
            val dbFile = app.getDatabasePath(EraDb.NAME)
            val dbBytes = dbFile.length() + File(dbFile.path + "-wal").length()
            if (StatFs(app.noBackupFilesDir.path).availableBytes < 2 * dbBytes + (16L shl 20))
                throw Failed("Not enough free space: a backup needs about ${2 * dbBytes / 1_048_576 + 16} MB free while it is made.")

            // 1. a consistent copy into a temporary encrypted database, without the Keystore-sealed columns
            progress.value = "Copying your data…"
            val dbKey = BackupCrypto.randomBytes(32)
            val counts: Map<String, Int>
            val tmpDb = SQLiteDatabase.openOrCreateDatabase(tmp, dbKey.copyOf(), null, null, null)
            try {
                var rows = 0
                counts = app.db.tx { DbCopy.export(EraSql(app.db), CipherSql({ tmpDb })) { n -> rows += n; progress.value = "Copying your data… $rows rows" } }
            } finally { tmpDb.close() }
            val withoutNumbers = keys.pending().size
            val reminders = JSONArray(app.vault.cards().filter { Reminders.isSet(app, it.id) }.map { it.id })
            val meta = JSONObject().put("schema", Schema.VERSION).put("app", BuildConfig.VERSION_NAME).put("created", System.currentTimeMillis())
                .put("counts", JSONObject(counts as Map<*, *>)).put("reminders", reminders).put("numbers_left_out", withoutNumbers)

            // 2. the file: plain header, then everything encrypted in 1 MiB chunks
            val header = BackupFile.Header(JSONObject().put("magic", BackupFile.MAGIC).put("format", FORMAT).put("schema", Schema.VERSION)
                .put("app", BuildConfig.VERSION_NAME).put("created", System.currentTimeMillis()).put("kdf", info.kdf.encode())
                .put("key_id", info.keyId).put("chunk", BackupFile.CHUNK).toString())
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, DIR); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw Failed("Couldn't create the file in $DIR.")
            progress.value = "Encrypting…"
            val pkcs8 = priv.encoded
            try {
                app.contentResolver.openOutputStream(uri, "w")!!.buffered(1 shl 16).use { out ->
                    BackupFile.Writer(out, header, passKey, pkcs8).apply {
                        entry("meta.json", meta.toString().toByteArray())
                        entry("db.key", dbKey)
                        tmp.inputStream().use { entry("db", tmp.length(), it) }
                        finish()
                    }
                }
            } finally { pkcs8.fill(0); dbKey.fill(0) }
            app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)

            // 3. read it back: every chunk must open and the manifest must match
            progress.value = "Checking the file…"
            app.contentResolver.openInputStream(uri)!!.buffered(1 shl 16).use { input ->
                val h = BackupFile.readHeader(input)
                BackupFile.readBody(BackupFile.open(input, h, passKey)) { _, _, _ -> }
            }
            val bytes = app.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize }
            log(app, "backup", name, bytes, if (withoutNumbers > 0) "ok, $withoutNumbers numbers left out" else "ok")
            return Made(name, bytes, counts.values.sum(), withoutNumbers)
        } catch (e: Exception) {
            uri?.let { runCatching { app.contentResolver.delete(it, null, null) } }
            log(app, "backup", name, 0, "failed: ${e.javaClass.simpleName}")
            throw when (e) {
                is BackupFile.WrongPassphrase -> Failed("That isn't your backup passphrase.")
                is Failed -> e
                else -> Failed("The backup didn't finish (${e.javaClass.simpleName}). Nothing was saved.")
            }
        } finally {
            passKey.fill(0); deleteDb(tmp); progress.value = null
        }
    }

    data class About(val created: Long, val app: String, val schema: Int)

    /** The file's plain header, to show before asking for the passphrase. */
    fun about(app: EraApp, uri: Uri): About = try {
        app.contentResolver.openInputStream(uri)!!.use { input ->
            val j = JSONObject(BackupFile.readHeader(input).json)
            About(j.optLong("created"), j.optString("app"), j.optInt("schema"))
        }
    } catch (e: Exception) { throw Failed("This isn't an ERA backup file.") }

    data class Restored(val rows: Int, val numbers: Int, val numbersMissing: Int, val reminders: Int)

    /**
     * Replaces everything in ERA on this phone with the backup. The whole file is decrypted and checked into private
     * storage first; only then is the database touched, in one transaction.
     */
    fun restore(app: EraApp, uri: Uri, passphrase: CharArray): Restored {
        val stage = temp(app, "restore.db"); deleteDb(stage)
        var passKey: ByteArray? = null
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        try {
            progress.value = "Checking your passphrase…"
            var meta: JSONObject? = null; var dbKey: ByteArray? = null
            app.contentResolver.openInputStream(uri)!!.buffered(1 shl 16).use { input ->
                val h = BackupFile.readHeader(input)
                val j = JSONObject(h.json)
                if (j.optInt("format") > FORMAT || j.optInt("schema") > Schema.VERSION)
                    throw Failed("This backup was made by a newer ERA (${j.optString("app")}). Install that version first.")
                passKey = try { BackupCrypto.deriveKey(passphrase, BackupCrypto.Kdf.decode(j.getString("kdf"))) } finally { passphrase.fill('\u0000') }
                val opened = BackupFile.open(input, h, passKey!!)
                progress.value = "Decrypting and checking…"
                var got = 0L
                BackupFile.readBody(opened) { entry, size, data ->
                    when (entry) {
                        "meta.json" -> meta = JSONObject(String(data.readBytes()))
                        "db.key" -> dbKey = data.readBytes()
                        "db" -> stage.outputStream().use { out ->
                            val b = ByteArray(1 shl 16)
                            while (true) { val r = data.read(b); if (r < 0) break; out.write(b, 0, r); got += r
                                if (got % (4L shl 20) < r) progress.value = "Decrypting and checking… ${got * 100 / size.coerceAtLeast(1)}%" }
                        }
                    }
                }
                app.restorePrivateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(opened.privatePkcs8)).also { opened.privatePkcs8.fill(0) }
            }
            val m = meta ?: throw Failed("The backup is missing its contents list.")
            val key = dbKey ?: throw Failed("The backup is missing its database key.")

            // only now: replace the data, re-seal the vault to this phone's keys, rebuild what isn't in the file
            progress.value = "Restoring…"
            Reminders.cancelAll(app)
            val staged = SQLiteDatabase.openDatabase(stage.path, key, null, SQLiteDatabase.OPEN_READONLY, null, null)
            val rows: Int; val sealed: app.era.wallet.BackupKeys.Resealed
            try {
                val live = EraSql(app.db)
                var n = 0
                val result = app.db.tx { d ->
                    d.rawExecSQL("PRAGMA defer_foreign_keys = ON")
                    val counts = DbCopy.import(CipherSql({ staged }), live) { k -> n += k; progress.value = "Restoring… $n rows" }
                    val s = app.backupKeys.resealAfterRestore(app.restorePrivateKey!!, { b -> Sealer.seal(b, app.keys.vaultPublicKey()) }, app.vault::keyOf)
                    counts.values.sum() to s
                }
                rows = result.first; sealed = result.second
            } finally { staged.close(); key.fill(0) }
            var reminders = 0
            m.optJSONArray("reminders")?.let { a -> for (i in 0 until a.length()) app.vault.card(a.getLong(i))?.let { if (Reminders.set(app, it) != null) reminders++ } }
            app.setupDone = true
            ContextRefresh.schedule(app)
            log(app, "restore", name, 0, "ok")
            return Restored(rows, sealed.numbers, sealed.missing, reminders)
        } catch (e: Exception) {
            log(app, "restore", name, 0, "failed: ${e.javaClass.simpleName}")
            throw when (e) {
                is BackupFile.WrongPassphrase -> Failed("That isn't the passphrase for this backup.")
                is BackupFile.Damaged -> Failed("The file is damaged or was changed (${e.message}). Nothing on this phone was changed.")
                is Failed -> e
                else -> Failed("The restore didn't finish (${e.javaClass.simpleName}). Nothing on this phone was changed.")
            }
        } finally {
            passKey?.fill(0); app.restorePrivateKey = null; deleteDb(stage); progress.value = null
        }
    }
}
