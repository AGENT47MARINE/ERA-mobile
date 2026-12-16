package app.era.android

import android.net.Uri
import app.era.brain.Exports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Imports an export you pick (a .zip from Instagram or Takeout, or one of its .json files). Only the files ERA knows
 * are read, each up to [MAX_FILE_BYTES]; the rest of the archive is skipped without being kept.
 */
object Imports {
    const val MAX_FILE_BYTES = 64L shl 20

    data class Outcome(val read: Int, val stored: Int, val skippedLarge: Int)

    suspend fun fromUri(app: EraApp, uri: Uri, name: String): Outcome = withContext(Dispatchers.IO) {
        if (!Watch.allowed(app, "import")) return@withContext Outcome(0, 0, 0)
        val files = LinkedHashMap<String, () -> ByteArray>()
        var large = 0
        app.contentResolver.openInputStream(uri)?.use { input ->
            if (name.lowercase().endsWith(".json")) {
                capped(input)?.let { b -> files[name] = { b } } ?: large++
            } else ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (!e.isDirectory && Exports.wanted(e.name)) capped(zip)?.let { b -> files[e.name] = { b } } ?: large++
                    zip.closeEntry()
                }
            }
        }
        val seen = Exports.read(files)
        Outcome(seen.size, Health.metered(app) { Watch.writer(app).writeAll(seen) }, large)
    }

    /** The stream's bytes, or null (and the rest skipped) past [MAX_FILE_BYTES]. */
    private fun capped(s: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val n = s.read(buf); if (n < 0) break
            total += n
            if (total > MAX_FILE_BYTES) { while (s.read(buf) >= 0) Unit; return null }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
