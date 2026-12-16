package app.era.models

import java.io.File
import java.security.MessageDigest

/**
 * Models arrive over USB only (SYSTEM-DESIGN.md §7.4): pushed to the app's external `files/models/`,
 * checked against models.lock.json (bundled in the APK), then moved inside the app and the pushed copy
 * deleted. A file that isn't pinned, or whose size or SHA-256 differs, is refused and left where it is.
 */
object ModelInbox {
    data class Pinned(val id: String, val file: String, val bytes: Long, val sha256: String)
    data class Result(val file: String, val outcome: String)   // installed | not_pinned | size_mismatch | hash_mismatch

    fun parseLock(json: String): List<Pinned> {
        val arr = org.json.JSONObject(json.trimStart('\uFEFF')).optJSONArray("models") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Pinned(o.getString("id"), o.getString("file"), o.getLong("bytes"), o.getString("sha256").lowercase())
        }
    }

    fun installed(filesDir: File): List<File> = File(filesDir, "models").listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

    fun process(inbox: File?, filesDir: File, pinned: List<Pinned>): List<Result> {
        val files = inbox?.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: return emptyList()
        val target = File(filesDir, "models").apply { mkdirs() }
        return files.map { f ->
            val pin = pinned.firstOrNull { it.file == f.name }
            val outcome = when {
                pin == null -> "not_pinned"
                f.length() != pin.bytes -> "size_mismatch"
                sha256(f) != pin.sha256 -> "hash_mismatch"
                else -> {
                    val tmp = File(target, f.name + ".part")
                    f.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 20); o.fd.sync() } }
                    check(tmp.renameTo(File(target, f.name))) { "Could not move ${f.name}" }
                    f.delete()
                    "installed"
                }
            }
            Result(f.name, outcome)
        }
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val buf = ByteArray(1 shl 20); while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
