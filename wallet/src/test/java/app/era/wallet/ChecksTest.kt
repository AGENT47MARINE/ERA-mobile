package app.era.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The deterministic rules, with the desktop's own examples (every name and number is made up). */
class ChecksTest {
    @Test fun verhoeffCatchesAOneDigitSlip() {
        val body = "23456789012".dropLast(0).take(11)
        val good = body + Identifiers.verhoeffCheckDigit(body)
        assertTrue(Identifiers.verhoeffValid(good))
        val slipped = good.dropLast(1) + ((good.last() - '0' + 1) % 10)
        assertFalse(Identifiers.verhoeffValid(slipped))
        assertTrue(Identifiers.detect("Aadhaar ${good.chunked(4).joinToString(" ")}").any { it.type == "AADHAAR" })
        assertTrue(Identifiers.detect("Aadhaar ${slipped.chunked(4).joinToString(" ")}").none { it.type == "AADHAAR" })
    }

    @Test fun panNeedsAHolderTypeLetter() {
        assertEquals("PAN", Identifiers.detect("PAN ABCPK1234F").single().type)
        assertTrue(Identifiers.detect("ABCXK1234F").none { it.type == "PAN" })   // X is no holder type
    }

    @Test fun passportNeedsTheWordNearby() {
        assertTrue(Identifiers.detect("Passport No. T2909379").any { it.type == "PASSPORT" })
        assertTrue(Identifiers.detect("Order T2909379 shipped").none { it.type == "PASSPORT" })
    }

    @Test fun masking() {
        assertEquals("••••••234F", Verifier.mask("ABCPK1234F"))
        assertEquals("•••• •••• •••• 7788", Verifier.mask("2311 2034 5566 7788"))
        assertEquals("Policy number •••• •••• •••• 7788, ref ••••••89", Verifier.maskIn("Policy number 2311 2034 5566 7788, ref 12345689", "2311203455667788"))
    }

    @Test fun datesAsDocumentsWriteThem() {
        assertEquals("2026-12-13", Dates.iso("13 December 2026"))
        assertEquals("2026-12-13", Dates.iso("13/12/2026"))
        assertEquals("2026-12-13", Dates.iso("Dec 13th, 2026"))
        assertEquals("2026-10-26", Dates.iso("26-Oct-26"))
        assertEquals("2026-10-27", Dates.iso("२७ अक्टूबर २०२६"))
        assertNull(Dates.iso("31/02/2026"))
        assertTrue(Dates.grounded("2039-11-04", "valid till 04.11.39"))
        assertFalse(Dates.dateIs("2019-03-12", "12/03/1990"))
    }

    @Test fun labelledDatesFollowTheDesktopLayouts() {
        assertEquals(listOf("12-03-1990"), Dates.labelled("DOB: 12-03-1990  BG: O+", "birth").map { it.second })
        assertEquals(listOf("12/03/1990"), Dates.labelled("जन्म की तारीख / Date of Birth\n12/03/1990", "birth").map { it.second }.distinct())   // both labels point at it
        val row = "Date of Issue        Date of Expiry\n05/11/2019           04/11/2029"
        assertEquals(listOf("05/11/2019"), Dates.labelled(row, "issue_date").map { it.second })
        assertEquals(listOf("04/11/2029"), Dates.labelled(row, "expiry_date").map { it.second })
        assertTrue(Dates.labelled("Date of Birth: ______   Date: 12/03/2026", "birth").isEmpty())
    }

    @Test fun aDateOfBirthIsNeverTheIssueDate() {
        val text = "Name: Mira Kestrel\nDate of Birth: 12/03/1990\nDate of Issue: 05/11/2019\nDL No: MH20 20132319487"
        val reading = Reading(true, "driving_licence", mapOf(
            "holder" to FieldReading("Name: Mira Kestrel", "Mira Kestrel", 0.99),
            "issue_date" to FieldReading("12/03/1990", "1990-03-12", 0.99)), importantConf = 0.99, typeConf = 0.99, filler = "test")
        val card = Verifier.finalize(reading, text).card!!
        assertEquals("2019-11-05", card["issue_date"])
        assertEquals("review", card.status)
    }

    @Test fun aValueTheDocumentDoesNotStateIsDropped() {
        val text = "HDFC ERGO Private Car Policy. Policy number 2311 2034 5566 7788. Period of insurance: 14 December 2025 to 13 December 2026. Premium Rs. 9,000."
        val r = Reading(true, "insurance_policy", mapOf(
            "holder" to FieldReading("", "Rahul Mehta", 0.99),                                  // invented by the model
            "number" to FieldReading("Policy number 2311 2034 5566 7788", "2311 2034 5566 7788", 0.99),
            "expiry_date" to FieldReading("to 13 December 2026", "2026-12-13", 0.99),
            "amount" to FieldReading("Premium Rs. 9,000", "Rs. 9,000", 0.6)), importantConf = 0.99, typeConf = 0.99, filler = "test")
        val o = Verifier.finalize(r, text)
        assertNull(o.card!!["holder"])
        assertEquals(listOf("holder"), o.unsupported)
        assertEquals("review", o.card!!.status)                 // the amount was read with low confidence
        assertEquals(listOf("amount"), o.card!!.check)
    }

    @Test fun anAadhaarWithABadCheckDigitIsNoCard() {
        val text = "Government of India\nAnanya Iyer\nDOB: 14/07/1975\nAadhaar No: 8018 1590 8303"
        assertNull(Verifier.finalize(RuleReader.read(text), text).card)
    }

    /** Layouts the rules were not written against: different labels, order and spacing. */
    @Test fun otherLayouts() {
        val lic = """
            LIFE INSURANCE CORPORATION OF INDIA
            Policy Schedule
            Name of the Insured : SURESH KUMAR PATIL
            Policy No. 912345678     Plan: Jeevan Anand
            Date of Commencement 28/03/2019
            Date of Maturity 28/03/2040
            Premium Rs 12,450 yearly
        """.trimIndent()
        val c = Verifier.finalize(RuleReader.read(lic), lic).card!!
        assertEquals("insurance_policy", c.type)
        assertEquals("SURESH KUMAR PATIL", c["holder"])
        assertEquals("912345678", c["number"])
        assertEquals("12450", c["amount"]!!.filter(Char::isDigit))
        assertEquals("review", c.status)

        val bill = """
            airtel
            Bill Summary - Postpaid
            Customer Name   Neha Rao
            Account No: 1-98765432
            Bill Date 02 Nov 2026     Due Date 20 Nov 2026
            Amount Due ₹ 749.00
        """.trimIndent()
        val b = Verifier.finalize(RuleReader.read(bill), bill).card!!
        assertEquals("subscription", b.type)
        assertEquals("2026-11-20", b["due_date"])
        assertEquals("Phone bill", b.title)

        val note = "Grocery list: rice, dal, 2 kg onions. Call Ravi at 9876543210 about Sunday."
        assertNull(Verifier.finalize(RuleReader.read(note), note).card)
    }
}
