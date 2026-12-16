package app.era.android

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.era.consent.Purpose
import app.era.tasks.AesBox
import app.era.tasks.OutsideLog
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * ERA's browser reads a saved link (PLAN R10.4, SYSTEM-DESIGN §3.8): the page's title, description and main text go
 * into the save's `text_alt` (marked "[page]"), and the card is written again from it. The page text is data: it is
 * quoted into the card like a caption, never followed as an instruction. Each read is a row in the outside log (host).
 */
object PageReader {
    private const val WORK = "page-reader"
    const val MARK = "[page] "
    private const val PER_RUN = 10
    private const val LIMIT_MS = 20_000L

    /** A fixed script: reads, returns one JSON string, changes nothing on the page. */
    const val READ_JS = """(function(){
      function m(n){var e=document.querySelector('meta[property="'+n+'"],meta[name="'+n+'"]');return e?(e.getAttribute('content')||''):'';}
      var main=document.querySelector('article')||document.querySelector('main')||document.body;
      var t=main?(main.innerText||''):'';
      return JSON.stringify({title:document.title||'',ogTitle:m('og:title'),ogDesc:m('og:description'),desc:m('description'),text:t.slice(0,6000)});
    })()"""

    /** Turns the script's answer into the text kept: description first, then the page's own text; at most 4,000 characters. */
    fun parse(raw: String?): String? {
        val json = raw?.let { r -> runCatching { JSONObject(if (r.startsWith("\"")) JSONObject("{\"v\":$r}").getString("v") else r) }.getOrNull() } ?: return null
        val parts = listOf(json.optString("ogTitle"), json.optString("title"), json.optString("ogDesc"), json.optString("desc"), json.optString("text"))
            .map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.length >= 3 }
        val seen = HashSet<String>()
        val kept = parts.filter { p -> seen.none { it.contains(p.lowercase()) } && seen.add(p.lowercase()) }
        val text = kept.joinToString("\n").take(4000)
        return text.takeIf { it.count(Char::isLetter) >= 20 && !it.contains("<script", true) }
    }

    /** Stores what was read and asks for the card again (rules now, the model in the night shift). */
    fun store(app: EraApp, saveId: Long, text: String) {
        val sql = EraSql(app.db)
        sql.tx {
            sql.exec("UPDATE items SET text_alt = ? WHERE id = (SELECT item_id FROM saves WHERE id = ?)", MARK + text, saveId)
            sql.exec("INSERT OR REPLACE INTO jobs(kind, ref_id, priority, state, next_at) VALUES ('card', ?, 1, 'pending', ?)", saveId, System.currentTimeMillis())
        }
        SaveCardWriter.afterSave(app)
    }

    fun log(app: EraApp, url: String) = runCatching {
        OutsideLog(EraSql(app.db), AesBox(app.keys::logKey)).record(null, "page_read", host(url), "read page", "Read a saved page in ERA's browser")
    }

    fun host(url: String) = url.substringAfter("://").substringBefore('/').removePrefix("www.")

    /** Reads saved links waiting to be read, on Wi-Fi or another unmetered network, when "Read links" is on. */
    fun soon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<Worker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()).build())
    }

    private fun waiting(app: EraApp): List<Pair<Long, String>> = EraSql(app.db).rows(
        """SELECT s.id, i.url FROM saves s JOIN items i ON i.id = s.item_id WHERE i.url LIKE 'https://%'
           AND (i.text_alt IS NULL OR i.text_alt NOT LIKE '[page]%') ORDER BY s.shared_at DESC LIMIT $PER_RUN""")
        .map { (it["id"] as Number).toLong() to it["url"] as String }

    /** Loads [url] in a WebView that is never shown, waits for it to settle, and runs [READ_JS]. Main thread only inside. */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun readOnce(context: Context, url: String): String? = withContext(Dispatchers.Main) {
        val web = WebView(context)
        configure(web)
        try {
            withTimeoutOrNull(LIMIT_MS) {
                suspendCancellableCoroutine { cont ->
                    var done = false
                    web.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, u: String) {
                            if (done) return
                            Handler(Looper.getMainLooper()).postDelayed({
                                if (done) return@postDelayed
                                done = true
                                view.evaluateJavascript(READ_JS) { r -> if (cont.isActive) cont.resume(r) }
                            }, 2500)                                   // pages that fill in after loading
                        }
                    }
                    web.loadUrl(url)
                }
            }
        } finally { web.stopLoading(); web.destroy() }
    }

    /** The same safe settings for the visible browser and the hidden reader. */
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true                 // reels and most pages need it; no bridge to ERA is ever added
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val app = applicationContext.era
            if (!app.setupDone || !app.consent.granted(Purpose.READ_LINKS) || !app.consent.granted(Purpose.SAVES)) return Result.success()
            for ((saveId, url) in withContext(Dispatchers.IO) { waiting(app) }) {
                val text = parse(runCatching { readOnce(applicationContext, url) }.getOrNull())
                withContext(Dispatchers.IO) {
                    log(app, url)
                    if (text != null) store(app, saveId, text)
                    else EraSql(app.db).exec("UPDATE items SET text_alt = '[page]' WHERE text_alt IS NULL AND id = (SELECT item_id FROM saves WHERE id = ?)", saveId)   // tried; not again
                }
            }
            return Result.success()
        }
    }
}
