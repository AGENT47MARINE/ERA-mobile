package app.era.trees

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.text.Normalizer
import kotlin.math.sqrt

/**
 * Meaning vectors from a static embedding table (PLAN R9.4, SYSTEM-DESIGN §3.7): one vector per word piece,
 * averaged over a text's pieces and normalised. A lookup in plain Kotlin, with no model runtime. The file is
 * written by scripts/m6c/export.py (its header says the layout), pinned in models.lock.json and pushed over USB.
 *
 * The pieces come from [WordPiece], which matches the table's own tokeniser (BERT multilingual, uncased) so that
 * the vectors are the ones the table was measured with (scripts/m6c/RESULTS.md); EmbeddingTableTest checks this
 * against goldens made by the reference tokeniser.
 */
class EmbeddingTable private constructor(
    override val id: String,
    private val pieces: WordPiece,
    private val dims: Int,
    private val scales: ByteBuffer,
    private val vectors: ByteBuffer,
) : VectorSource {

    val size: Int get() = pieces.size

    override fun vector(text: String): Vec {
        val ids = pieces.ids(text)
        val sum = DoubleArray(dims)
        for (i in ids) {
            val s = scales.getFloat(i * 4).toDouble()
            val base = i * dims
            for (d in 0 until dims) sum[d] += vectors.get(base + d) * s
        }
        var n = 0.0
        for (x in sum) n += x * x
        n = sqrt(n)
        if (n > 0) for (d in 0 until dims) sum[d] /= n      // the mean's direction: dividing by the count changes nothing
        return Vec.dense(sum)
    }

    companion object {
        const val FILE = "era-mrl256-v1.emb"
        private const val VERSION = 1

        /** Opens [file] (memory-mapped, read only). [id] tags stored vectors so a new table re-embeds (§3.7). */
        fun open(file: File, id: String = file.nameWithoutExtension): EmbeddingTable {
            RandomAccessFile(file, "r").use { raf ->
                val map = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(4).also { map.get(it) }
                require(String(magic, Charsets.US_ASCII) == "ERAE") { "Not an embedding table: ${file.name}" }
                require(map.int == VERSION) { "Unknown embedding table version in ${file.name}" }
                val n = map.int
                val dims = map.int
                val unk = map.int
                val maxChars = map.int
                val vocab = HashMap<String, Int>(n * 2)
                val buf = ByteArray(512)
                for (i in 0 until n) {
                    val len = map.short.toInt() and 0xFFFF
                    val b = if (len <= buf.size) buf else ByteArray(len)
                    map.get(b, 0, len)
                    vocab[String(b, 0, len, Charsets.UTF_8)] = i
                }
                map.position(map.position() + (-map.position() and 3))
                val scales = map.slice().order(ByteOrder.LITTLE_ENDIAN).also { it.limit(n * 4) }
                map.position(map.position() + n * 4)
                val vectors = map.slice().also { it.limit(n * dims) }
                require(vectors.remaining() == n * dims) { "Embedding table ${file.name} is cut short" }
                return EmbeddingTable(id, WordPiece(vocab, unk, maxChars), dims, scales, vectors)
            }
        }
    }
}

/** Remembers the last [max] texts' vectors: Ask, tastes and trees embed the same saves again and again. */
class CachedVectors(private val inner: VectorSource, private val max: Int = 2000) : VectorSource {
    override val id: String get() = inner.id
    override val sparse: Boolean get() = inner.sparse
    private val seen = object : LinkedHashMap<String, Vec>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Vec>?) = size > max
    }
    override fun vector(text: String): Vec {
        synchronized(seen) { seen[text]?.let { return it } }
        val v = inner.vector(text)
        synchronized(seen) { seen[text] = v }
        return v
    }
}

/**
 * The BERT "uncased" tokeniser as Hugging Face `tokenizers` runs it (BertNormalizer with lowercase and accent
 * stripping, BertPreTokenizer, WordPiece with "##"): clean the text, space out CJK ideographs, decompose and drop
 * combining marks, lowercase, split on white space and punctuation, then take the longest known piece from the left.
 */
class WordPiece(private val vocab: Map<String, Int>, private val unk: Int, private val maxChars: Int = 100) {
    val size: Int get() = vocab.size

    fun ids(text: String): List<Int> {
        val out = ArrayList<Int>()
        for (word in words(normalise(text))) piece(word, out)
        return out
    }

    fun tokens(text: String): List<String> {
        val back = HashMap<Int, String>(vocab.size * 2).also { m -> vocab.forEach { (k, v) -> m[v] = k } }
        return ids(text).map { back[it] ?: "?" }
    }

    internal fun normalise(text: String): String {
        val sb = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == 0 || cp == 0xFFFD || control(cp) -> {}
                space(cp) -> sb.append(' ')
                cjk(cp) -> sb.append(' ').appendCodePoint(cp).append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        val nfd = Normalizer.normalize(sb, Normalizer.Form.NFD)
        val kept = StringBuilder(nfd.length)
        i = 0
        while (i < nfd.length) {
            val cp = nfd.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.getType(cp) != Character.NON_SPACING_MARK.toInt()) kept.appendCodePoint(cp)
        }
        return lower(kept)
    }

    /** Per-character lowercase, as Rust's `char::to_lowercase` does (no locale rules, no context). */
    private fun lower(s: CharSequence): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = Character.codePointAt(s, i)
            i += Character.charCount(cp)
            if (cp == 0x130) sb.append("i̇") else sb.appendCodePoint(Character.toLowerCase(cp))
        }
        return sb.toString()
    }

    internal fun words(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.isNotEmpty()) { out.add(cur.toString()); cur.setLength(0) } }
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isWhitespace(cp) || Character.getType(cp) == Character.SPACE_SEPARATOR.toInt() -> flush()
                punct(cp) -> { flush(); out.add(String(Character.toChars(cp))) }
                else -> cur.appendCodePoint(cp)
            }
        }
        flush()
        return out
    }

    private fun piece(word: String, out: MutableList<Int>) {
        if (word.codePointCount(0, word.length) > maxChars) { out.add(unk); return }
        val found = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var hit = -1
            while (end > start) {
                if (end < word.length && Character.isLowSurrogate(word[end])) { end--; continue }
                val sub = if (start == 0) word.substring(start, end) else "##" + word.substring(start, end)
                val id = vocab[sub]
                if (id != null) { hit = id; break }
                end--
            }
            if (hit < 0) { out.add(unk); return }
            found.add(hit)
            start = end
        }
        out.addAll(found)
    }

    private fun control(cp: Int): Boolean {
        if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
        val t = Character.getType(cp)
        return t == Character.CONTROL.toInt() || t == Character.FORMAT.toInt() ||
            t == Character.UNASSIGNED.toInt() || t == Character.PRIVATE_USE.toInt()
    }

    private fun space(cp: Int) = cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code ||
        Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()

    private fun cjk(cp: Int) = cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x2A6DF ||
        cp in 0x2A700..0x2B73F || cp in 0x2B740..0x2B81F || cp in 0x2B820..0x2CEAF || cp in 0xF900..0xFAFF ||
        cp in 0x2F800..0x2FA1F

    private fun punct(cp: Int): Boolean {
        if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
        return when (Character.getType(cp).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
            Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
            Character.OTHER_PUNCTUATION -> true
            else -> false
        }
    }
}
