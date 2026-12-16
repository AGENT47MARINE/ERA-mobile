package app.era.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WalletListTest {
    private val today = LocalDate.of(2026, 12, 13)
    private var n = 0L
    private fun card(type: String, title: String, expiry: String? = null, due: String? = null, status: String = "accepted") =
        CardView(++n, type, title, "Rahul Mehta", "Issuer $n", "•••• ${1000 + n}", null, expiry, due, null, status)

    private val cards = listOf(
        card("insurance_policy", "Car insurance", expiry = "2026-12-25", status = "review"),
        card("passport", "Passport", expiry = "2031-04-02"),
        card("pan", "PAN card"),
        card("subscription", "Electricity bill", due = "2026-12-16"),
        card("subscription", "Phone bill", due = "2027-01-05"),
        card("health_insurance", "Health insurance", expiry = "2026-03-01"),
        card("driving_licence", "Driving licence", expiry = "2027-06-30"),
        card("ticket", "Train ticket", expiry = "2026-12-20", status = "rejected"),
    )

    @Test fun singleQuestionsStaySingle() {
        assertFalse(WalletList.isList("When does my car insurance expire?", today))
        assertFalse(WalletList.isList("What's my PAN number?", today))
        assertNull(WalletList.answer("When is the electricity bill due?", cards, today))
    }

    @Test fun whatExpiresThisYear() {
        val a = WalletList.answer("what expires this year?", cards, today)!!
        assertEquals(listOf("Electricity bill", "Car insurance"), a.lines.map { it.card.title })   // rejected ticket left out
        assertEquals(listOf("Health insurance"), a.expired.map { it.card.title })
        assertTrue(a.text, a.text.startsWith("2 of your documents are expiring or due this year:"))
        assertTrue(a.text, "Car insurance · Issuer 1 · expires 25 Dec 2026 (in 12 days) · •••• 1001 · Check" in a.text)
        assertTrue(a.text, "Already expired:" in a.text)
    }

    @Test fun allMyIds() {
        val a = WalletList.answer("show all my IDs", cards, today)!!
        assertEquals(listOf("Driving licence", "Passport", "PAN card"), a.lines.map { it.card.title })   // dated first, soonest first
        assertTrue(a.expired.isEmpty())
    }

    @Test fun billsDueThisWeekAndNextMonth() {
        assertEquals(listOf("Electricity bill"), WalletList.answer("bills due this week", cards, today)!!.lines.map { it.card.title })
        assertEquals(listOf("Phone bill"), WalletList.answer("which bills are due next month", cards, today)!!.lines.map { it.card.title })
    }

    @Test fun windowsAndHinglish() {
        assertEquals(LocalDate.of(2027, 2, 28), WalletList.window("what expires before March", today)!!.to)
        assertEquals(today.plusDays(30), WalletList.window("anything due in 30 days", today)!!.to)
        val h = WalletList.answer("is saal kya expire ho raha hai", cards, today)!!
        assertEquals(2, h.lines.size)
        val none = WalletList.answer("what expires next week", listOf(cards[1]), today)!!
        assertTrue(none.text, none.empty && none.text.startsWith("Nothing in your documents"))
    }

    @Test fun capsAtTenAndSaysHowManyMore() {
        val many = (1..14).map { card("subscription", "Bill $it", due = today.plusDays(it.toLong()).toString()) }
        val a = WalletList.answer("what's due in 30 days", many, today)!!
        assertEquals(10, a.lines.size); assertEquals(4, a.more)
        assertTrue(a.text.endsWith("…and 4 more in the Wallet."))
    }
}
