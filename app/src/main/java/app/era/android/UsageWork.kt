package app.era.android

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.Seen
import app.era.wallet.EraSql
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Reads app sessions every 6 hours from where it stopped (needs Android's usage access and the App usage purpose). */
object UsageWork {
    private const val NAME = "usage-sessions"
    private const val CURSOR = "usage.cursor"

    fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<Worker>(6, TimeUnit.HOURS).build())

    fun hasAccess(c: Context): Boolean = c.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED

    fun run(app: EraApp, now: Long = System.currentTimeMillis()): Int {
        // paused, withdrawn or no access: that time is never read later
        if (!Watch.allowed(app, "usage", now) || !hasAccess(app)) { skipTo(app, now); return 0 }
        val sql = EraSql(app.db)
        val from = (sql.one("SELECT metrics FROM model_state WHERE name = ?", CURSOR)?.get("metrics") as String?)?.toLongOrNull() ?: return run { skipTo(app, now); 0 }
        val evs = ArrayList<UsageSessions.Ev>()
        val q = app.getSystemService(UsageStatsManager::class.java).queryEvents(from, now)
        val e = UsageEvents.Event()
        while (q.hasNextEvent()) {
            q.getNextEvent(e)
            val t = when (e.eventType) { UsageEvents.Event.ACTIVITY_RESUMED -> UsageSessions.RESUMED; UsageEvents.Event.ACTIVITY_PAUSED -> UsageSessions.PAUSED; else -> continue }
            evs += UsageSessions.Ev(e.packageName, t, e.timeStamp)
        }
        val r = UsageSessions.fold(evs, now, ZoneId.systemDefault())
        val n = Watch.writer(app).writeAll(r.sessions.map { Seen("usage", it.pkg, "session", 0.0, it.start, dwellMs = it.end - it.start) })
        skipTo(app, r.openSince ?: now)
        return n
    }

    private fun skipTo(app: EraApp, t: Long) =
        EraSql(app.db).exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", CURSOR, t.toString())

    class Worker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext as? EraApp ?: return Result.success()
            Health.metered(app) { runCatching { run(app) } }
            return Result.success()
        }
    }
}
