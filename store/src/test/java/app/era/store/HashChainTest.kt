package app.era.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HashChainTest {
    private fun chain(vararg rows: List<Any?>): List<HashChain.Entry> {
        var prev = HashChain.GENESIS
        return rows.map { f -> HashChain.hash(prev, *f.toTypedArray()).let { h -> HashChain.Entry(f, prev, h).also { prev = h } } }
    }

    @Test fun intactChainChecksOut() {
        assertEquals(-1, HashChain.firstBreak(chain(listOf("vault", "grant", 1, 10L), listOf("vault", "withdraw", 1, 20L))))
    }

    @Test fun editedEntryBreaksTheChain() {
        val c = chain(listOf("vault", "grant", 1, 10L), listOf("tasks", "grant", 1, 11L), listOf("payments", "grant", 1, 12L))
        val forged = c.toMutableList().apply { this[1] = HashChain.Entry(listOf("tasks", "withdraw", 1, 11L), c[1].prevHash, c[1].hash) }
        assertEquals(1, HashChain.firstBreak(forged))
    }

    @Test fun deletedEntryBreaksTheChain() {
        val c = chain(listOf("a"), listOf("b"), listOf("c"))
        assertEquals(1, HashChain.firstBreak(listOf(c[0], c[2])))
    }

    @Test fun fieldBoundariesMatter() {
        assertFalse(HashChain.hash(HashChain.GENESIS, "ab", "c").contentEquals(HashChain.hash(HashChain.GENESIS, "a", "bc")))
    }
}
