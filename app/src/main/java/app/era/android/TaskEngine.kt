package app.era.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.era.consent.Purpose
import app.era.tasks.AesBox
import app.era.tasks.CardInfo
import app.era.tasks.CardSource
import app.era.tasks.Docs
import app.era.tasks.DotInfo
import app.era.tasks.Executors
import app.era.tasks.Goal
import app.era.tasks.Model
import app.era.tasks.Outcome
import app.era.tasks.OutsideLog
import app.era.tasks.Planner
import app.era.tasks.Runner
import app.era.tasks.SaveInfo
import app.era.tasks.Scheduler
import app.era.tasks.TaskBox
import app.era.tasks.TaskStore
import app.era.tasks.TaskText
import app.era.tasks.TreeInfo
import app.era.tasks.TreeSource
import app.era.tasks.SaveSource
import app.era.wallet.CardTypes
import app.era.wallet.ContextPack
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Action tasks on the phone (PLAN.md §8C). The runner is not a WorkManager job: a loop ticks every two seconds while a task
 * is under way and the app is alive; when it stops, one WorkManager wake-up is left for the next due moment (a default
 * answer, a retry). Reminders a task asked for are WorkManager jobs that carry only the task and step ids.
 */
object TaskEngine {
    private const val CHANNEL = "tasks"
    private const val REMIND_TAG = "task-remind"
    private const val WAKE = "task-wake"
    private var loop: Job? = null
    @Volatile private var runner: Runner? = null

    /** Payment limits that apply when a task has none ("The most one payment may be"). Unset by default. */
    fun payLimit(app: EraApp): Double? = app.prefs.getString("pay_limit", null)?.toDoubleOrNull()

    fun model(app: EraApp) = Model { prompt, schema, maxTokens ->
        runBlocking { runCatching { app.ml.get().generateJson("text", prompt, schema.toString(), maxTokens) }.getOrNull() }
            ?.takeIf { !it.contains("\"error\"") }
    }

    fun memory(app: EraApp): (String) -> List<Pair<Long, String>> = { goal ->
        if (!app.consent.granted(Purpose.CONTEXT_WALLET)) emptyList() else {
            val lines = app.context.lines().filter { !it.private }
            val pack = ContextPack.build(ContextPack.Purpose.TASKS, goal, lines, tokenBudget = 400)
            lines.filter { it.id in pack.lineIds }.map { it.id to it.text }
        }
    }

    fun cards(app: EraApp) = object : CardSource {
        private fun info(c: app.era.wallet.CardView) = CardInfo(c.id, c.type, CardTypes.label(c.type), c.title, c.issuer, c.amount, c.dueDate,
            c.expiryDate, c.status, app.vault.paidAt(c.id))
        override fun card(id: Long) = if (app.consent.granted(Purpose.VAULT)) app.vault.card(id)?.let(::info) else null
        override fun cards() = if (app.consent.granted(Purpose.VAULT)) app.vault.cards().map(::info) else emptyList()
        override fun markPaid(id: Long, at: Long) { if (app.consent.granted(Purpose.PAYMENTS) || app.consent.granted(Purpose.VAULT)) app.vault.markPaid(id, at) }
    }

    fun trees(app: EraApp) = TreeSource { id ->
        if (!app.consent.granted(Purpose.TREES)) null else app.trees.get(id)?.let { t ->
            TreeInfo(t.id, t.title, t.purpose, app.trees.reading(t.id), app.trees.dots(t.id).map { DotInfo(it.title, it.gist, it.url, it.kind) })
        }
    }

