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
import app.era.tasks.Agents
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * The night shift (PLAN R9.5, SYSTEM-DESIGN §3.7): every piece of text-model work that nobody is waiting for runs
 * here, back to back, while the phone is charging and idle, so the model is loaded once (the :ml process unloads it
 * after two idle minutes). In order: save cards, tree readings, the wording of tomorrow's brief.
 *
 * Budget: [MINUTES] of model time a day, recorded in `health` as `model.minutes`, with the megabytes this process
 * wrote as `db.mb_written`. After a day over either limit, tonight's limit is halved.
 * The only model call on a screen path is Ask's written answer (NightShiftLintTest checks the screens).
 */
object NightShift {
    private const val SOON = "night-shift-soon"
    private const val NIGHTLY = "night-shift-nightly"
    /** Starting limits; to be tuned on the phone (the M0 timings). */
    const val MINUTES = 40.0
    const val MB_WRITTEN = 200.0

    private fun constraints() = Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true)
        .setRequiresDeviceIdle(true).build()

    /** Something new for the model (a save, a changed tree): done the next time the phone charges and rests. */
    fun soon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<Worker>().setConstraints(constraints()).build())
    }

    /** Registered once; also cancels the separate charging workers this replaces. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        (SaveCardWriter.OLD_WORK + TreeWork.OLD_WORK).forEach { wm.cancelUniqueWork(it) }
        wm.enqueueUniquePeriodicWork(NIGHTLY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<Worker>(24, TimeUnit.HOURS).setConstraints(constraints()).build())
    }

    data class Budget(val minutes: Double, val usedToday: Double, val halved: Boolean) {
        val left: Double get() = (minutes - usedToday).coerceAtLeast(0.0)
    }

    /** Tonight's limit: halved when yesterday went over on minutes or megabytes. */
    fun budget(app: EraApp, today: Long = LocalDate.now().toEpochDay()): Budget {
        val sql = EraSql(app.db)
        fun v(day: Long, key: String) = (sql.one("SELECT value FROM health WHERE day = ? AND key = ?", day, key)?.get("value") as Number?)?.toDouble() ?: 0.0
        val over = v(today - 1, "model.minutes") > MINUTES || v(today - 1, "db.mb_written") > MB_WRITTEN
        return Budget(if (over) MINUTES / 2 else MINUTES, v(today, "model.minutes"), over)
    }

    /** Runs the queue inside the budget. Returns what it did, for the health panel and the log. */
    suspend fun run(app: EraApp): String = withContext(Dispatchers.IO) {
        val day = LocalDate.now().toEpochDay()
        runCatching { app.media.housekeep(System.currentTimeMillis()) }   // the 3-day limit holds even on a spent night
        val b = budget(app, day)
        if (b.left <= 0.0) return@withContext "budget spent"
        val start = System.currentTimeMillis()
        val until = start + (b.left * 60_000).toLong()
        val wrote0 = writtenBytes()
        val done = ArrayList<String>()
        // 0. tapped reels: their sound, then their frames, in at most half of the night (reel pipeline design §5.2)
        SaveCardWriter.rulesNow(app)
        runCatching { ReelReader.run(app, minOf(until, ReelReader.budgetUntil(start, b.left))) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { done += it }
        // 1. save cards (rules first, so nothing waits on the model)
        SaveCardWriter.withModel(app, until).takeIf { it > 0 }?.let { done += "$it cards" }
        // 2. tree readings
        if (System.currentTimeMillis() < until) TreeWork.readAll(app, until).takeIf { it > 0 }?.let { done += "$it readings" }
        // 3. the words of tomorrow's brief, from the facts as they will stand at 07:15
        if (System.currentTimeMillis() < until && AutomationEngine.on(app) && AutomationEngine.agentsOn(app).contains("brief")) {
            runCatching { AutomationEngine.engine(app, night = true).agents.briefWords(nextBrief(System.currentTimeMillis())) }
                .getOrDefault(false).let { if (it) done += "brief words" }
        }
        val minutes = (System.currentTimeMillis() - start) / 60_000.0
        app.db.count("model.minutes", minutes)
        writtenBytes()?.let { w -> wrote0?.let { app.db.count("db.mb_written", ((w - it).coerceAtLeast(0) / 1e6)) } }
        app.db.count("night.runs")
        (done.joinToString(", ").ifBlank { "nothing to do" }) + if (b.halved) " (short night: yesterday went over)" else ""
    }

    /** The next brief time (Agents' slot) after [now]. */
    fun nextBrief(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val slot = Agents.SLOTS.first { it.agent == "brief" }.at
        val t = LocalTime.of(slot / 60, slot % 60)
        var at = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone).with(t)
        if (!at.toInstant().isAfter(java.time.Instant.ofEpochMilli(now))) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }

    /** Bytes this process has caused to be written to storage (Linux /proc/self/io), or null where it can't be read. */
    private fun writtenBytes(): Long? = runCatching {
        File("/proc/self/io").readLines().firstOrNull { it.startsWith("write_bytes:") }?.substringAfter(':')?.trim()?.toLong()
    }.getOrNull()

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.setupDone) return Result.success()
            runCatching { run(app) }
            return Result.success()
        }
    }
}
