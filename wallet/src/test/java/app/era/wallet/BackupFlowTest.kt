package app.era.wallet

import app.era.store.BackupCrypto
import app.era.store.BackupFile
import app.era.store.Sealer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPairGenerator
import java.sql.DriverManager
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The whole backup path on desktop SQLite: second seals, export without Keystore columns, import, re-seal on a "new phone". */
class BackupFlowTest {
    private fun phone(sql: Sql, keys: BackupKeys?, macKey: String): Triple<Vault, java.security.KeyPair, Mac> {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(macKey.toByteArray(), "HmacSHA256")) }
        val v = Vault(sql, { b -> Sealer.seal(b, pair.public) }, Sealer::open, { b -> mac.doFinal(b) }, { 1_000L }, { b -> keys?.seal(b) })
        return Triple(v, pair, mac)
    }
    private fun opener(pair: java.security.KeyPair) = Cipher.getInstance(Sealer.RSA).apply { init(Cipher.DECRYPT_MODE, pair.private, Sealer.OAEP) }
    private fun outcome(type: String, title: String, number: String?) = Outcome(Card(type, title, "s",
        buildMap { put("holder", "Rahul Mehta"); number?.let { put("number", it) }; put("expiry_date", "2026-12-25") },
        "auto", emptyMap(), emptyMap(), "rules", emptyList()), "card")

    @Test fun backupAndRestoreToANewPhone() {
        val pass = "mango lassi at 7 sharp".toCharArray()
        val a = JdbcSql.fresh(); val keysA = BackupKeys(a)
        val (vaultA, pairA, _) = phone(a, keysA, "phone-A")
        // a card from before the backup key: needs its one-time re-seal
        val early = (vaultA.add(outcome("pan", "PAN card", "ABCDE1234F"), "pan.pdf", "h1") as Vault.Added.NewCard).id
        keysA.create(pass)
        assertEquals(listOf(early), keysA.pending())
        keysA.reseal(early, vaultA.openNumber(early, opener(pairA)))
        assertTrue(keysA.pending().isEmpty())
        // a card after: sealed twice on the way in
        val late = (vaultA.add(outcome("insurance_policy", "Car insurance", "1862 5276 0189 5559"), "car.pdf", "h2") as Vault.Added.NewCard).id
        a.exec("INSERT INTO items(app, item_key, title, card_text) VALUES ('chrome', 'k1', 'Goa cafe guide', 'best cafes in Goa')")

        // export to the backup's temporary copy: no Keystore-sealed columns
        val tmp = JdbcSql(DriverManager.getConnection("jdbc:sqlite::memory:"))
        val counts = DbCopy.export(a, tmp)
        assertEquals(2, counts["vault_cards"]); assertEquals(1, counts["items"])
        assertTrue(tmp.rows("SELECT number_sealed FROM vault_cards").all { it["number_sealed"] == null })
        assertTrue(tmp.rows("SELECT value_backup FROM vault_values").all { it["value_backup"] != null })
        assertTrue(DbCopy.tables(tmp).none { "_fts" in it.first })

        // restore on phone B: new vault key, new index key
        val b = JdbcSql.fresh()
        b.exec("INSERT INTO items(app, item_key, title) VALUES ('x', 'old', 'replaced by the restore')")
        DbCopy.import(tmp, b)
        val keysB = BackupKeys(b)
        val (vaultB, pairB, _) = phone(b, keysB, "phone-B")
        val priv = keysB.unwrap(keysB.passKey(pass))
        val r = keysB.resealAfterRestore(priv, { x -> Sealer.seal(x, pairB.public) }, vaultB::keyOf)
        assertEquals(BackupKeys.Resealed(2, 0), r)
        assertEquals("1862 5276 0189 5559", vaultB.openNumber(late, opener(pairB)))
        assertEquals("ABCDE1234F", vaultB.openNumber(early, opener(pairB)))
        // the search index rebuilt from the restored rows; the old row is gone
        assertEquals(1, b.rows("SELECT rowid FROM items_fts WHERE items_fts MATCH 'goa'").size)
        assertEquals(0, b.rows("SELECT id FROM items WHERE item_key = 'old'").size)
        // card keys now use phone B's index key, so reading the same document again merges instead of duplicating
        val keyB = b.one("SELECT key FROM vault_cards WHERE id = ?", late)!!["key"]
        assertNotEquals(a.one("SELECT key FROM vault_cards WHERE id = ?", late)!!["key"], keyB)
        assertTrue(vaultB.add(outcome("insurance_policy", "Car insurance", "1862 5276 0189 5559"), "car2.pdf", "h3") is Vault.Added.Merged)
        // the placeholder value opens with phone B's key too
        val v = b.one("SELECT value_sealed FROM vault_values WHERE card_id = ?", late)!!["value_sealed"] as ByteArray
        assertEquals("1862 5276 0189 5559", String(Sealer.open(v, opener(pairB))))
    }

    @Test fun passphraseChangesAndStartingOver() {
        val a = JdbcSql.fresh(); val keys = BackupKeys(a)
        val (vault, _, _) = phone(a, keys, "k")
        keys.create("first passphrase ok".toCharArray())
        vault.add(outcome("pan", "PAN card", "ABCDE1234F"), "pan.pdf", "h1")
        keys.changePassphrase("first passphrase ok".toCharArray(), "second one, also fine".toCharArray())
        try { keys.unwrap(keys.passKey("first passphrase ok".toCharArray())); fail() } catch (e: BackupFile.WrongPassphrase) {}
        keys.unwrap(keys.passKey("second one, also fine".toCharArray()))
        keys.startOver()
        assertNull(keys.current())
        assertTrue(a.rows("SELECT number_backup FROM vault_cards").all { it["number_backup"] == null })
        assertNull(keys.seal(byteArrayOf(1)))
    }

    @Test fun cardsWithoutASecondSealComeBackMaskedOnly() {
        val a = JdbcSql.fresh()
        val (vaultA, _, _) = phone(a, null, "A")
        vaultA.add(outcome("pan", "PAN card", "ABCDE1234F"), "pan.pdf", "h1")
        val keysA = BackupKeys(a); keysA.create("mango lassi at 7 sharp".toCharArray())      // never re-sealed
        val tmp = JdbcSql(DriverManager.getConnection("jdbc:sqlite::memory:")); DbCopy.export(a, tmp)
        val b = JdbcSql.fresh(); DbCopy.import(tmp, b)
        val keysB = BackupKeys(b); val (vaultB, pairB, _) = phone(b, keysB, "B")
        val r = keysB.resealAfterRestore(keysB.unwrap(keysB.passKey("mango lassi at 7 sharp".toCharArray())), { x -> Sealer.seal(x, pairB.public) }, vaultB::keyOf)
        assertEquals(BackupKeys.Resealed(0, 1), r)
        assertEquals("234F", vaultB.cards().single().numberMasked!!.takeLast(4))
        assertArrayEquals(null, b.one("SELECT number_sealed FROM vault_cards")!!["number_sealed"] as ByteArray?)
        assertTrue(BackupCrypto.weakness("short".toCharArray()) != null)
    }
}
