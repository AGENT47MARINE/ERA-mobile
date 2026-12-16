package app.era.android

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.brain.Ask
import app.era.brain.AskModel
import app.era.brain.Brain
import app.era.consent.Purpose
import app.era.feed.PublicFetcher
import app.era.feed.Rss
import app.era.feed.Sources
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Personalisation on the phone (PLAN.md M5, SYSTEM-DESIGN.md §2.2 E): the feed is fetched every 6 hours on an
 * unmetered network (and when you tap Refresh), the profile is rebuilt nightly while charging, and the widgets read a
 * sealed snapshot file, never the database. What the brain may read follows the consent switches at that moment.
 */
object BrainEngine {
    private const val FEED = "feed-refresh"
    private const val FEED_NOW = "feed-refresh-now"
    private const val NIGHTLY = "brain-nightly"
    private const val SNAPSHOT = "widget.snap"

    @Volatile private var brain: Brain? = null

    fun brain(app: EraApp): Brain = brain ?: synchronized(this) {
        brain ?: Brain(EraSql(app.db), gates = {
            Brain.Gates(saves = app.consent.granted(Purpose.SAVES), feed = app.consent.granted(Purpose.FEED),
                vault = app.consent.granted(Purpose.VAULT), trees = app.consent.granted(Purpose.TREES))
        }, cards = { if (app.consent.granted(Purpose.VAULT)) app.vault.cards() else emptyList() },
            trees = { if (app.consent.granted(Purpose.TREES)) app.trees else null }, vectors = app::meaning).also { brain = it }
    }

    /** Ask over everything you've allowed (PLAN.md §8): saves, kept stories, things seen (M4), the Wallet, your lines. */
    fun ask(app: EraApp): Ask = Ask(EraSql(app.db), gates = {
        Ask.Gates(saves = app.consent.granted(Purpose.SAVES), feed = app.consent.granted(Purpose.FEED),
            seen = WATCHING.any { app.consent.granted(it) }, vault = app.consent.granted(Purpose.VAULT),
            context = app.consent.granted(Purpose.CONTEXT_WALLET),
            files = app.consent.granted(Purpose.FILES), photos = app.consent.granted(Purpose.PHOTOS))
    }, cards = { if (app.consent.granted(Purpose.VAULT)) app.vault.cards() else emptyList() },
        model = AskModel { prompt, schema, maxTokens ->
            kotlinx.coroutines.runBlocking { runCatching { app.ml.get().generateJson("text", prompt, schema, maxTokens) }.getOrNull() }
                ?.takeIf { !it.contains("\"error\"") }
        }, vectors = app::meaning)

    private val WATCHING = listOf(Purpose.MEDIA, Purpose.NOTIFICATIONS, Purpose.APP_USAGE, Purpose.IMPORTS, Purpose.SCREENSHOTS)

    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(FEED, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<FeedWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()).build())
        wm.enqueueUniquePeriodicWork(NIGHTLY, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<NightlyWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build()).build())
    }

    /** You tapped Refresh: fetch now on any network (you asked for it), then rank. */
    fun refreshNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(FEED_NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<FeedWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

    fun refreshing(context: Context): Boolean = runCatching {
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(FEED_NOW).get().any { !it.state.isFinished }
    }.getOrDefault(false)

    /** Every source of the fixed list; one failing never blocks the others. Returns (new stories, sources that failed). */
    suspend fun fetchAll(app: EraApp): Pair<Int, Int> = coroutineScope {
        val b = brain(app)
        var refused = 0
        val fetcher = PublicFetcher(refused = { synchronized(this@BrainEngine) { refused++ } })
        val gate = Semaphore(4)
        val results = Sources.ALL.flatMap { s -> s.urls.map { s to it } }.map { (s, url) ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    when (val r = fetcher.get(url)) {
                        is PublicFetcher.Result.Ok -> runCatching { b.store(s, Rss.parse(r.bytes, Sources.host(r.url))) }.getOrNull()
                        is PublicFetcher.Result.Failed -> null
                    }
                }
            }
        }.awaitAll()
        val failed = results.count { it == null }
        health(app, "feed_failed", failed.toDouble()); health(app, "feed_refused", refused.toDouble())
        results.filterNotNull().sum() to failed
    }

    /** Content-free counters for the developer screen (SYSTEM-DESIGN.md §4.5). */
    private fun health(app: EraApp, key: String, v: Double) = runCatching {
        EraSql(app.db).exec("INSERT OR REPLACE INTO health(day, key, value) VALUES (?, ?, ?)", LocalDate.now().toEpochDay(), key, v)
    }

    // -- the widgets' snapshot ----------------------------------------------------------------------------------------

    suspend fun writeSnapshot(app: EraApp) {
        withContext(Dispatchers.IO) {
            val snap = if (app.consent.granted(Purpose.SAVES) || app.consent.granted(Purpose.FEED)) brain(app).snapshot() else JSONObject()
            // the one suggestion ERA is making now (R9.10), without counting the widget as having shown it
            if (AutomationEngine.routinesOn(app)) runCatching { AutomationEngine.suggestions(app).peek(System.currentTimeMillis()) }.getOrNull()
                ?.let { snap.put("suggest", JSONObject().put("title", it.title).put("why", it.why)) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, app.keys.widgetKey()) }
            val sealed = c.iv + c.doFinal(snap.toString().toByteArray())
            val tmp = File(app.filesDir, "$SNAPSHOT.tmp")
            tmp.writeBytes(sealed); tmp.renameTo(File(app.filesDir, SNAPSHOT))
        }
        updateWidgets(app)
    }

    fun readSnapshot(context: Context): JSONObject? = runCatching {
        val b = File(context.filesDir, SNAPSHOT).takeIf { it.exists() }?.readBytes() ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, context.era.keys.widgetKey(), GCMParameterSpec(128, b, 0, 12)) }
        JSONObject(String(c.doFinal(b, 12, b.size - 12)))
    }.getOrNull()

    suspend fun updateWidgets(context: Context) {
        runCatching { NextForYouWidget().updateAll(context) }
        runCatching { YourTasteWidget().updateAll(context) }
    }

    /** Feedback, a slider, a renamed taste: the brain forgets its cached model, the widgets catch up. */
    suspend fun changed(app: EraApp) {
        brain(app).invalidate()
        runCatching { writeSnapshot(app) }
    }

    /** Feed or Saves withdrawn: their data was erased by the consent centre; stop fetching and clear the widgets. */
    fun withdrawn(app: EraApp, p: Purpose) {
        if (p == Purpose.FEED) WorkManager.getInstance(app).run { cancelUniqueWork(FEED); cancelUniqueWork(FEED_NOW) }
        brain?.invalidate()
        File(app.filesDir, SNAPSHOT).delete()
        app.scope.launch { runCatching { writeSnapshot(app) } }
    }

    class FeedWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.setupDone || !app.consent.granted(Purpose.FEED)) return Result.success()
            return runCatching {
                fetchAll(app)
                withContext(Dispatchers.IO) { brain(app).run { retention(); scoreFeed() } }
                writeSnapshot(app)
                Result.success()
            }.getOrElse { if (runAttemptCount < 2) Result.retry() else Result.failure() }
        }
    }

    class NightlyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.setupDone) return Result.success()
            return runCatching {
                withContext(Dispatchers.IO) { brain(app).run { retention(); rebuild() } }
                writeSnapshot(app)
                Result.success()
            }.getOrElse { Result.failure() }
        }
    }
}
