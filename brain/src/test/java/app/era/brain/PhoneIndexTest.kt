package app.era.brain

import app.era.wallet.Identifiers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** Synthetic files only: made-up names, text and numbers. */
class PhoneIndexTest {
    private fun found(n: Int, kind: String = "file", size: Long = 100, modified: Long = 1_000L + n) =
        PhoneIndex.Found("content://test/doc/$n", kind, if (kind == "file") "tree:docs" else "Camera", "doc$n.pdf", "application/pdf", size, modified)

    @Test fun syncAddsChangesAndDropsGoneFiles() {
        val sql = JdbcSql.fresh(); val idx = PhoneIndex(sql) { 5_000L }
        assertEquals(PhoneIndex.Synced(3, 0, 0), idx.sync("file", listOf(found(1), found(2), found(3)), "tree:docs"))
        idx.next(10, setOf("file")).first { it.uri.endsWith("/1") }.let { idx.read(it, "Trip notes for the Hampi weekend and the bus times") }
        assertEquals(1, sql.rows("SELECT 1 FROM items WHERE app = 'files'").size)
        // 1 is deleted from the phone, 2 changed, 3 untouched
        assertEquals(PhoneIndex.Synced(0, 1, 1), idx.sync("file", listOf(found(2, size = 200), found(3)), "tree:docs"))
        assertEquals(0, sql.rows("SELECT 1 FROM items WHERE app = 'files'").size)
        assertEquals("gone", sql.one("SELECT state FROM phone_files WHERE uri = 'content://test/doc/1'")!!["state"])
        assertEquals(2, idx.next(10, setOf("file")).size)
        assertEquals(0, idx.next(10, emptySet()).size)
    }

    @Test fun idNumbersKeepNoText() {
        val body = "23456789012".dropLast(0).take(11)
        val aadhaar = body + Identifiers.verhoeffCheckDigit(body)
        assertEquals("AADHAAR", PhoneIndex.sensitive("Name: Test Person\nAadhaar ${aadhaar.chunked(4).joinToString(" ")}"))
        assertEquals("PAN", PhoneIndex.sensitive("Permanent Account Number ABCPE1234F"))
        assertEquals("CARD", PhoneIndex.sensitive("Card 4111 1111 1111 1111 valid thru 12/29"))
        assertEquals("BANK_ACCOUNT", PhoneIndex.sensitive("Savings account no 123456789012"))
        assertNull(PhoneIndex.sensitive("Order 123456789012 shipped"))       // a long number with no ID shape or context word
        assertNull(PhoneIndex.sensitive("Card 4111 1111 1111 1112"))         // fails Luhn

        val sql = JdbcSql.fresh(); val idx = PhoneIndex(sql)
        idx.sync("photo", listOf(found(7, "photo")))
        val t = idx.next(1, setOf("photo")).single()
        assertEquals("sensitive", idx.read(t, "INCOME TAX DEPARTMENT ABCPE1234F Test Person"))
        assertEquals(0, sql.rows("SELECT 1 FROM items").size)
        assertEquals(listOf(t.uri), idx.sensitiveFiles().map { it.first })
    }

    @Test fun photosWithoutTextAreNotKept() {
        val sql = JdbcSql.fresh(); val idx = PhoneIndex(sql)
        idx.sync("photo", listOf(found(1, "photo"), found(2, "photo")))
        val (a, b) = idx.next(2, setOf("photo")).sortedBy { it.uri }
        idx.read(a, "IMG_0001.jpg\n:)")
        idx.read(b, "IMG_0002.jpg\nMenu: masala dosa 80, filter coffee 30, idli vada 60")
        assertEquals(listOf("photos"), sql.rows("SELECT app FROM items").map { it["app"] })
        assertEquals(mapOf("photo" to mapOf("done" to 2)), idx.counts())
    }

    @Test fun failedFilesStopAfterThreeTries() {
        val sql = JdbcSql.fresh(); val idx = PhoneIndex(sql)
        idx.sync("file", listOf(found(1)), "tree:docs")
        repeat(3) { idx.failed("content://test/doc/1") }
        assertEquals("failed", sql.one("SELECT state FROM phone_files")!!["state"])
        assertTrue(idx.next(5, setOf("file")).isEmpty())
    }

    @Test fun askFindsDocumentsOnlyWhenAllowed() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.OTHER to 10)
        val idx = PhoneIndex(sql)
        idx.sync("file", listOf(found(1)), "tree:docs")
        idx.read(idx.next(1, setOf("file")).single(), "doc1.pdf\nRent agreement for the Indiranagar flat, monthly rent and deposit terms")
        fun ask(files: Boolean) = Ask(sql, ZoneId.of("Asia/Kolkata"), { Library.NOW }, { Ask.Gates(files = files) }, { emptyList() }, null)
            .ask("where is my rent agreement document")
        val on = ask(true)
        assertEquals("file", on.sources.first().kind)
        assertEquals("content://test/doc/1", on.sources.first().url)
        assertFalse(ask(false).sources.any { it.kind == "file" })
    }
}
