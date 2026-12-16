package app.era.wallet

import app.era.store.BackupCrypto
import app.era.store.BackupFile
import app.era.store.Sealer
import java.security.PrivateKey
import java.security.PublicKey

/**
 * The backup key pair (PLAN.md R7.3, SYSTEM-DESIGN.md §4.4.1). Its public half seals every new vault value a second
 * time, so a backup can carry numbers without the phone's Keystore; its private half is stored only wrapped under
 * your backup passphrase. Values from before the key existed get their second seal once, one fingerprint each.
 */
class BackupKeys(private val sql: Sql, private val clock: () -> Long = System::currentTimeMillis) {
    data class Info(val keyId: String, val publicKey: ByteArray, val privateWrapped: ByteArray, val kdf: BackupCrypto.Kdf, val created: Long)

    @Volatile private var cached: Pair<String, PublicKey>? = null

    fun current(): Info? = sql.one("SELECT key_id, public_key, private_wrapped, kdf, created FROM backup_key WHERE id = 1")?.let {
        Info(it["key_id"] as String, it["public_key"] as ByteArray, it["private_wrapped"] as ByteArray,
            BackupCrypto.Kdf.decode(it["kdf"] as String), (it["created"] as Number).toLong())
    }

    /** For [Vault]: the second seal, or null while there is no backup key. */
    fun seal(plain: ByteArray): ByteArray? {
        val info = current() ?: return null
        val pub = cached?.takeIf { it.first == info.keyId }?.second ?: BackupCrypto.publicKey(info.publicKey).also { cached = info.keyId to it }
        return Sealer.seal(plain, pub)
    }

    /** A new key pair under [passphrase]. Any earlier backup key and its second seals are dropped. */
    fun create(passphrase: CharArray): Info {
        val kdf = BackupCrypto.Kdf()
        val pk = BackupCrypto.deriveKey(passphrase, kdf)
        try {
            val w = BackupCrypto.newKeyPair(pk, kdf)
            sql.tx {
                dropSecondSeals()
                sql.exec("INSERT INTO backup_key(id, key_id, public_key, private_wrapped, kdf, created) VALUES (1, ?, ?, ?, ?, ?)",
                    w.keyId, w.publicKey, w.privateWrapped, kdf.encode(), clock())
            }
            cached = null
            return current()!!
        } finally { pk.fill(0) }
    }

    private fun dropSecondSeals() {
        sql.exec("DELETE FROM backup_key")
        sql.exec("UPDATE vault_cards SET number_backup = NULL")
        sql.exec("UPDATE vault_values SET value_backup = NULL")
    }

    /** "Start a new backup key" (a forgotten passphrase): old backup files stay readable only with the old passphrase. */
    fun startOver() { sql.tx { dropSecondSeals() }; cached = null }

    /** The key from your passphrase; check it with [unwrap]. The caller wipes it. */
    fun passKey(passphrase: CharArray, info: Info = current()!!): ByteArray = BackupCrypto.deriveKey(passphrase, info.kdf)

    /** The private key, or [BackupFile.WrongPassphrase]. */
    fun unwrap(passKey: ByteArray, info: Info = current()!!): PrivateKey =
        try { BackupCrypto.unwrapPrivate(info.keyId, info.privateWrapped, passKey) }
        catch (e: javax.crypto.AEADBadTagException) { throw BackupFile.WrongPassphrase() }

    fun changePassphrase(old: CharArray, new: CharArray) {
        val info = current() ?: error("No backup key")
        val oldKey = passKey(old, info)
        val kdf = BackupCrypto.Kdf()
        val newKey = BackupCrypto.deriveKey(new, kdf)
        try {
            val priv = unwrap(oldKey, info)
            sql.exec("UPDATE backup_key SET private_wrapped = ?, kdf = ? WHERE id = 1", BackupCrypto.rewrap(info.keyId, priv, newKey), kdf.encode())
        } finally { oldKey.fill(0); newKey.fill(0) }
    }

    /** Cards whose number has no second seal yet (from before the backup key). */
    fun pending(): List<Long> = sql.rows("SELECT id FROM vault_cards WHERE number_sealed IS NOT NULL AND number_backup IS NULL ORDER BY id")
        .map { (it["id"] as Number).toLong() }

    /** Adds the second seal for one card, with the number a fingerprint has just opened. */
    fun reseal(cardId: Long, number: String) {
        val b = number.toByteArray()
        sql.exec("UPDATE vault_cards SET number_backup = ? WHERE id = ?", seal(b), cardId)
        sql.exec("UPDATE vault_values SET value_backup = ? WHERE card_id = ?", seal(b), cardId)
    }

    data class Resealed(val numbers: Int, val missing: Int)

