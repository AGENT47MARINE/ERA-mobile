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
import app.era.wallet.EraSql
import app.era.wallet.SaveCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Writes the card for each save (PLAN.md §3 Saves). At once: a plain card by rules, so the save never sits blank.
 * While charging: the text model (pinned id "text") rewrites it, grounded against what was shared. A save stays
 * queued for the model until one has been pushed over USB.
 */
object SaveCardWriter {
    private const val MODEL = "text"
    private const val NOW = "save-cards-now"
    private const val CHARGING = "save-cards-charging"
    private const val NIGHTLY = "save-cards-nightly"

    private val LABELS = listOf("instagram.com" to "Instagram", "youtube.com" to "YouTube", "youtu.be" to "YouTube", "x.com" to "X",
        "twitter.com" to "X", "facebook.com" to "Facebook", "reddit.com" to "Reddit", "linkedin.com" to "LinkedIn", "maps.google" to "Google Maps",
        "goo.gl/maps" to "Google Maps", "zomato.com" to "Zomato", "swiggy.com" to "Swiggy", "amazon." to "Amazon", "flipkart.com" to "Flipkart")

    fun label(url: String?): String = url?.lowercase()?.let { u -> LABELS.firstOrNull { it.first in u }?.second
        ?: u.substringAfter("//").substringBefore('/').removePrefix("www.") } ?: "a note"

    /** [page]: what ERA's browser read from the link (R10.4), quoted into the card like the caption. */
    data class Pending(val saveId: Long, val title: String?, val url: String?, val text: String, val page: String? = null)

    private fun pending(app: EraApp, rulesOnly: Boolean): List<Pending> = EraSql(app.db).rows(
        """SELECT s.id, i.title, i.url, i.card_text, i.text_alt FROM jobs j JOIN saves s ON s.id = j.ref_id JOIN items i ON i.id = s.item_id
           WHERE j.kind = 'card' AND j.state = 'pending' ${if (rulesOnly) "AND NOT EXISTS (SELECT 1 FROM cards c WHERE c.save_id = s.id)" else ""}
           ORDER BY j.next_at LIMIT 50""").map {
        Pending((it["id"] as Number).toLong(), it["title"] as String?, it["url"] as String?, (it["card_text"] as String?).orEmpty(),
            (it["text_alt"] as String?)?.takeIf { t -> t.startsWith(PageReader.MARK) }?.removePrefix(PageReader.MARK))
    }

    internal fun store(app: EraApp, saveId: Long, m: SaveCards.Moment, done: Boolean) {
        val sql = EraSql(app.db)
        sql.tx {
            sql.exec("INSERT OR REPLACE INTO cards(save_id, schema_v, json, quotes, grounded) VALUES (?, 1, ?, ?, ?)",
                saveId, m.json(), m.quotes(), if (m.writer == "rules") 0 else 1)
            sql.exec("UPDATE saves SET status = ? WHERE id = ?", if (done) "carded" else "rules", saveId)
            if (done) sql.exec("UPDATE jobs SET state = 'done' WHERE kind = 'card' AND ref_id = ?", saveId)
        }
    }

    /** Rules cards for saves that have none yet. Returns how many were written. */
    fun rulesNow(app: EraApp): Int {
        if (!app.consent.granted(Purpose.SAVES)) return 0
        val today = LocalDate.now()
        return pending(app, rulesOnly = true).onEach { p ->
            store(app, p.saveId, SaveCards.rules(listOfNotNull(p.text, p.page).joinToString("\n"), p.title, p.url, today), done = false)
            TreeWork.afterCard(app, p.saveId)       // trees that grow on their own take it; the others are offered it
            AutomationEngine.saveReady(app, p.saveId)   // save jobs, once per save, and the follow-up helper
        }.size
    }

    /** Model cards for queued saves; stops at the first sign that no model is available. Returns how many were written. */
    suspend fun withModel(app: EraApp, until: Long = Long.MAX_VALUE): Int {
        if (!app.consent.granted(Purpose.SAVES)) return 0
        val today = LocalDate.now()
        var n = 0
        // a tapped reel with frames waiting gets its card from ReelReader, which sees the pictures too (reel pipeline design §5.3)
        val reelsWait = ReelReader.visionReady(app)
        val framed = if (!reelsWait) emptySet() else withContext(Dispatchers.IO) {
            EraSql(app.db).rows("SELECT DISTINCT save_id FROM media_queue WHERE kind = 'frame'").map { (it["save_id"] as Number).toLong() }.toSet()
        }
        for (p in withContext(Dispatchers.IO) { pending(app, rulesOnly = false) }.filter { it.saveId !in framed }) {
            if (System.currentTimeMillis() >= until) break      // the night's budget is spent; the rest wait for tomorrow
            val said = withContext(Dispatchers.IO) { EraSql(app.db).one("SELECT transcript FROM reel_reads WHERE save_id = ?", p.saveId)?.get("transcript") as String? }
            val sources = buildMap { put("caption", p.text); p.title?.let { put("page", it) }; p.page?.let { put("page_text", it.take(2500)) }; said?.takeIf { it.isNotBlank() }?.let { put("said", it) } }
            val reply = runCatching { app.ml.get().generateJson(MODEL, SaveCards.prompt(sources, label(p.url), today), SaveCards.SCHEMA, SaveCards.TOKENS) }.getOrNull()
                ?: break
            if (Regex(""""error"\s*:\s*"(no_runtime|no_model|load_failed)"""").containsMatchIn(reply)) break
            val card = SaveCards.fromModel(reply, sources, MODEL) ?: SaveCards.rules(p.text, p.title, p.url, today)
            withContext(Dispatchers.IO) { store(app, p.saveId, card, done = card.writer != "rules") }
            if (card.writer != "rules") { n++; app.db.count("save.card.model") } else app.db.count("save.card.model_failed")
        }
        return n
    }

    /** After a save: the rules card now, the model card when the phone is next charging. */
    fun afterSave(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<RulesWorker>().build())
        NightShift.soon(context)        // the model card is written in the night shift (R9.5)
    }

    /** Before the night shift (R9.5) the cards had their own charging workers; their names, so they can be cancelled. */
    val OLD_WORK = listOf(CHARGING, NIGHTLY)

    class RulesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) { rulesNow(applicationContext.era); Result.success() }
    }

}
