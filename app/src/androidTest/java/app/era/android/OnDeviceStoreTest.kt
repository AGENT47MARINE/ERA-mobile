package app.era.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.era.store.BackupCrypto
import app.era.store.BackupFile
import app.era.store.Schema
import app.era.wallet.CipherSql
import app.era.wallet.DbCopy
import app.era.wallet.EraSql
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * SQLCipher and the backup crypto on a real Android runtime (PLAN.md R7.4). Reads the app's database but changes
 * nothing in it; the copy tests use their own temporary databases.
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceStoreTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as EraApp

    /** Regression (11 Dec): an Array passed to SQLCipher's varargs rawQuery bound as one argument and crashed the Wallet. */
    @Test fun everyArgumentIsBound() {
        val r = EraSql(app.db).one("SELECT ? AS a, ? AS b, ? AS c", 7L, "x", true)!!
        assertEquals(7L, r["a"]); assertEquals("x", r["b"]); assertEquals(1L, r["c"])
    }

    /** Regression (11 Dec): the passphrase array was wiped while pooled WAL readers still needed it ("file is not a database"). */
    @Test fun pooledReadersOpenLongAfterStart() {
        val pool = Executors.newFixedThreadPool(6)
        val jobs = (1..6).map { pool.submit<Int> { (1..40).sumOf { app.db.db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { c -> c.moveToFirst(); c.getInt(0) } } } }
        jobs.forEach { assertTrue(it.get(60, TimeUnit.SECONDS) > 0) }
        pool.shutdown()
    }

    @Test fun schemaIsCurrentAndSearchWorks() {
        assertEquals(Schema.VERSION, app.db.db.version)
        assertTrue(app.db.fts5Works())
        val cols = EraSql(app.db).rows("PRAGMA table_info(vault_cards)").map { it["name"] }
        assertTrue("number_backup" in cols)
    }

    private fun tempDb(name: String): Pair<SQLiteDatabase, File> {
        val f = File(app.cacheDir, name).apply { delete() }
        return SQLiteDatabase.openOrCreateDatabase(f, BackupCrypto.randomBytes(32), null, null, null) to f
    }

    @Test fun tableCopyRoundTripOnSqlCipher() {
        val (a, fa) = tempDb("t-a.db"); val (b, fb) = tempDb("t-b.db"); val (c, fc) = tempDb("t-c.db")
        try {
            Schema.statements.forEach { a.execSQL(it); c.execSQL(it) }
            val sa = CipherSql({ a })
            sa.exec("INSERT INTO items(app, item_key, title, card_text) VALUES ('chrome', 'k1', 'Goa cafe guide', 'best cafes in Goa')")
            sa.exec("INSERT INTO vault_cards(key, type, title, number_sealed, number_backup, status) VALUES ('k', 'pan', 'PAN card', ?, ?, 'auto')",
                byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
            DbCopy.export(sa, CipherSql({ b }))
            val sb = CipherSql({ b })
            assertEquals(null, sb.one("SELECT number_sealed FROM vault_cards")!!["number_sealed"])
            assertArrayEquals(byteArrayOf(4, 5, 6), sb.one("SELECT number_backup FROM vault_cards")!!["number_backup"] as ByteArray)
            val sc = CipherSql({ c })
            sc.tx { c.rawExecSQL("PRAGMA defer_foreign_keys = ON"); DbCopy.import(sb, sc) }
            assertEquals(1, sc.rows("SELECT rowid FROM items_fts WHERE items_fts MATCH 'goa'").size)
        } finally { listOf(a, b, c).forEach { it.close() }; listOf(fa, fb, fc).forEach { it.delete() } }
    }

    /** Argon2id at the phone's settings (64 MiB, 3 passes) must fit in memory and take seconds, not minutes. */
    @Test fun backupFileWithPhoneSettings() {
        val kdf = BackupCrypto.Kdf()
        val t0 = System.nanoTime()
        val key = BackupCrypto.deriveKey("mango lassi at 7 sharp".toCharArray(), kdf)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("Argon2id took $ms ms", ms < 15_000)
        val w = BackupCrypto.newKeyPair(key, kdf)
        val priv = BackupCrypto.unwrapPrivate(w, key)
        val out = ByteArrayOutputStream()
        val header = BackupFile.Header("""{"magic":"ERAB","format":1,"kdf":"${kdf.encode()}"}""")
        BackupFile.Writer(out, header, key, priv.encoded).apply { entry("db", ByteArray(3 * BackupFile.CHUNK / 2) { 9 }); finish() }
        val input = ByteArrayInputStream(out.toByteArray())
        val h = BackupFile.readHeader(input)
        var size = 0L
        BackupFile.readBody(BackupFile.open(input, h, key)) { _, s, d -> size = s; d.readBytes() }
        assertEquals(3L * BackupFile.CHUNK / 2, size)
    }
}