    /**
     * After a restore: every value with a second seal is opened with the backup private key (from the file and your
     * passphrase, so no fingerprint is needed) and sealed again to this phone's vault key; card keys are recomputed
     * with this phone's index key. Values without a second seal stay masked only.
     */
    fun resealAfterRestore(privateKey: PrivateKey, sealToVault: (ByteArray) -> ByteArray,
                           keyOf: (type: String, number: String?, title: String?, holder: String?) -> String): Resealed {
        val opener = { b: ByteArray -> Sealer.open(b, BackupCrypto.opener(privateKey)) }
        var numbers = 0; var missing = 0
        sql.tx {
            for (r in sql.rows("SELECT id, type, title, holder, number_masked, number_backup FROM vault_cards ORDER BY id")) {
                val id = (r["id"] as Number).toLong()
                val backup = r["number_backup"] as ByteArray?
                val number = backup?.let { String(opener(it)) }
                if (number != null) numbers++ else if (r["number_masked"] != null) missing++
                sql.exec("UPDATE vault_cards SET number_sealed = ?, key = ? WHERE id = ?",
                    number?.let { sealToVault(it.toByteArray()) }, keyOf(r["type"] as String, number, r["title"] as String?, r["holder"] as String?), id)
            }
            for (r in sql.rows("SELECT placeholder, value_backup FROM vault_values")) {
                val sealed = (r["value_backup"] as ByteArray?)?.let { sealToVault(opener(it)) }
                sql.exec("UPDATE vault_values SET value_sealed = ? WHERE placeholder = ?", sealed, r["placeholder"])
            }
        }
        return Resealed(numbers, missing)
    }
}

/**
 * Copies the database table by table (SYSTEM-DESIGN.md §4.4.1): out to a backup's temporary encrypted copy without
 * the columns sealed by this phone's Keystore, and back in on restore. Search indexes are not copied; they rebuild
 * from their tables. Runs through [Sql], so the same code is tested on desktop SQLite.
 */
object DbCopy {
    /** Columns that only this phone's Keystore can open: worthless elsewhere, so never put in a backup. */
    val KEYSTORE_COLUMNS = mapOf("vault_cards" to setOf("number_sealed"), "vault_values" to setOf("value_sealed"))
    /** Not backed up at all: screen frames waiting to be read are short-lived and large. */
    val SKIP_TABLES = setOf("frame_queue", "media_queue")
    private const val PAGE = 400

    fun tables(db: Sql): List<Pair<String, String>> =
        db.rows("SELECT name, sql FROM sqlite_master WHERE type = 'table' AND sql IS NOT NULL ORDER BY rowid")
            .map { it["name"] as String to it["sql"] as String }
            .filter { (n, s) -> !n.startsWith("sqlite_") && n != "android_metadata" && "_fts" !in n && !s.contains("VIRTUAL TABLE", true) }

    private fun columns(db: Sql, table: String): List<String> = db.rows("PRAGMA table_info(\"$table\")").map { it["name"] as String }

    private fun copy(src: Sql, dst: Sql, table: String, cols: List<String>, nulls: Set<String>, onRows: (Int) -> Unit): Int {
        val list = cols.joinToString(", ") { "\"$it\"" }
        val marks = cols.joinToString(", ") { "?" }
        var last = Long.MIN_VALUE; var n = 0
        while (true) {
            val page = src.rows("SELECT rowid AS era_rowid, $list FROM \"$table\" WHERE rowid > ? ORDER BY rowid LIMIT $PAGE", last)
            if (page.isEmpty()) break
            for (r in page) {
                dst.exec("INSERT INTO \"$table\"($list) VALUES ($marks)", *cols.map { if (it in nulls) null else r[it] }.toTypedArray())
                last = (r["era_rowid"] as Number).toLong()
            }
            n += page.size; onRows(page.size)
        }
        return n
    }

    /** Fills an empty database [dst] with [src]'s tables, minus [KEYSTORE_COLUMNS] and [SKIP_TABLES]. Returns rows per table. */
    fun export(src: Sql, dst: Sql, onRows: (Int) -> Unit = {}): Map<String, Int> = dst.tx {
        tables(src).filter { it.first !in SKIP_TABLES }.associate { (name, create) ->
            dst.exec(create)
            name to copy(src, dst, name, columns(src, name), KEYSTORE_COLUMNS[name].orEmpty(), onRows)
        }
    }

    /**
     * Replaces [live]'s rows with [staged]'s, table by table, for tables both have (columns both have; new columns
     * keep their defaults). The caller runs this inside one transaction with foreign keys deferred.
     */
    fun import(staged: Sql, live: Sql, onRows: (Int) -> Unit = {}): Map<String, Int> {
        val liveTables = tables(live).map { it.first }.toSet()
        return tables(staged).map { it.first }.filter { it in liveTables && it !in SKIP_TABLES }.associateWith { name ->
            val cols = columns(staged, name).toSet().let { s -> columns(live, name).filter { it in s } }
            live.exec("DELETE FROM \"$name\"")
            copy(staged, live, name, cols, emptySet(), onRows)
        }
    }
}
