package app.era.trees

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShareTest {
    private fun tree(): Pair<Trees, String> {
        val sql = JdbcSql.fresh(); val ids = Library.all(sql)
        val trees = Trees(sql) { Library.NOW }
        val t = trees.create("Goa trip", "south Goa in March")
        Library.GOA.take(3).forEach { trees.addSave(t.id, ids.getValue(it.first)) }
        trees.addNote(t.id, "Leave on the 14th after the Diwali bonus")
        trees.addLine(t.id, 7, "about", "Works night shifts at a Pune hospital")
        TreeReader(trees, null).read(t.id)
        return trees to t.id
    }

    @Test fun privateDotsStayUnlessSwitchedOn() {
        val (trees, tid) = tree()
        val share = TreeShare(trees)
        val b = share.bundle(tid)
        assertEquals(4, b.getJSONArray("dots").length())                  // three public saves + the note
        assertEquals(1, b.getJSONObject("left_out").getInt("dots"))
        val text = share.asText(b, markdown = true)
        assertFalse("hospital" in text)
        assertTrue("Palolem" in text)
        val noNotes = share.bundle(tid, TreeShare.Include(notes = false))
        assertEquals(3, noNotes.getJSONArray("dots").length())
        assertEquals(5, share.bundle(tid, TreeShare.Include(private = true)).getJSONArray("dots").length())
    }

    @Test fun sealedFilesOpenOnlyWithTheirPassphrase() {
        val (trees, tid) = tree()
        val share = TreeShare(trees)
        val b = share.bundle(tid, by = "Asha")
        val file = share.seal(b, "correct horse battery".toCharArray())
        assertTrue(share.isSealed(file))
        assertEquals(b.getString("id"), share.unseal(file, "correct horse battery".toCharArray()).getString("id"))
        try { share.unseal(file, "wrong".toCharArray()); fail() } catch (e: IllegalArgumentException) { assertTrue("passphrase" in e.message!!) }
        try { share.unseal(file); fail() } catch (e: IllegalArgumentException) { assertTrue("sealed" in e.message!!) }
        try { share.unseal("{\"kind\":\"x\"}".toByteArray()); fail() } catch (e: IllegalArgumentException) { }
        assertEquals(b.getString("id"), share.unseal(share.seal(b)).getString("id"))       // unsealed file
    }

    @Test fun mergingBackDoesNotDouble() {
        val (trees, tid) = tree()
        val share = TreeShare(trees)
        val b = share.bundle(tid, by = "me")
        val again = share.merge(b)
        assertEquals(tid, again.getString("tree"))
        assertEquals(0, again.getInt("added"))
        // a friend's copy: a new tree on another phone, then one more dot comes back
        val other = Trees(JdbcSql.fresh()) { Library.NOW }
        val first = TreeShare(other).merge(b)
        assertTrue(first.getBoolean("new"))
        assertEquals(4, first.getInt("added"))
        assertEquals(4, other.dotCount(first.getString("tree")))
    }

    @Test fun secretboxRoundTripsAndRejectsTampering() {
        val key = ByteArray(32) { it.toByte() }; val nonce = ByteArray(24) { (it * 3).toByte() }
        val box = TreeShare.secretbox(key, nonce, "hello tree".toByteArray())
        assertEquals("hello tree", String(TreeShare.open(key, nonce, box)!!))
        box[20] = (box[20].toInt() xor 1).toByte()
        assertEquals(null, TreeShare.open(key, nonce, box))
    }
}
