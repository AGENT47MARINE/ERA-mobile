package app.era.consent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentStateTest {
    private fun row(p: Purpose, a: String, ts: Long) = LogRow(p.key, a, Notice.VERSION, ts)

    @Test fun latestActionWins() {
        val rows = listOf(row(Purpose.VAULT, "grant", 1), row(Purpose.TREES, "grant", 2), row(Purpose.VAULT, "erase", 3))
        assertEquals(setOf(Purpose.TREES), ConsentState.granted(rows))
    }

    @Test fun vaultNeedsTheWallet() {
        assertEquals(listOf(Purpose.CONTEXT_WALLET), ConsentState.missing(Purpose.VAULT, emptySet()))
        assertTrue(ConsentState.missing(Purpose.VAULT, setOf(Purpose.CONTEXT_WALLET)).isEmpty())
    }

    @Test fun withdrawingTheWalletAlsoTakesVaultAndPayments() {
        assertEquals(setOf(Purpose.VAULT, Purpose.PAYMENTS), Purpose.dependents(Purpose.CONTEXT_WALLET))
        assertEquals(setOf(Purpose.SCAN, Purpose.READ_LINKS, Purpose.SCAN_SOUND), Purpose.dependents(Purpose.SAVES))
    }

    @Test fun everyPurposeHasNoticeTextInBothLanguagesAndAnErasure() {
        for (p in Purpose.entries) for (l in Notice.Lang.entries) {
            val i = Notice.item(p, l)
            assertTrue("$p $l", i.title.isNotBlank() && i.collects.isNotBlank() && i.why.isNotBlank() && i.kept.isNotBlank())
        }
        Purpose.entries.forEach { assertTrue(it.name, Erasure.statements(it).isNotEmpty()) }
    }
}
