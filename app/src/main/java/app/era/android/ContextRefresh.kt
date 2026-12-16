package app.era.android

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.consent.Purpose
import app.era.wallet.Keywords
import java.util.concurrent.TimeUnit

/**
 * Re-derives the learned Context Wallet lines from kept evidence (PLAN.md §8A): never appended, rebuilt. In M1 the
 * evidence is your saves (keywords) and vault cards (commitments, kept by the vault itself). Runs every night while
 * charging, a few seconds after a burst of saves, and when you tap Refresh. Your own and locked lines are never touched.
 */
object ContextRefresh {
    private const val NIGHTLY = "context-nightly"
    private const val SOON = "context-soon"

    /** Returns how many keywords were learned, or null when the Context Wallet is off. */
    fun run(app: EraApp, now: Long = System.currentTimeMillis()): Int? {
        if (!app.consent.granted(Purpose.CONTEXT_WALLET)) return null
        val docs = if (!app.consent.granted(Purpose.SAVES)) emptyList() else
            app.db.db.rawQuery("""SELECT s.id, coalesce(i.title, '') || char(10) || coalesce(i.card_text, '') || char(10) || coalesce(i.url, ''), s.shared_at
                FROM saves s JOIN items i ON i.id = s.item_id WHERE s.shared_at > ? ORDER BY s.shared_at DESC LIMIT 2000""",
                now - 365L * 86_400_000L).use { c ->
                buildList { while (c.moveToNext()) add(Keywords.Doc("save:${c.getLong(0)}", c.getString(1), c.getLong(2))) }
            }
        val learned = Keywords.mine(docs, now)
        app.context.replaceLearned("keywords", learned)
        app.db.count("context.refresh")
        return learned.size
    }

    /** Nightly while charging (registered once; WorkManager keeps it). */
    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<Worker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).build()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NIGHTLY, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** After a save: once, 10 seconds after the last of a burst. */
    fun soon(context: Context) {
        val req = OneTimeWorkRequestBuilder<Worker>().setInitialDelay(10, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result { run(applicationContext.era); return Result.success() }
    }
}
