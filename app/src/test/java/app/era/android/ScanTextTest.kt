package app.era.android

import app.era.android.ScanText.Node
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic screens only. */
class ScanTextTest {
    private val reel = Node(children = listOf(
        Node(text = "Reels"), Node(text = "goa.foodtrail"), Node(text = "Follow"),
        Node(text = "Three beach shacks in Palolem you must try this winter, with prawn thali under 300"),
        Node(text = "12.4K"), Node(text = "Like"), Node(desc = "Original audio"), Node(text = "0:14 / 0:32"),
        Node(text = "secret123", password = true), Node(text = "typed comment", editable = true)))

    @Test fun readsContentNotButtons() {
        val s = ScanText.read("com.instagram.android", reel)
        assertEquals("instagram", s.app)
        assertTrue(s.lines.any { it.startsWith("Three beach shacks") })
        assertTrue("goa.foodtrail" in s.lines)
        for (gone in listOf("Reels", "Follow", "Like", "12.4K", "0:14 / 0:32", "secret123", "typed comment", "Original audio"))
            assertFalse(gone, gone in s.lines)
        assertNull(s.url)
    }

    @Test fun chromeAddressBarGivesTheLink() {
        val s = ScanText.read("com.android.chrome", Node(children = listOf(
            Node(text = "example.org/goa-guide", viewId = "com.android.chrome:id/url_bar", editable = true),
            Node(text = "A slow guide to south Goa's quieter beaches"))))
        assertEquals("https://example.org/goa-guide", s.url)
        assertEquals("chrome", s.app)
    }

    @Test fun ocrKeepsNewLinesOnce() {
        val lines = ScanText.ocrLines(listOf("Palolem prawn thali\nRs 280\nLike", "Palolem prawn thali\nOpen till 11 pm"),
            onScreen = listOf("goa.foodtrail"))
        assertEquals(listOf("Palolem prawn thali", "Open till 11 pm"), lines)
    }

    @Test fun linksFromTheClipboard() {
        assertEquals("instagram.com", ScanText.linkIn("https://www.instagram.com/reel/abc123/?igsh=xyz", false)!!.substringAfter("://").substringBefore('/').removePrefix("www."))
        assertNull(ScanText.linkIn("https://example.org/page", false))          // only Instagram or YouTube outside Chrome
        assertTrue(ScanText.linkIn("https://example.org/page", true)!!.startsWith("https://example.org"))
        assertNull(ScanText.linkIn("call me at 9876543210", true))
    }

    @Test fun composeIsBoundedAndSaysWhereItCameFrom() {
        val s = ScanText.read("com.instagram.android", reel)
        val r = ScanText.compose(s, List(400) { "Line $it about beach shacks and thali prices" }, "https://www.instagram.com/reel/abc123/", 9)
        assertTrue(r.text.startsWith("Scanned in Instagram (9 frames)."))
        assertTrue(r.text.length <= ScanText.MAX_TEXT)
        assertTrue(r.title.startsWith("Three beach shacks"))
        assertTrue(r.title.length <= 80)
    }

    @Test fun pageReaderKeepsTextOnly() {
        val raw = "\"{\\\"title\\\":\\\"Goa guide\\\",\\\"ogTitle\\\":\\\"Goa guide\\\",\\\"ogDesc\\\":\\\"Quiet beaches in the south\\\"," +
            "\\\"desc\\\":\\\"\\\",\\\"text\\\":\\\"Agonda and Palolem are calm in November, with huts from 1500 a night.\\\"}\""
        val t = PageReader.parse(raw)!!
        assertEquals(1, Regex("Goa guide").findAll(t).count())
        assertTrue(t.contains("huts from 1500"))
        assertNull(PageReader.parse("\"{\\\"title\\\":\\\"Log in\\\",\\\"text\\\":\\\"\\\"}\""))
        assertNull(PageReader.parse("null"))
    }

    @Test fun mediaLineFramesAndSound() = org.junit.Assert.assertEquals("4 frames and 18 s of sound will be read tonight, then deleted", ScanText.mediaLine(4, 18))
    @Test fun mediaLineFramesOnly() = org.junit.Assert.assertEquals("3 frames will be read tonight, then deleted", ScanText.mediaLine(3, 0))
    @Test fun mediaLineNothing() = org.junit.Assert.assertNull(ScanText.mediaLine(0, 0))
    @Test fun reelLine() = org.junit.Assert.assertEquals("Reels read last night: 3 · read without pictures or sound: 1", ScanText.reelLine(3, 1))
}
