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
import app.era.trees.TreeReader
import app.era.wallet.ContextPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Context trees in the background (PLAN.md §8B). Readings run while the phone is charging (the text model takes
 * minutes on a phone CPU); until then a tree shows the plain reading built from the counts. A save, once read, is
 * placed: trees that grow on their own take it when sure, the others are offered it.
 */
object TreeWork {
    private const val MODEL = "text"
    private const val READ = "trees-read"
    private const val NIGHTLY = "trees-nightly"

    /** A reading for every tree that changed, in the night shift: the next time the phone charges (now, if it is). */
    fun readSoon(context: Context) = NightShift.soon(context)

    /** Before the night shift (R9.5) readings had their own charging workers; their names, so they can be cancelled. */
    val OLD_WORK = listOf(READ, NIGHTLY)

    /** The phone's text model, for the tree reader (blocking: called on a worker thread). */
    fun model(app: EraApp) = TreeReader.Model { prompt, schema, maxTokens ->
        runBlocking { runCatching { app.ml.get().generateJson(MODEL, prompt, schema, maxTokens) }.getOrNull() }
    }

    /** Lines of your Context Wallet that bear on the aim (never vault values; private lines stay out). */
    fun memory(app: EraApp, aim: String): List<Pair<Long, String>> {
        if (!app.consent.granted(Purpose.CONTEXT_WALLET)) return emptyList()
        val lines = app.context.lines().filter { !it.private }
        val pack = ContextPack.build(ContextPack.Purpose.TREES, aim, lines, tokenBudget = 300)
        return lines.filter { it.id in pack.lineIds }.map { it.id to it.text }
    }

    /** Trees whose written reading is missing or out of date: stale, or only a plain reading so far. */
    fun toRead(app: EraApp) = app.trees.list().filter { t ->
        app.trees.dotCount(t.id) >= 2 && (app.trees.stale(t.id) || app.trees.reading(t.id)?.optString("by") == "counts")
    }

    /** Reads what needs reading. Stops at the first sign that no model has been pushed (the plain reading stays). */
    fun readAll(app: EraApp, until: Long = Long.MAX_VALUE): Int {
        if (!app.consent.granted(Purpose.TREES)) return 0
        var n = 0
        for (t in toRead(app)) {
            if (System.currentTimeMillis() >= until) break
            val reader = TreeReader(app.trees, model(app))
            val rd = reader.read(t.id, memory(app, t.purpose))
            app.db.count(if (rd.optString("by") == "model") "tree.read.model" else "tree.read.counts")
            if (rd.optString("by") == "model") n++ else break
        }
        return n
    }

    /** After a save has its first card. */
    fun afterCard(app: EraApp, saveId: Long) {
        if (!app.consent.granted(Purpose.TREES)) return
        val fits = runCatching { app.trees.placeSave(saveId) }.getOrDefault(emptyList())
        if (fits.any { it.grow && it.sure }) { app.db.count("tree.grew"); readSoon(app) }
    }
}
