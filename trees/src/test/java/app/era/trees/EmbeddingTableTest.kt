package app.era.trees

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EmbeddingTableTest {
    private val vocab = listOf("[PAD]", "[UNK]", "beach", "cheap", "stay", "##s", "hut", "palo", "##lem", ",", "!",
        "cafe", "बीच", "कम", "##र").withIndex().associate { (i, p) -> p to i }

    @Test fun wordPieceSplitsLikeBert() {
        val wp = WordPiece(vocab, 1)
        assertEquals(listOf("cheap", "beach", "stay", "##s"), wp.tokens("Cheap BEACH stays"))
        assertEquals(listOf("palo", "##lem", ",", "hut", "##s", "!"), wp.tokens("Palolem, huts!"))
        assertEquals(listOf("cafe"), wp.tokens("Café"))                          // accents stripped
        assertEquals(listOf("[UNK]", "beach"), wp.tokens("goa beach"))            // an unknown word is one [UNK]
        assertEquals(listOf("बीच", "कम", "##र"), wp.tokens("बीच कमरे"))              // the vowel sign े is a combining mark
        assertEquals(emptyList<String>(), wp.tokens("  \t\n "))
        assertEquals(listOf("[UNK]"), WordPiece(vocab, 1, maxChars = 5).tokens("beaches"))
    }

    @Test fun tableFileRoundTrips() {
        val f = File.createTempFile("tiny", ".emb").apply { deleteOnExit() }
        val dims = 4
        val rows = vocab.size
        DataOutputStream(f.outputStream()).use { o ->
            val head = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            head.put("ERAE".toByteArray()).putInt(1).putInt(rows).putInt(dims).putInt(1).putInt(100)
            o.write(head.array())
            var at = 24
            for (p in vocab.keys.sortedBy { vocab.getValue(it) }) {
                val b = p.toByteArray(Charsets.UTF_8)
                o.write(byteArrayOf((b.size and 0xFF).toByte(), (b.size shr 8).toByte())); o.write(b)
                at += 2 + b.size
            }
            repeat(-at and 3) { o.write(0) }
            val sc = ByteBuffer.allocate(rows * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(rows) { sc.putFloat(0.5f) }
            o.write(sc.array())
            for (r in 0 until rows) o.write(ByteArray(dims) { d -> if (d == r % dims) 100 else 0 })
        }
        val t = EmbeddingTable.open(f, "tiny")
        assertEquals(rows, t.size)
        assertEquals("tiny", t.id)
        val v = t.vector("cheap")             // id 3 -> slot 3
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0, 1.0), v.v, 1e-9)
        val two = t.vector("beach cheap")     // ids 2 and 3 -> slots 2 and 3, normalised
        assertEquals(1.0, two.v.sumOf { it * it }, 1e-9)
        assertEquals(two.v[2], two.v[3], 1e-9)
        assertArrayEquals(DoubleArray(4), t.vector("").v, 0.0)
    }

    /** The real table, when it is on this laptop: ids and vectors match the reference tokeniser's goldens. */
    @Test fun matchesTheReferenceTokeniser() {
        val file = listOfNotNull(System.getenv("ERA_EMBED_TABLE"), System.getenv("LOCALAPPDATA")?.let { "$it/ERA-models/${EmbeddingTable.FILE}" })
            .map(::File).firstOrNull { it.isFile }
        assumeTrue("embedding table not on this machine", file != null)
        val t = EmbeddingTable.open(file!!)
        val wp = t.javaClass.getDeclaredField("pieces").apply { isAccessible = true }.get(t) as WordPiece
        val gold = JSONObject(javaClass.getResource("/embed-goldens.json")!!.readText())
        val cases = gold.getJSONArray("cases")
        for (k in 0 until cases.length()) {
            val c = cases.getJSONObject(k)
            val text = c.getString("text")
            val ids = c.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getInt(it) } }
            assertEquals("ids for \"$text\"", ids, wp.ids(text))
            val want = c.getJSONArray("vec").let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
            assertArrayEquals("vector for \"$text\"", want, t.vector(text).v, 2e-5)
        }
        val a = t.vector("cheap beach stays")
        val b = t.vector("Palolem beach huts are cheap in March")
        val c = t.vector("Interest on a home loan gives a tax deduction")
        assertTrue(Evidence.dot(a, b) > Evidence.dot(a, c))
    }
}
