package app.era.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.Seen
import app.era.brain.Weights
import app.era.wallet.EraSql
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.TimeUnit

/**
 * The screenshots folder you pick (PLAN.md §5.1 source 9). While charging, each new picture is read by OCR on the
 * phone and kept as text with a save-like weight. The picture itself is never copied.
 */
object Screenshots {
    private const val NAME = "screenshots-folder"
    private const val FOLDER = "shots.folder"
    private const val CURSOR = "shots.cursor"
    const val PER_RUN = 40
    private const val MIN_TEXT = 20

    fun isShot(name: String, mime: String?): Boolean =
        mime?.startsWith("image/") == true && !name.startsWith(".trashed-") && !name.startsWith(".pending-") && !name.startsWith(".")

    fun clean(ocr: String): String? {
        val lines = ocr.lines().map { it.trim() }.filter { it.length >= 3 }
        return lines.joinToString("\n").takeIf { it.length >= MIN_TEXT }
    }

    fun folder(app: EraApp): String? = EraSql(app.db).one("SELECT metrics FROM model_state WHERE name = ?", FOLDER)?.get("metrics") as String?

    fun setFolder(app: EraApp, tree: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val sql = EraSql(app.db)
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", FOLDER, tree.toString())
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", CURSOR, System.currentTimeMillis().toString())  // from now on
    }

    fun clearFolder(app: EraApp) {
        folder(app)?.let { f -> runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(f), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        EraSql(app.db).exec("DELETE FROM model_state WHERE name IN (?, ?)", FOLDER, CURSOR)
    }

    fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<Worker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build()).build())

    suspend fun run(app: EraApp): Int {
        // paused or withdrawn: screenshots taken meanwhile are never read later
        if (!Watch.allowed(app, "ocr")) { skipTo(app, System.currentTimeMillis()); return 0 }
        val tree = folder(app) ?: return 0
        val sql = EraSql(app.db)
        val cursor = (sql.one("SELECT metrics FROM model_state WHERE name = ?", CURSOR)?.get("metrics") as String?)?.toLongOrNull() ?: 0L
        val todo = todo(PhoneFiles.listFolder(app, tree), cursor, { sql.one("SELECT 1 AS x FROM items WHERE item_key = ?", "shot:$it") != null }, PER_RUN)
        var n = 0
        for (f in todo) {
            if (!Watch.allowed(app, "ocr")) break
            val text = runCatching { DocText.ocr(InputImage.fromFilePath(app, Uri.parse(f.uri))) }.getOrNull()?.let { clean(it) }
            if (text != null && Watch.writer(app).write(Seen("ocr", "screenshot", "screenshot", Weights.SAVE_OR_LIKE, f.modified,
                    key = "shot:${f.uri}", title = text.lineSequence().first().take(120), text = text))) n++
            skipTo(app, f.modified)
        }
        return n
    }

    /** New pictures from [cursor] on, including ones sharing its time, minus those already read ([done] by uri). */
    fun todo(found: List<app.era.brain.PhoneIndex.Found>, cursor: Long, done: (String) -> Boolean, max: Int) =
        found.filter { it.modified >= cursor && isShot(it.name, it.mime) && !done(it.uri) }.sortedBy { it.modified }.take(max)

    private fun skipTo(app: EraApp, t: Long) =
        EraSql(app.db).exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", CURSOR, t.toString())

    class Worker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext as? EraApp ?: return Result.success()
            Health.meteredSuspend(app) { runCatching { run(app) } }
            return Result.success()
        }
    }
}
