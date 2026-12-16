package app.era.android

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit mono PCM as a WAV file in memory, for the speech model (reel pipeline design §5.1). Never written to disk in the clear. */
object Wav {
    private const val HEADER = 44

    fun encode(pcm: ShortArray, rate: Int = 16_000): ByteArray {
        val data = pcm.size * 2
        val b = ByteBuffer.allocate(HEADER + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data).put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII)).putInt(data)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }

    /** Length of a file made by [encode]. */
    fun seconds(wav: ByteArray): Double {
        if (wav.size < HEADER) return 0.0
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val rate = b.getInt(24); val bytesPerSample = b.getShort(32).toInt()
        return if (rate <= 0 || bytesPerSample <= 0) 0.0 else (wav.size - HEADER).toDouble() / (rate * bytesPerSample)
    }

    /** True when nothing audible was captured (the app blocks capture, or nothing was playing). */
    fun silent(pcm: ShortArray): Boolean = pcm.none { kotlin.math.abs(it.toInt()) >= 64 }
}
