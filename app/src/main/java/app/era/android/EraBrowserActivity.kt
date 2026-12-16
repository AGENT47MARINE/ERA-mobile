package app.era.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import app.era.consent.Purpose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ERA's browser (PLAN R10.4): one saved link, opened inside ERA so you can look at the reel or page. "Read this
 * page" puts its title, description and text into the save. Links that leave the site open in your own browser;
 * nothing is downloaded and no bridge into ERA is offered to the page.
 */
class EraBrowserActivity : ComponentActivity() {
    private var web: WebView? = null
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val url = intent.getStringExtra(URL)?.takeIf { it.startsWith("https://") } ?: return finish()
        val saveId = intent.getLongExtra(SAVE, -1L).takeIf { it > 0 }
        val home = PageReader.host(url)
        setContent {
            EraTheme(this) {
                EraSurface {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(home.uppercase(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).padding(start = 8.dp), maxLines = 1)
                            if (saveId != null) GoButton(if (busy) "Reading…" else "Read this page", enabled = !busy) { read(saveId, url) }
                            TextButton(onClick = { finish() }) { Text("Close") }
                        }
                        Box(Modifier.fillMaxWidth().height(3.dp).background(Era.sunset))
                        AndroidView(factory = { ctx ->
                            WebView(ctx).also { w ->
                                PageReader.configure(w)
                                w.webViewClient = object : WebViewClient() {
                                    // stay on the saved site; anything else opens in your own browser
                                    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                                        val h = req.url.host?.removePrefix("www.").orEmpty()
                                        if (req.url.scheme == "https" && (h == home || h.endsWith(".$home") || home.endsWith(".$h"))) return false
                                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, req.url)) }
                                        return true
                                    }
                                }
                                w.loadUrl(url)
                                web = w
                            }
                        }, modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                }
                BackHandler { if (web?.canGoBack() == true) web?.goBack() else finish() }
            }
        }
    }

    private fun read(saveId: Long, url: String) {
        val w = web ?: return
        busy = true
        w.evaluateJavascript(PageReader.READ_JS) { raw ->
            lifecycleScope.launch {
                val text = PageReader.parse(raw)
                val app = era
                withContext(Dispatchers.IO) {
                    PageReader.log(app, w.url ?: url)
                    if (text != null && app.consent.granted(Purpose.SAVES)) PageReader.store(app, saveId, text)
                }
                busy = false
                Toast.makeText(this@EraBrowserActivity, if (text != null) "Added what this page says to the save." else "There was no readable text on this page.",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() { web?.destroy(); web = null; super.onDestroy() }

    companion object {
        private const val URL = "url"
        private const val SAVE = "save"
        fun open(c: Context, url: String, saveId: Long?) =
            c.startActivity(Intent(c, EraBrowserActivity::class.java).putExtra(URL, url).putExtra(SAVE, saveId ?: -1L))
    }
}
