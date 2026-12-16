package app.era.android

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.SeenLog
import app.era.wallet.EraSql
import java.util.concurrent.TimeUnit

/**
 * Keeps the 3-day limit on queued reel frames and sound even when the phone never charges and idles (final review #1):
 * a daily job with no conditions, and a pass each time ERA opens. Destroys only; never reads anything.
 */
object MediaHousekeeping {
    private const val DAILY = "media-housekeeping"

    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<Worker>(12, TimeUnit.HOURS).build())
    }

    fun now(app: EraApp): Int {
        runCatching { SeenLog.retain(EraSql(app.db), System.currentTimeMillis()) }   // watching events: 90 days
        runCatching { Load.daily(app) }   // storage and the step-down rule (R9.11)
        return runCatching { app.media.housekeep(System.currentTimeMillis()) }.getOrDefault(0)
    }

    class Worker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result { (applicationContext as? EraApp)?.let { now(it) }; return Result.success() }
    }
}
