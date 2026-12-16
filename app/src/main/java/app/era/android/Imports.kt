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
 * are read, one at a time, each up to [Exports.MAX_FILE_BYTES]; the rest of the archive is skipped without being kept.
 */
object Imports {
    data class Outcome(val read: Int, val stored: Int, val skippedLarge: Int)

    suspend fun fromUri(app: EraApp, uri: Uri, name: String): Outcome = withContext(Dispatchers.IO) {
        if (!Watch.allowed(app, "import")) return@withContext Outcome(0, 0, 0)
        val at = System.currentTimeMillis()
        var read = 0; var stored = 0; var large = 0
        fun one(path: String, s: InputStream) {
            val bytes = capped(s) ?: run { large++; return }
            val seen = try { Exports.read(mapOf(path to { bytes }), Exports.MAX - read).map { it.copy(imported = at) } }
                catch (e: OutOfMemoryError) { large++; return }
            read += seen.size
            stored += Health.metered(app) { Watch.writer(app).writeAll(seen) }
        }
        app.contentResolver.openInputStream(uri)?.use { input ->
            if (name.lowercase().endsWith(".json")) one(name, input)
            else ZipInputStream(input.buffered()).use { zip ->
                while (read < Exports.MAX) {
                    val e = zip.nextEntry ?: break
                    if (!e.isDirectory && Exports.wanted(e.name)) one(e.name, zip)
                    zip.closeEntry()
                }
            }
        }
        Outcome(read, stored, large)
    }

    /** The stream's bytes, or null (and the rest skipped) past [Exports.MAX_FILE_BYTES]. */
    private fun capped(s: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val n = s.read(buf); if (n < 0) break
            total += n
            if (total > Exports.MAX_FILE_BYTES) { while (s.read(buf) >= 0) Unit; return null }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
