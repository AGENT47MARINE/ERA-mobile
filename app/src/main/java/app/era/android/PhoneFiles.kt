package app.era.android

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.PhoneIndex
import app.era.consent.Purpose
import app.era.wallet.EraSql
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Files and photos on the phone (PLAN R10.5, SYSTEM-DESIGN §3.8). Photos through MediaStore with Android's photo
 * permission (all, or only the ones you allowed); documents in folders you picked. Listing is cheap and runs with
 * each pass; reading (OCR, the document reader) runs while charging and idle, at most [PER_NIGHT] files a night.
 * The files stay where they are: ERA keeps their text, or nothing for a file holding an ID or bank number.
 */
object PhoneFiles {
    private const val NIGHTLY = "phone-index-nightly"
    private const val SOON = "phone-index-soon"
    const val PER_NIGHT = 300
    private const val MAX_FILES_PER_FOLDER = 5000
    private const val MAX_TEXT_BYTES = 200_000
    private val DOC_MIMES = setOf("application/pdf", "text/plain", "text/markdown", "text/csv", "text/html")

    fun index(app: EraApp) = PhoneIndex(EraSql(app.db))

    // -- permissions and folders ------------------------------------------------------------------------------------

    /** The photo permissions to ask for: all photos, or only some (Android 14+ lets you choose). */
    val PHOTO_PERMISSIONS: Array<String> get() = when {
        android.os.Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        android.os.Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun photoAccess(c: Context): String = when {
        PHOTO_PERMISSIONS.first().let { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } -> "all"
        android.os.Build.VERSION.SDK_INT >= 34 &&
            c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED -> "some"
        else -> "none"
    }

    fun folders(app: EraApp): List<String> = (EraSql(app.db).one("SELECT blob FROM model_state WHERE name = 'files.folders'")?.get("blob") as ByteArray?)
        ?.let { b -> runCatching { JSONArray(String(b)).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull() }.orEmpty()

    private fun saveFolders(app: EraApp, list: List<String>) = EraSql(app.db).exec(
        "INSERT OR REPLACE INTO model_state(name, version, blob) VALUES ('files.folders', 1, ?)", JSONArray(list).toString().toByteArray())

    /** A folder from the system picker: kept with a lasting read grant. */
    fun addFolder(app: EraApp, tree: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        saveFolders(app, (folders(app) + tree.toString()).distinct())
        soon(app)
    }

    fun removeFolder(app: EraApp, tree: String) {
        saveFolders(app, folders(app) - tree)
        runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val sql = EraSql(app.db)
        sql.tx {
            sql.exec("DELETE FROM items WHERE item_key IN (SELECT 'file:' || uri FROM phone_files WHERE folder = ?)", tree)
            sql.exec("DELETE FROM phone_files WHERE folder = ?", tree)
        }
    }

    fun label(tree: String): String = Uri.decode(tree).substringAfterLast(':').ifBlank { "Folder" }

    // -- scheduling ---------------------------------------------------------------------------------------------------

    private fun constraints() = Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).setRequiresDeviceIdle(true).build()

    fun schedule(c: Context) {
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(NIGHTLY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<Worker>(24, TimeUnit.HOURS).setConstraints(constraints()).build())
    }

    fun soon(c: Context) {
        WorkManager.getInstance(c).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<Worker>().setConstraints(constraints()).build())
    }

    // -- listing ------------------------------------------------------------------------------------------------------

    fun listPhotos(c: Context): List<PhoneIndex.Found> {
        val out = ArrayList<PhoneIndex.Found>()
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        c.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, null, null, "${MediaStore.Images.Media.DATE_MODIFIED} DESC")?.use { k ->
            while (k.moveToNext()) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, k.getLong(0)).toString()
                out += PhoneIndex.Found(uri, "photo", k.getString(5), k.getString(1) ?: "photo", k.getString(2), k.getLong(3), k.getLong(4) * 1000)
            }
        }
        return out
    }

    /** Every document under [tree] (four levels down at most), by the system's document provider. */
    fun listFolder(c: Context, tree: String): List<PhoneIndex.Found> {
        val root = Uri.parse(tree)
        val out = ArrayList<PhoneIndex.Found>()
        fun walk(docId: String, depth: Int) {
            if (depth > 4 || out.size >= MAX_FILES_PER_FOLDER) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(root, docId)
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            c.contentResolver.query(children, cols, null, null, null)?.use { k ->
                while (k.moveToNext()) {
                    val id = k.getString(0); val mime = k.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) { walk(id, depth + 1); continue }
                    if (mime !in DOC_MIMES && mime?.startsWith("image/") != true) continue
                    out += PhoneIndex.Found(DocumentsContract.buildDocumentUriUsingTree(root, id).toString(), "file", tree,
                        k.getString(1) ?: "file", mime, k.getLong(3), k.getLong(4))
                }
            }
        }
        runCatching { walk(DocumentsContract.getTreeDocumentId(root), 0) }
        return out
    }

    // -- reading ------------------------------------------------------------------------------------------------------

    /** The text of one file: OCR for pictures, the document reader for PDFs, the text itself for text files. */
    suspend fun read(c: Context, t: PhoneIndex.Todo): String = withContext(Dispatchers.IO) {
        val uri = Uri.parse(t.uri)
        val mime = t.mime ?: c.contentResolver.getType(uri) ?: ""
        when {
            mime.startsWith("image/") -> DocText.ocr(InputImage.fromFilePath(c, uri))
            mime.startsWith("text/") -> c.contentResolver.openInputStream(uri)!!.use { s ->
                val b = ByteArray(MAX_TEXT_BYTES); val n = s.read(b).coerceAtLeast(0); String(b, 0, n, Charsets.UTF_8)
            }.let { if (mime == "text/html") it.replace(Regex("<[^>]+>"), " ") else it }
            mime == "application/pdf" -> {
                val tmp = File(c.cacheDir, "index").apply { mkdirs() }.let { File(it, "doc.pdf") }
                try {
                    c.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    DocText.extract(c, tmp, mime).text
                } finally { tmp.delete() }
            }
            else -> ""
        }.let { t.name + "\n" + it }
    }

    /** One pass: list what changed, then read up to [limit] files. Returns how many were read. */
    suspend fun run(app: EraApp, limit: Int = PER_NIGHT): Int {
        val idx = index(app)
        val kinds = mutableSetOf<String>()
        withContext(Dispatchers.IO) {
            if (app.consent.granted(Purpose.PHOTOS) && photoAccess(app) != "none") { idx.sync("photo", listPhotos(app)); kinds += "photo" }
            if (app.consent.granted(Purpose.FILES)) { folders(app).forEach { f -> idx.sync("file", listFolder(app, f), f) }; kinds += "file" }
        }
        var n = 0
        for (t in withContext(Dispatchers.IO) { idx.next(limit, kinds) }) {
            val text = runCatching { read(app, t) }.getOrNull()
            withContext(Dispatchers.IO) { if (text == null) idx.failed(t.uri) else { idx.read(t, text); n++ } }
        }
        if (n > 0) { app.db.count("index.read", n.toDouble()); BrainEngine.changed(app) }
        return n
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (app.setupDone) runCatching { run(app) }
            return Result.success()
        }
    }
}
