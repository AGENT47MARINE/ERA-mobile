package app.era.store

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The backup file `era-backup-YYYYMMDD-HHMM.erab` (SYSTEM-DESIGN.md §4.4.1):
 *
 *     "ERAB" | u32 headerLen | header (UTF-8 JSON: versions, time, KDF settings, key id; no personal data)
 *     u32 keysLen | keys     = AES-GCM(passphrase key, aad = sha256(header)) of: fileKey(32) | backup private key (PKCS#8)
 *     chunks: u32 len | AES-GCM(fileKey, nonce = prefix(8) | index(4), aad = sha256(header) | index(8) | last(1))
 *
 * The plain body is a stream of entries (u16 nameLen | name | u64 size | bytes), ended by nameLen = 0, with
 * "manifest" (each entry's name, size and SHA-256) as the last entry. Every chunk is checked before its bytes are
 * used, and a missing last chunk, a reordered chunk or a changed header all fail.
 */
object BackupFile {
    const val MAGIC = "ERAB"
    const val CHUNK = 1 shl 20
    private const val MAX_HEADER = 64 * 1024

    class WrongPassphrase : Exception("wrong passphrase")
    class Damaged(why: String) : Exception(why)

    data class Header(val json: String) { val bytes = json.toByteArray(Charsets.UTF_8); val hash = BackupCrypto.sha256(bytes) }

    /** Writes the body through [EntryWriter]; encrypts in chunks as it goes. */
    class Writer(private val out: OutputStream, header: Header, passKey: ByteArray, privatePkcs8: ByteArray) {
        private val fileKey = BackupCrypto.randomBytes(32)
        private val prefix = BackupCrypto.randomBytes(8)
        private val aadBase = header.hash
        private val buf = ByteArrayOutputStream(CHUNK)
        private var index = 0
        private val manifest = StringBuilder()

        init {
            val d = DataOutputStream(out)
            d.write(MAGIC.toByteArray(Charsets.US_ASCII)); d.writeInt(header.bytes.size); d.write(header.bytes)
            val keys = BackupCrypto.encrypt(passKey, fileKey + privatePkcs8, aadBase)
            d.writeInt(keys.size); d.write(keys); d.flush()
        }

        private fun emit(last: Boolean) {
            val plain = buf.toByteArray(); buf.reset()
            val ct = prefix + BackupCrypto.intBytes(index) + cipher(Cipher.ENCRYPT_MODE, fileKey, prefix, index, aadBase, last).doFinal(plain)
            DataOutputStream(out).apply { writeInt(ct.size); write(ct); flush() }   // each chunk carries its nonce
            index++
        }

        private fun put(b: ByteArray, off: Int = 0, len: Int = b.size) {
            var o = off; var n = len
            while (n > 0) {
                val take = minOf(n, CHUNK - buf.size()); buf.write(b, o, take); o += take; n -= take
                if (buf.size() == CHUNK) emit(false)
            }
        }

        fun entry(name: String, size: Long, data: InputStream) {
            require(name.isNotEmpty() && name != "manifest")
            val nb = name.toByteArray(Charsets.UTF_8)
            put(ByteBuffer.allocate(2).putShort(nb.size.toShort()).array()); put(nb); put(ByteBuffer.allocate(8).putLong(size).array())
            val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 16); var total = 0L
            while (true) { val r = data.read(b); if (r < 0) break; md.update(b, 0, r); put(b, 0, r); total += r }
            if (total != size) throw IllegalStateException("$name changed while it was being backed up")
            manifest.append(name).append('\t').append(size).append('\t').append(md.digest().joinToString("") { "%02x".format(it) }).append('\n')
        }

        fun entry(name: String, bytes: ByteArray) = entry(name, bytes.size.toLong(), bytes.inputStream())

        /** Writes the manifest and the end marker, then the last chunk. Wipes the file key. */
        fun finish() {
            val m = manifest.toString().toByteArray(Charsets.UTF_8)
            val nb = "manifest".toByteArray()
            put(ByteBuffer.allocate(2).putShort(nb.size.toShort()).array()); put(nb); put(ByteBuffer.allocate(8).putLong(m.size.toLong()).array()); put(m)
            put(byteArrayOf(0, 0))
            emit(true)
            fileKey.fill(0)
        }
    }

    private fun cipher(mode: Int, key: ByteArray, prefix: ByteArray, index: Int, aadBase: ByteArray, last: Boolean): Cipher {
        val nonce = prefix + BackupCrypto.intBytes(index)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aadBase + ByteBuffer.allocate(9).putLong(index.toLong()).put(if (last) 1 else 0).array())
        }
    }

    /** Reads only the plain header (to get the KDF settings and versions before asking for the passphrase). */
    fun readHeader(input: InputStream): Header {
        val d = DataInputStream(input)
        val magic = ByteArray(4).also { d.readFully(it) }
        if (String(magic, Charsets.US_ASCII) != MAGIC) throw Damaged("Not an ERA backup")
        val n = d.readInt(); if (n !in 2..MAX_HEADER) throw Damaged("Bad header")
        return Header(String(ByteArray(n).also { d.readFully(it) }, Charsets.UTF_8))
    }

    class Opened(val header: Header, val privatePkcs8: ByteArray, internal val fileKey: ByteArray, internal val input: DataInputStream)

    /** After [readHeader] on the same stream: opens the keys with the passphrase key, or throws [WrongPassphrase]. */
    fun open(input: InputStream, header: Header, passKey: ByteArray): Opened {
        val d = DataInputStream(input)
        val n = d.readInt(); if (n !in 28..65_536) throw Damaged("Bad key block")
        val keys = ByteArray(n).also { d.readFully(it) }
        val plain = try { BackupCrypto.decrypt(passKey, keys, header.hash) } catch (e: javax.crypto.AEADBadTagException) { throw WrongPassphrase() }
        return Opened(header, plain.copyOfRange(32, plain.size), plain.copyOfRange(0, 32).also { plain.fill(0) }, d)
    }

    /**
     * Streams the body to [sink] entry by entry. Every chunk is authenticated before any of its bytes reach [sink];
     * the manifest is checked at the end. Throws [Damaged] on any problem; the caller must then discard what [sink] got.
     */
    fun readBody(o: Opened, sink: (name: String, size: Long, data: InputStream) -> Unit) {
        val body = ChunkStream(o)
        val d = DataInputStream(body)
        val seen = LinkedHashMap<String, Pair<Long, String>>()
        while (true) {
            val nl = d.readUnsignedShort()
            if (nl == 0) break
            val name = String(ByteArray(nl).also { d.readFully(it) }, Charsets.UTF_8)
            val size = d.readLong(); if (size < 0) throw Damaged("Bad entry size")
            if (name == "manifest") {
                if (size > 4L shl 20) throw Damaged("Bad manifest")
                val m = String(ByteArray(size.toInt()).also { d.readFully(it) }, Charsets.UTF_8)
                val listed = m.lines().filter { it.isNotBlank() }.map { it.split('\t') }.associate { it[0] to (it[1].toLong() to it[2]) }
                if (listed != seen) throw Damaged("The manifest doesn't match the contents")
                continue
            }
            val md = MessageDigest.getInstance("SHA-256")
            val limited = object : InputStream() {
                var left = size
                override fun read(): Int { if (left == 0L) return -1; val c = d.read(); if (c < 0) throw EOFException(); md.update(c.toByte()); left--; return c }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left == 0L) return -1
                    val r = d.read(b, off, minOf(len.toLong(), left).toInt()); if (r < 0) throw EOFException()
                    md.update(b, off, r); left -= r; return r
                }
            }
            sink(name, size, limited)
            while (limited.read() >= 0) { /* drain what the sink didn't read */ }
            seen[name] = size to md.digest().joinToString("") { "%02x".format(it) }
        }
        if (!body.sawLast) throw Damaged("The file ends early")
        if (o.input.read() != -1) throw Damaged("Extra bytes after the end")
        o.fileKey.fill(0)
    }

    /** Decrypts chunks one at a time; the first chunk's nonce prefix is read from its GCM nonce. */
    private class ChunkStream(private val o: Opened) : InputStream() {
        private var cur = ByteArray(0); private var pos = 0; private var index = 0
        var sawLast = false; private set
        private var prefix: ByteArray? = null

        private fun next(): Boolean {
            if (sawLast) return false
            val len = try { o.input.readInt() } catch (e: EOFException) { throw Damaged("The file ends early") }
            if (len !in 28..(CHUNK + 64)) throw Damaged("Bad chunk")
            val raw = ByteArray(len).also { try { o.input.readFully(it) } catch (e: EOFException) { throw Damaged("The file ends early") } }
            val p = prefix ?: raw.copyOfRange(0, 8).also { prefix = it }
            if (!raw.copyOfRange(0, 8).contentEquals(p) || ByteBuffer.wrap(raw, 8, 4).int != index) throw Damaged("Chunks out of order")
            for (last in listOf(false, true)) {
                val plain = runCatching {
                    cipher(Cipher.DECRYPT_MODE, o.fileKey, p, index, o.header.hash, last).doFinal(raw, 12, raw.size - 12)
                }.getOrNull() ?: continue
                cur = plain; pos = 0; index++; sawLast = last; return true
            }
            throw Damaged("The file was changed or damaged")
        }

        override fun read(): Int { while (pos >= cur.size) if (!next()) return -1; return cur[pos++].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (pos >= cur.size) if (!next()) return -1
            val n = minOf(len, cur.size - pos); System.arraycopy(cur, pos, b, off, n); pos += n; return n
        }
    }
}
