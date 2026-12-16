package app.era.android

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.Taxonomy
import app.era.consent.Purpose
import app.era.tasks.Agents
import app.era.tasks.AutoEngine
import app.era.tasks.FileFacts
import app.era.tasks.Goal
import app.era.tasks.Miner
import app.era.tasks.Runner
import app.era.tasks.SuggestionQueue
import app.era.tasks.Note
import app.era.tasks.saveFacts
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Automations on the phone (PLAN.md §8E, SYSTEM-DESIGN.md §3.6). One inexact alarm (a 10-minute window, no exact-alarm
 * permission) for the earliest due moment, a 15-minute WorkManager check as the back-up, a re-arm after a restart, a
 * folder scan when charging and when ERA opens. Nothing runs unless the Automations purpose is on.
 */
object AutomationEngine {
    private const val CHECK = "auto-check"
    private const val FOLDERS = "auto-folders"
    private const val CH_JOBS = "auto_jobs"
    private const val CH_UPDATES = "auto_updates"
    private const val CH_REMIND = "auto_reminders"

    fun on(app: EraApp) = app.consent.granted(Purpose.AUTOMATIONS)

    /** [night]: the night shift's engine, the only one given the text model (R9.5); by day the brief is worded by rules or from the night's words. */
    fun engine(app: EraApp, night: Boolean = false): AutoEngine = AutoEngine(EraSql(app.db), app.keys::jobsMac, ZoneId.systemDefault(),
        cards = { if (app.consent.granted(Purpose.VAULT)) app.vault.cards() else emptyList() },
        model = if (night) TaskEngine.model(app) else null, poster = { post(app, it) }, agentsOn = { agentsOn(app) },
        // a prepared task is planned and then waits: "ask me first" starts nothing until you say yes to the plan (R9.2)
        prepareTask = { goal, cardId -> if (app.consent.granted(Purpose.TASKS)) TaskEngine.create(app, Goal(goal, cardId), Runner.ASK_FIRST, null) else null },
        cancelTask = { id -> TaskEngine.runner(app).cancel(id) }, routines = { routinesOn(app) })

    // -- routines (PLAN.md §8F): what you repeat, offered one at a time ---------------------------------------------------

    fun routinesOn(app: EraApp) = on(app) && app.consent.granted(Purpose.ROUTINES)
    fun suggestions(app: EraApp) = SuggestionQueue(EraSql(app.db), ZoneId.systemDefault())

    /** Counts repeats and queues what's new. Returns how many suggestions were queued. Call off the main thread. */
    fun mine(app: EraApp): Int {
        if (!app.setupDone || !routinesOn(app)) return 0
        val sql = EraSql(app.db)
        return runCatching { Miner(sql, ZoneId.systemDefault(), suggestions(app)) { engine(app).store.all() }.run(System.currentTimeMillis()) }
            .getOrElse { app.db.count("routines.error"); 0 }
    }

    // -- which helpers are on (all by default) --------------------------------------------------------------------------

    fun agentsOn(app: EraApp): Set<String> {
        val off = EraSql(app.db).one("SELECT blob FROM model_state WHERE name = 'auto.agents'")?.get("blob")
            ?.let { runCatching { JSONObject(String(it as ByteArray)).optJSONArray("off") }.getOrNull() }
            ?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
        return Agents.ALL.toSet() - off
    }

    fun setAgent(app: EraApp, agent: String, on: Boolean) {
        val off = (Agents.ALL.toSet() - agentsOn(app)).let { if (on) it - agent else it + agent }
        EraSql(app.db).exec("INSERT OR REPLACE INTO model_state(name, version, blob) VALUES ('auto.agents', 1, ?)",
            JSONObject().put("off", JSONArray(off.sorted())).toString().toByteArray())
    }

    // -- scheduling -------------------------------------------------------------------------------------------------------

