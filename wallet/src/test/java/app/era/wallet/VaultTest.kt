package app.era.wallet

import app.era.store.Schema
import app.era.store.Sealer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.sql.Connection
import java.sql.DriverManager
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The vault's storage on the real schema (SQLite here, SQLCipher on the phone), with software keys. */
class VaultTest {
    private val today = LocalDate.of(2026, 12, 11)
    private val sql = JdbcSql.fresh()
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32) { 7 }, "HmacSHA256")) }
    private val vault = Vault(sql, { b -> Sealer.seal(b, pair.public) }, Sealer::open, { b -> mac.doFinal(b) }, { 1_000L })
    private fun opener() = Cipher.getInstance(Sealer.RSA).apply { init(Cipher.DECRYPT_MODE, pair.private, Sealer.OAEP) }

    private val policy = """HDFC ERGO General Insurance Ltd.
Private Car Package Policy - Schedule
Policy number: 2311 2034 5566 7788
Insured: Rahul Mehta
Period of insurance: 14-Dec-2025 to 2026-12-13
Total premium paid: Rs. 9,000"""

    private fun read(text: String) = Verifier.finalize(RuleReader.read(text), text)

    @Test fun aScannedPolicyBecomesASealedCheckedCard() {
        val added = vault.add(read(policy), "policy.pdf", "h1", today) as Vault.Added.NewCard
        val c = vault.card(added.id)!!
        assertEquals("Car insurance", c.title)
        assertEquals("•••• •••• •••• 7788", c.numberMasked)
        assertEquals("2026-12-13", c.expiryDate)
        assertEquals("review", c.status)                        // the rules reader: you check it
        assertEquals("⟦INSURANCE_POLICY_1⟧", c.placeholder)
        // the number is nowhere in clear: not in the card, its key, its evidence, its placeholder row or the context lines
        val dump = sql.rows("SELECT * FROM vault_cards").toString() + sql.rows("SELECT * FROM vault_values").toString() +
            sql.rows("SELECT * FROM context_lines").toString() + sql.rows("SELECT * FROM card_checked").toString()
        assertFalse(dump.contains("2311 2034 5566 7788") || dump.contains("2311203455667788"))
        assertEquals("2311 2034 5566 7788", vault.openNumber(added.id, opener()))
        // the commitments line, without the number
        val line = sql.one("SELECT text FROM context_lines WHERE family = 'commitments'")!!["text"]
        assertEquals("Car insurance from HDFC ERGO General Insurance Ltd expires on 13 Dec 2026", line)
    }

    @Test fun theSameFileIsReadOnceAndACopyMergesIntoOneCard() {
        val id = (vault.add(read(policy), "policy.pdf", "h1", today) as Vault.Added.NewCard).id
        assertTrue(vault.add(read(policy), "policy.pdf", "h1", today) is Vault.Added.AlreadyRead)
        assertEquals(Vault.Added.Merged(id), vault.add(read(policy), "policy (1).pdf", "h2", today))
        assertEquals(listOf("policy.pdf", "policy (1).pdf"), vault.card(id)!!.sources)
        assertEquals(1, vault.cards().size)
    }

    @Test fun verdictsCanBeUndoneAndSurviveANewReading() {
        val id = (vault.add(read(policy), "policy.pdf", "h1", today) as Vault.Added.NewCard).id
        vault.label(id, "accepted")
        vault.add(read(policy), "copy.pdf", "h2", today)
        assertEquals("accepted", vault.card(id)!!.status)
        vault.label(id, "rejected")
        assertTrue(vault.cards().isEmpty())
        assertEquals(0, sql.rows("SELECT * FROM context_lines").size)
        assertTrue(vault.undo(id))
        assertEquals("accepted", vault.card(id)!!.status)
        assertTrue(vault.undo(id)); assertEquals("review", vault.card(id)!!.status)
        assertFalse(vault.undo(id))
    }

    @Test fun lookAlikesAreRecordedWithTheirReason() {
        val note = "Notes from Tuesday\n- renew gym membership maybe?"
        assertEquals(Vault.Added.NoCard("not important"), vault.add(read(note), "notes.txt", "h3", today))
        assertEquals("not important", vault.alreadyRead("h3"))
    }

    @Test fun comingUpAndWalletAnswers() {
        vault.add(read(policy), "policy.pdf", "h1", today)
        val bill = "Tata Power\nELECTRICITY BILL\nConsumer Name: Lakshmi Mehta\nConsumer No: 786666176031\nBill Date: 06/12/2026\nDue Date: 21/12/2026\nAmount payable: Rs. 2,601.53"
        vault.add(read(bill), "bill.pdf", "h4", today)
        assertEquals(listOf("Car insurance", "Electricity bill"), vault.comingUp(today).map { it.title })
        val a = WalletAnswer.answer("When does my car insurance expire?", vault.cards(), today)!!
        assertEquals("Your car insurance from HDFC ERGO General Insurance Ltd expires on 13 Dec 2026 (in 2 days). It isn't checked yet: open the card to confirm it.", a.text)
        val b = WalletAnswer.answer("electricity bill kab due hai", vault.cards(), today)!!
        assertTrue(b.text, b.text.contains("is due on 21 Dec 2026 (in 10 days)"))
        val n = WalletAnswer.answer("what is my policy number", vault.cards(), today)!!
        assertTrue(n.text, n.text.contains("•••• •••• •••• 7788") && !n.text.contains("2311"))
        assertNull(WalletAnswer.answer("when does my passport expire", vault.cards(), today))
    }

    @Test fun deletingACardRemovesItsSealedValuesAndLine() {
        val id = (vault.add(read(policy), "policy.pdf", "h1", today) as Vault.Added.NewCard).id
        vault.delete(id)
        assertEquals(0, sql.rows("SELECT * FROM vault_values").size + sql.rows("SELECT * FROM context_lines").size + vault.cards(true).size)
    }
}
