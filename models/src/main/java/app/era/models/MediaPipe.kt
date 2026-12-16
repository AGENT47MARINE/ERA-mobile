package app.era.models

import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Hands decrypted frames and sound to the :ml process through pipes, so nothing is written to disk in the clear and the
 * binder's 1 MB limit doesn't apply (reel pipeline design §6.3).
 */
object MediaPipe {
    const val MAX_BYTES = 4 shl 20

    /** One read end per item; a writer thread fills each pipe and closes it. */
    fun send(items: List<ByteArray>): Array<ParcelFileDescriptor> = items.map { bytes ->
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread({ runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) } } }, "era-media-pipe").start()
        read
    }.toTypedArray()

    fun read(fd: ParcelFileDescriptor, max: Int = MAX_BYTES): ByteArray? =
        runCatching { ParcelFileDescriptor.AutoCloseInputStream(fd).use { readStream(it, max) } }.getOrNull()

    /** All of [i], or null when it holds more than [max] bytes. */
    fun readStream(i: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 shl 10)
        while (true) {
            val n = i.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
    }
}
