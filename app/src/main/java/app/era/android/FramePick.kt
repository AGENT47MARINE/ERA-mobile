package app.era.android

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Chooses which frames of a tapped reel are kept for the night (reel pipeline design §5.1): up to 4, as different from each
 * other as possible, preferring frames whose on-screen text changed. Pure arithmetic, plus a small Android helper.
 */
object FramePick {
    /** Long edge, in pixels, of a kept frame (sealed as JPEG quality 85). */
    const val EDGE = 448
    private const val MIN_DISTANCE = 6
    private const val OCR_BONUS = 8

    /** 64-bit difference hash: the picture box-averaged to 9×8, each bit = left cell brighter than its right neighbour. */
    fun dHash(luma: IntArray, w: Int, h: Int): Long {
        val cells = DoubleArray(9 * 8)
        for (gy in 0 until 8) for (gx in 0 until 9) {
            val x0 = gx * w / 9; val x1 = maxOf(x0 + 1, (gx + 1) * w / 9)
            val y0 = gy * h / 8; val y1 = maxOf(y0 + 1, (gy + 1) * h / 8)
            var sum = 0L
            for (y in y0 until y1) for (x in x0 until x1) sum += luma[y * w + x]
            cells[gy * 9 + gx] = sum.toDouble() / ((x1 - x0) * (y1 - y0))
        }
        var bits = 0L
        for (gy in 0 until 8) for (gx in 0 until 8) if (cells[gy * 9 + gx] > cells[gy * 9 + gx + 1]) bits = bits or (1L shl (gy * 8 + gx))
        return bits
    }

    /** Indices (in time order) of the frames to keep: the first, then greedily the one farthest from all kept so far. */
    fun pick(hashes: List<Long>, ocrChanged: List<Boolean>, max: Int = 4): List<Int> {
        if (hashes.isEmpty()) return emptyList()
        val chosen = mutableListOf(0)
        while (chosen.size < max) {
            var best = -1; var bestScore = -1
            for (i in hashes.indices) {
                if (i in chosen) continue
                val d = chosen.minOf { java.lang.Long.bitCount(hashes[i] xor hashes[it]) }
                if (d < MIN_DISTANCE) continue
                val score = d + if (ocrChanged.getOrElse(i) { false }) OCR_BONUS else 0
                if (score > bestScore) { bestScore = score; best = i }
            }
            if (best < 0) break
            chosen += best
        }
        return chosen.sorted()
    }

    /** A frame shrunk to [EDGE], its hash, and its JPEG bytes. The caller recycles [full]. */
    fun shrink(full: Bitmap): Pair<Long, ByteArray> {
        val scale = EDGE.toFloat() / maxOf(full.width, full.height)
        val small = if (scale >= 1f) full else Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
        val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        val luma = IntArray(px.size) { val c = px[it]; ((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000 }
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val hash = dHash(luma, small.width, small.height)
        if (small !== full) small.recycle()
        return hash to jpeg
    }
}
