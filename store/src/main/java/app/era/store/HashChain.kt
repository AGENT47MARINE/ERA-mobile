package app.era.store

import java.security.MessageDigest

/**
 * Tamper-evident logs (consent_log, outside_log): each entry's hash covers the previous entry's hash and
 * this entry's fields, so editing or deleting a past entry breaks every hash after it.
 */
object HashChain {
    val GENESIS = ByteArray(32)

    fun hash(prev: ByteArray, vararg fields: Any?): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(prev)
        for (f in fields) {
            val b = (f?.toString() ?: "\u0000null").toByteArray(Charsets.UTF_8)
            md.update(intBytes(b.size))   // length-prefixed, so ("ab","c") and ("a","bc") differ
            md.update(b)
        }
        return md.digest()
    }

    /** Index of the first broken entry, or -1 when the whole chain checks out. */
    fun firstBreak(entries: List<Entry>): Int {
        var prev = GENESIS
        entries.forEachIndexed { i, e ->
            if (!e.prevHash.contentEquals(prev) || !e.hash.contentEquals(hash(prev, *e.fields.toTypedArray()))) return i
            prev = e.hash
        }
        return -1
    }

    class Entry(val fields: List<Any?>, val prevHash: ByteArray, val hash: ByteArray)

    private fun intBytes(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
}
