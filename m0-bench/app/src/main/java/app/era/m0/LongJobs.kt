package app.era.m0

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Tests the nightly-pipeline design (SYSTEM-DESIGN.md §3.3) against Android 16 job quotas:
 * a chain of 9-minute CPU-busy slices under charging + idle constraints. Every start, finish
 * and stop (with WorkManager's stop reason) goes to jobs.jsonl.
 */
object LongJobs {
    const val UNIQUE = "m0-long"
    private const val SLICE_MS = 9 * 60_000L

    fun enqueueChain(ctx: Context, slices: Int, constrained: Boolean) {
        val constraints = if (constrained) Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            .build() else Constraints.NONE

        fun req(i: Int): OneTimeWorkRequest = OneTimeWorkRequestBuilder<SliceWorker>()
            .setConstraints(constraints)
            .setInputData(Data.Builder().putInt("slice", i).putBoolean("constrained", constrained).build())
            .addTag(UNIQUE)
            .build()

        var chain = WorkManager.getInstance(ctx).beginUniqueWork(UNIQUE, ExistingWorkPolicy.REPLACE, req(0))
        for (i in 1 until slices) chain = chain.then(req(i))
        chain.enqueue()
        Results.append(ctx, "jobs.jsonl", JSONObject().put("ev", "enqueued").put("slices", slices)
            .put("constrained", constrained))
    }

    suspend fun status(ctx: Context): String = withContext(Dispatchers.IO) {
        val infos = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(UNIQUE).get()
        val sb = StringBuilder("Job chain '$UNIQUE': ${infos.size} slices\n")
        infos.forEach { wi ->
            val line = JSONObject()
                .put("ev", "status").put("id", wi.id.toString()).put("state", wi.state.name)
                .put("attempts", wi.runAttemptCount).put("stop_reason", wi.stopReason)
            Results.append(ctx, "jobs.jsonl", line)
            sb.append("  ${wi.state} attempts=${wi.runAttemptCount} stopReason=${wi.stopReason}\n")
        }
        sb.toString()
    }

    fun bucket(ctx: Context) = ctx.getSystemService(UsageStatsManager::class.java).appStandbyBucket

    fun charging(ctx: Context) = ctx.getSystemService(BatteryManager::class.java).isCharging
}

class SliceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val slice = inputData.getInt("slice", 0)
        val start = SystemClock.elapsedRealtime()
        fun line(ev: String) = JSONObject()
            .put("ev", ev).put("slice", slice).put("id", id.toString())
            .put("elapsed_ms", SystemClock.elapsedRealtime() - start)
            .put("bucket", LongJobs.bucket(ctx)).put("charging", LongJobs.charging(ctx))
            .put("attempt", runAttemptCount)

        Results.append(ctx, "jobs.jsonl", line("start"))
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        var units = 0L
        var lastLog = start
        try {
            while (SystemClock.elapsedRealtime() - start < 9 * 60_000L) {
                currentCoroutineContext().ensureActive()
                // ~CPU-bound unit of work, roughly what a model step costs in shape (not size)
                repeat(8) { digest.update(buf) }
                digest.digest()
                units++
                val now = SystemClock.elapsedRealtime()
                if (now - lastLog > 60_000) {
                    Results.append(ctx, "jobs.jsonl", line("progress").put("units", units))
                    lastLog = now
                }
                yield()
            }
            Results.append(ctx, "jobs.jsonl", line("finished").put("units", units))
            return Result.success()
        } catch (e: CancellationException) {
            Results.append(ctx, "jobs.jsonl", line("stopped").put("units", units).put("stop_reason", stopReason))
            throw e
        }
    }
}