    fun saves(app: EraApp) = SaveSource { words, n ->
        if (!app.consent.granted(Purpose.SAVES)) emptyList() else app.trees.saves(limit = 2000)
            .map { s -> s to TaskText.keyWords(s.words() + " " + s.text.take(400)).count { it in words } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(n).map { (s, _) -> SaveInfo(s.title, s.url, "${s.summary} ${s.text.take(300)}") }
    }

    private class Reminds(val ctx: Context) : Scheduler {
        override fun remind(task: String, step: String, at: Long) {
            val delay = (at - System.currentTimeMillis()).coerceAtLeast(0)
            WorkManager.getInstance(ctx).enqueueUniqueWork("task-$task-$step", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<RemindWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setInputData(workDataOf("task" to task, "step" to step)).addTag(REMIND_TAG).addTag("task-$task").build())
        }
        override fun cancel(task: String) { WorkManager.getInstance(ctx).cancelAllWorkByTag("task-$task") }
    }

    fun cancelAll(ctx: Context) { WorkManager.getInstance(ctx).cancelAllWorkByTag(REMIND_TAG); WorkManager.getInstance(ctx).cancelUniqueWork(WAKE) }

    fun runner(app: EraApp): Runner = runner ?: synchronized(this) {
        runner ?: run {
            val sql = EraSql(app.db)
            val box = AesBox(app.keys::logKey)
            val store = TaskStore(sql, TaskBox(sql, AesBox(app.keys::taskWrapKey)))
            val log = OutsideLog(sql, box)
            val model = model(app); val cards = cards(app); val trees = trees(app); val sched = Reminds(app)
            val ex = Executors(cards, Docs(model, cards, trees, saves(app)), sched).all()
            Runner(store, log, ex, cards, sched, payLimit = { payLimit(app) }, model = model, memory = memory(app)).also { r ->
                runCatching { r.resumeAll() }
                runner = r
            }
        }
    }

    fun planner(app: EraApp) = Planner(model(app), cards(app), trees(app), memory(app))

    /** Plans and stores a new task (model calls: call off the main thread), then starts the loop. */
    fun create(app: EraApp, goal: Goal, level: String, limit: Double?): String {
        val t = runner(app).create(goal, planner(app), level, limit)
        kick(app)
        return t.id
    }

    /** Starts the loop if it isn't running. Safe to call often (on resume, after every answer). */
    fun kick(app: EraApp) {
        if (!app.consent.granted(Purpose.TASKS)) return
        synchronized(this) {
            if (loop?.isActive == true) return
            loop = app.scope.launch(Dispatchers.IO) {
                val r = runner(app)
                var idle = 0
                while (isActive && idle < 3) {
                    val starts = runCatching { r.tickAll() }.getOrDefault(emptyList())
                    starts.forEach { st ->
                        launch {
                            val o = runCatching { r.executor(st.step.tool)?.run(st) ?: Outcome.Failed("ERA can't do this kind of step") }
                                .getOrElse { Outcome.Retry(it.message ?: "Something went wrong") }
                            r.apply(st, o)
                        }
                    }
                    val busy = r.store.active().any { t -> r.store.steps(t.id).any { it.state == "running" || it.state == "planned" } }
                    idle = if (starts.isNotEmpty() || busy) 0 else idle + 1
                    delay(2_000)
                }
                wakeAt(app, r.nextDue())
            }
        }
    }

    private fun wakeAt(ctx: Context, at: Long?) {
        val wm = WorkManager.getInstance(ctx)
        if (at == null) { wm.cancelUniqueWork(WAKE); return }
        wm.enqueueUniqueWork(WAKE, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<WakeWorker>()
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0) + 1_000, TimeUnit.MILLISECONDS).build())
    }

    class WakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.consent.granted(Purpose.TASKS)) return Result.success()
            withContext(Dispatchers.IO) { val r = runner(app); r.store.active().forEach { runCatching { r.runInline(it.id) } } }
            kick(app)
            return Result.success()
        }
    }

    /** A reminder a task asked for. The words come from the sealed step when it fires; the work itself holds only ids. */
    class RemindWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.consent.granted(Purpose.TASKS) || !Reminders.canNotify(app)) return Result.success()
            val task = inputData.getString("task") ?: return Result.success()
            val step = inputData.getString("step") ?: return Result.success()
            val r = runner(app)
            val t = r.store.task(task) ?: return Result.success()
            if (t.state == "cancelled") return Result.success()
            val s = r.store.step(task, step) ?: return Result.success()
            val unless = s.args.optString("unless")
            if (unless.isNotBlank() && r.store.step(task, unless)?.state == "done") return Result.success()
            val text = s.args.optString("text").ifBlank { r.title(t, s) }
            app.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Task reminders", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Reminders your tasks asked for" })
            val open = PendingIntent.getActivity(app, (task + step).hashCode(),
                Intent(app, MainActivity::class.java).putExtra("tab", "TASKS").putExtra("task", task), PendingIntent.FLAG_IMMUTABLE)
            val public = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("ERA reminder").setContentText("A task reminder").build()
            val n = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Reminder").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public).setContentIntent(open).setAutoCancel(true).build()
            @Suppress("MissingPermission") NotificationManagerCompat.from(app).notify((task + step).hashCode(), n)
            return Result.success()
        }
    }
}