    fun schedule(context: Context) {
        val app = context.applicationContext as EraApp
        if (!on(app)) return
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(CHECK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).build())
        wm.enqueueUniquePeriodicWork(FOLDERS, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<FolderWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).build()).build())
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(CHECK); wm.cancelUniqueWork(FOLDERS)
        context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context))
        NotificationManagerCompat.from(context).cancelAll()
    }

    private fun alarmIntent(context: Context) = PendingIntent.getBroadcast(context, 7101, Intent(context, AutoAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Runs whatever is due and arms the alarm for the next moment. Call off the main thread. */
    @Synchronized fun tick(context: Context): List<String> {
        val app = context.applicationContext as EraApp
        if (!app.setupDone || !on(app)) return emptyList()
        val r = runCatching { engine(app).tick(System.currentTimeMillis()) }.getOrElse { app.db.count("automation.error"); return emptyList() }
        r.nextWake?.let { at ->
            context.getSystemService(AlarmManager::class.java).setWindow(AlarmManager.RTC_WAKEUP, at, 10 * 60_000L, alarmIntent(context))
        }
        if (r.fired.isNotEmpty()) app.db.count("automation.fired", r.fired.size.toDouble())
        return r.fired
    }

    /** After a save's card is written: save jobs and the follow-up helper. */
    fun saveReady(app: EraApp, saveId: Long) {
        if (!on(app)) return
        runCatching {
            val f = saveFacts(EraSql(app.db), saveId) { text -> Taxonomy.match(text, 3).map { it.first } } ?: return
            engine(app).onSave(f, System.currentTimeMillis())
        }
    }

    // -- folders you picked -------------------------------------------------------------------------------------------------

    /** Lists each picked folder's files (names, sizes and dates only) and hands them to the file jobs. */
    fun scanFolders(context: Context) {
        val app = context.applicationContext as EraApp
        if (!app.setupDone || !on(app)) return
        val e = engine(app)
        val folders = e.store.all().filter { it.trigger.type == "file" && it.enabled && it.signed }.mapNotNull { it.trigger.folder }.distinct()
        for (folder in folders) {
            val files = runCatching { list(context, Uri.parse(folder)) }.getOrNull()
            if (files == null) {
                e.store.all().filter { it.trigger.folder == folder }.forEach { EraSql(app.db).exec("UPDATE automations SET last_result = ? WHERE id = ?", "Can't see the folder: pick it again", it.id) }
                continue
            }
            e.onFiles(folder, files, System.currentTimeMillis())
        }
    }

    private fun list(context: Context, tree: Uri): List<FileFacts> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_MIME_TYPE)
        return context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext() && size < 2000) {
                    if (c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    add(FileFacts(c.getString(0) ?: continue, c.getLong(1), c.getLong(2)))
                }
            }
        } ?: throw SecurityException("no access")
    }

    // -- notifications --------------------------------------------------------------------------------------------------------

    private fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_JOBS, "Your automations", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Jobs you set up" })
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, "ERA updates", NotificationManager.IMPORTANCE_LOW).apply { description = "At most three a day: 9:00, 13:00 and 19:00" })
        nm.createNotificationChannel(NotificationChannel(CH_REMIND, "Automation reminders", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Reminders your jobs set" })
    }

    private fun post(app: EraApp, n: Note) {
        if (!Reminders.canNotify(app)) return
        channels(app)
        val ch = when (n.channel) { "rationed" -> CH_UPDATES; "reminders" -> CH_REMIND; else -> CH_JOBS }
        val open = PendingIntent.getActivity(app, n.id, Intent(app, MainActivity::class.java).putExtra("tab", n.open).putExtra("auto_ref", n.ref)
            .apply { n.ref?.takeIf { it.startsWith("task:") }?.let { putExtra("task", it.removePrefix("task:")) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val public = NotificationCompat.Builder(app, ch).setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("ERA").setContentText("Something from ERA").build()
        val b = NotificationCompat.Builder(app, ch).setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(n.title).setContentText(n.text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public).setContentIntent(open).setAutoCancel(true)
        if (n.lines.isNotEmpty()) b.setStyle(NotificationCompat.InboxStyle().also { s -> n.lines.take(10).forEach { s.addLine(it) } }.setSummaryText(n.text))
        else b.setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
        @Suppress("MissingPermission") NotificationManagerCompat.from(app).notify(n.id, b.build())
    }

    class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) { tick(applicationContext); Result.success() }
    }

    class FolderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            scanFolders(applicationContext); val n = mine(applicationContext as EraApp); tick(applicationContext)
            if (n > 0) runCatching { BrainEngine.writeSnapshot(applicationContext as EraApp) }     // the widget shows the new suggestion
            Result.success()
        }
    }
}

/** The inexact alarm, and the restart: both just run a check (which arms the next alarm). */
class AutoAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        Thread {
            try {
                if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) AutomationEngine.schedule(context)
                AutomationEngine.tick(context)
            } finally { done.finish() }
        }.start()
    }
}
