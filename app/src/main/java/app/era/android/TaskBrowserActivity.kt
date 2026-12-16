package app.era.android

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import app.era.consent.Purpose
import app.era.tasks.Runner
import app.era.tasks.TaskText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * ERA's in-app browser for `operate` and `research` steps (PLAN.md R6.7, §8C): a WebView you watch. Code, not a model, fills
 * your details into fields it recognises, and stops at a final button (pay, place order, confirm, book, submit, cancel
 * subscription) for your approval, with a fingerprint check. It never types a password, a one-time code or card details,
 * never works around a CAPTCHA, declines every pop-up dialog, refuses certificate errors and plain http, and asks before
 * going to another site. Every site opened, form filled and button pressed goes to the outside log.
 */
class TaskBrowserActivity : FragmentActivity() {
    private lateinit var web: WebView
    private lateinit var task: String
    private lateinit var step: String
    private val hosts = mutableSetOf<String>()
    private var anyHost = false
    private val logged = mutableSetOf<String>()
    private var host by mutableStateOf("")
    private var ask by mutableStateOf<Triple<String, String, Boolean>?>(null)   // label, amounts, pays
    private var move by mutableStateOf<Uri?>(null)
    private var message by mutableStateOf<String?>(null)
    private var cardId = -1L
    private val io = CoroutineScope(Dispatchers.IO)

    private val runner get() = TaskEngine.runner(era)
    private fun log(kind: String, target: String, action: String, what: String, outcome: String = "done", detail: Map<String, String> = emptyMap()) =
        io.launch { runCatching { runner.log(task, step, kind, target, action, what, outcome, detail = detail) } }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        task = intent.getStringExtra("task") ?: return finish()
        step = intent.getStringExtra("step") ?: return finish()
        val a = JSONObject(intent.getStringExtra("action") ?: "{}")
        val url = TaskText.url(a.optString("url")) ?: return finish()
        a.optJSONArray("hosts")?.let { h -> (0 until h.length()).forEach { hosts += h.getString(it) } }
        anyHost = a.optBoolean("anyHost"); cardId = a.optLong("card", -1)
        if (!era.consent.granted(Purpose.TASKS)) return finish()

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.safeBrowsingEnabled = true
            settings.setGeolocationEnabled(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            addJavascriptInterface(Gate(), "EraGate")
            webViewClient = Client()
            webChromeClient = object : WebChromeClient() {
                // pop-up dialogs are declined automatically, as on the laptop
                override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult) = true.also { r.cancel() }
                override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult) = true.also { r.cancel() }
                override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: JsPromptResult) = true.also { r.cancel() }
                override fun onJsBeforeUnload(v: WebView?, u: String?, m: String?, r: JsResult) = true.also { r.confirm() }
            }
        }
        web.loadUrl(url)

        setContent {
            EraTheme(this) {
                EraSurface {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Text("ERA'S BROWSER · ${host.uppercase()}", Modifier.padding(12.dp), style = MaterialTheme.typography.labelLarge)
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(3.dp).background(Era.sunset))
                        message?.let { Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        AndroidView({ web }, Modifier.weight(1f).fillMaxWidth())
                        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = ::fillMine) { Text("Fill my details") }
                            if (cardId > 0) OutlinedButton(onClick = ::fillCard) { Text("Fill from Wallet") }
                        }
                        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { done(true) }) { Text("I'm done") }
                            TextButton(onClick = { done(false) }) { Text("Leave it out") }
                            TextButton(onClick = { finish() }) { Text("Later") }
                        }
                    }
                    ask?.let { (label, amounts, pays) -> AlertDialog(onDismissRequest = { ask = null },
                        title = { Text("Press “$label”?") },
                        text = { Text("On $host." + (if (amounts.isNotBlank()) "\n\nThe page shows:\n$amounts" else "") +
                            if (pays) "\n\nThis pays. You type card details or approve in your UPI app yourself." else "\n\nThis can't be undone.") },
                        confirmButton = { TextButton(onClick = { ask = null
                            Reveal.confirm(this, "Press “$label”?", host) { press(label, amounts, auto = false) } }) { Text("Yes, press it") } },
                        dismissButton = { TextButton(onClick = { ask = null; log("page", host, "handed_over", "you didn't press “$label”") }) { Text("No") } })
                    }
                    move?.let { u -> AlertDialog(onDismissRequest = { move = null },
                        title = { Text(if (u.scheme == "upi") "Open your UPI app?" else "Go to ${u.host}?") },
                        text = { Text(if (u.scheme == "upi") "The page wants your UPI app to approve a payment. You enter your PIN there; ERA doesn't see it."
                            else "This page wants to leave $host for ${u.host}. ERA only goes there if you say so.") },
                        confirmButton = { TextButton(onClick = { move = null; go(u) }) { Text("Go") } },
                        dismissButton = { TextButton(onClick = { move = null }) { Text("Stay") } })
                    }
                }
            }
        }
    }

    private fun allowed(h: String) = anyHost || hosts.any { TaskText.sameSite(it, h) }

    private fun go(u: Uri) {
        if (u.scheme == "upi") {
            log("upi", "UPI app", "handed_over", "a payment page opened your UPI app", "waiting")
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }.onFailure { message = "No UPI app opened." }
            return
        }
        u.host?.let { hosts += it.removePrefix("www.") }
        web.loadUrl(u.toString())
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            val u = req.url
            if (!req.isForMainFrame) return false
            return when {
                u.scheme == "upi" -> { move = u; true }
                u.scheme != "https" -> { message = "ERA's browser only opens secure (https) pages."; true }
                allowed(u.host ?: "") -> {
                    // leaving a search page: the site you chose becomes this step's site
                    if (anyHost && u.host?.contains("duckduckgo") == false) { anyHost = false; hosts += u.host!!.removePrefix("www.") }
                    false
                }
                else -> { move = u; true }
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            val h = Uri.parse(url).host?.removePrefix("www.") ?: return
            host = h; message = null
            if (logged.add(h)) log("page", h, "opened", view.title?.take(80) ?: "")
            view.evaluateJavascript(GATE_JS, null)
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel(); message = "This site's certificate isn't trusted, so ERA won't open it."
            log("page", Uri.parse(error.url).host ?: "a site", "opened", "refused: certificate not trusted", "failed")
        }
    }

    private inner class Gate {
        /** A final button was clicked on the page; the click is held until you decide. */
        @JavascriptInterface fun ask(label: String, amounts: String) = runOnUiThread {
            val t = runner.store.task(task) ?: return@runOnUiThread
            val clean = label.take(60); val amt = amounts.take(400)
            val pays = Regex("(?i)pay|₹|payment|buy|purchase|checkout").containsMatchIn(clean) || amt.isNotBlank() && Regex("(?i)pay").containsMatchIn(clean)
            val most = amt.lines().mapNotNull { TaskText.amountIn(it) }.maxOrNull()
            val limit = t.limit ?: TaskEngine.payLimit(era)
            if (most != null && limit != null && most > limit) {
                message = "The page shows ₹${TaskText.rupees(most)}, more than this task may spend (₹${TaskText.rupees(limit)}). ERA won't press it."
                log("page", host, "handed_over", "above the limit: didn't press “$clean”", "failed"); return@runOnUiThread
            }
            if (t.autonomy == Runner.HANDS_OFF && !pays && amt.isBlank()) press(clean, amt, auto = true) else ask = Triple(clean, amt, pays)
        }
    }

    private fun press(label: String, amounts: String, auto: Boolean) {
        web.evaluateJavascript("window.__eraAllow && window.__eraAllow()", null)
        log("page", host, "pressed", label, detail = buildMap {
            if (amounts.isNotBlank()) put("Page showed", amounts.lines().first().take(150))
            put("Approved", if (auto) "by itself (hands off, nothing to pay)" else "by you, with your fingerprint")
        })
    }

    /** Your name, e-mail, phone and city, from lines about you; only into fields that clearly ask for them. */
    private fun fillMine() {
        io.launch {
            val lines = if (era.consent.granted(Purpose.CONTEXT_WALLET)) era.context.lines().map { it.text } else emptyList()
            val v = JSONObject()
            lines.firstNotNullOfOrNull { Regex("""[\w.+-]+@[\w-]+\.[\w.]+""").find(it)?.value }?.let { v.put("email", it) }
            lines.firstNotNullOfOrNull { Regex("""(?:\+91[ -]?)?[6-9]\d{9}\b""").find(it)?.value }?.let { v.put("phone", it.takeLast(10)) }
            lines.firstNotNullOfOrNull { Regex("""(?i)(?:my name is|i am|i'm|name:)\s+(\p{Lu}\p{L}+(?:\s\p{Lu}\p{L}+){0,2})""").find(it)?.groupValues?.get(1) }?.let {
                v.put("name", it); v.put("first", it.substringBefore(' ')); if (it.contains(' ')) v.put("last", it.substringAfterLast(' '))
            }
            lines.firstNotNullOfOrNull { Regex("""(?i)(?:i live in|based in|my city is|city:)\s+(\p{Lu}\p{L}+)""").find(it)?.groupValues?.get(1) }?.let { v.put("city", it) }
            runOnUiThread {
                if (v.length() == 0) { message = "ERA doesn't know your details yet: add them in Your context."; return@runOnUiThread }
                web.evaluateJavascript("($FILL_JS)(${v})") { r ->
                    val fields = r?.trim('"').orEmpty()
                    if (fields.isBlank()) message = "No field on this page clearly asks for your details."
                    else log("form", host, "filled", fields.split(',').distinct().joinToString(", "))
                }
            }
        }
    }

    /** The number on the attached Wallet card, into the field you tapped, after a fingerprint check. Never stored. */
    private fun fillCard() {
        Reveal.openFor(this, cardId, "Fill from your Wallet", "Into the field you tapped on $host") { number, err ->
            if (number == null) { message = err ?: "Not filled."; return@openFor }
            web.evaluateJavascript("($FOCUSED_JS)(${JSONObject.quote(number)})") { r ->
                if (r?.contains("ok") == true) log("form", host, "filled", "a number from your Wallet (${TaskText.mask(number).takeLast(8)})")
                else message = "Tap the field first, then Fill from Wallet."
            }
        }
    }

    private fun done(yes: Boolean) {
        io.launch { runner.yourTurnDone(task, step, yes, if (yes) "Finished in ERA's browser" else "You left it out"); TaskEngine.kick(era) }
        finish()
    }

    @Deprecated("Back goes back a page first")
    override fun onBackPressed() { if (::web.isInitialized && web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onDestroy() { if (::web.isInitialized) { web.stopLoading(); web.destroy() }; super.onDestroy() }

    companion object {
        /** Holds a click on a final button until the person approves it. Read-only otherwise. */
        private const val GATE_JS = """(function(){ if (window.__eraGate) return; window.__eraGate = true;
var FINAL=/^(pay(\s+now)?|pay\s*(₹|rs)|place(\s+your)?\s+order|confirm(\s+(and\s+pay|booking|order|payment|cancellation|purchase))?|book(\s+now)?|buy\s+now|complete(\s+(purchase|booking|order|payment))?|submit(\s+(application|request|form|order))?|proceed\s+to\s+pay(ment)?|make\s+payment|renew(\s+now)?|cancel\s+(my\s+)?(subscription|membership|plan)|yes,?\s+cancel|checkout)\b/i;
var allowed=null;
function label(el){return ((el.innerText||el.value||el.getAttribute('aria-label')||'')+'').trim().replace(/\s+/g,' ').slice(0,60);}
function amounts(){var out=[];var t=document.body?document.body.innerText:'';var re=/(₹|rs\.?|inr)\s?[0-9][0-9,]*(\.[0-9]{1,2})?/ig;var m;while((m=re.exec(t))&&out.length<6){out.push(t.slice(Math.max(0,m.index-40),m.index+m[0].length).replace(/\s+/g,' ').trim());}return out.join('\n');}
document.addEventListener('click',function(e){var el=e.target&&e.target.closest?e.target.closest('button,input[type=submit],input[type=button],[role=button],a'):null;
if(!el)return;if(el===allowed){allowed=null;return;}var l=label(el);if(!FINAL.test(l))return;
e.preventDefault();e.stopImmediatePropagation();window.__eraPending=el;EraGate.ask(l,amounts());},true);
window.__eraAllow=function(){var el=window.__eraPending;if(!el)return;allowed=el;window.__eraPending=null;el.click();};})();"""

        /** Fills empty fields that clearly ask for a name, e-mail, phone or city. Never password, code, card or hidden fields. */
        private const val FILL_JS = """function(v){var filled=[];
function labelFor(el){var l=el.id?document.querySelector('label[for="'+el.id+'"]'):null;return l?l.innerText:'';}
function set(el,val){var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value');if(d&&d.set)d.set.call(el,val);else el.value=val;
el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}
document.querySelectorAll('input,textarea').forEach(function(el){if(el.disabled||el.readOnly||el.value)return;var type=(el.type||'').toLowerCase();
if(['password','hidden','file','checkbox','radio','submit','button','number'].indexOf(type)>=0)return;var ac=(el.autocomplete||'').toLowerCase();
if(ac.indexOf('cc-')==0||ac=='one-time-code'||ac.indexOf('password')>=0)return;
var hint=(ac+' '+(el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')+' '+labelFor(el)).toLowerCase();
if(/otp|\bpin\b|cvv|cvc|card|password|captcha|code|upi|vpa|account|ifsc|aadhaar|pan\b/.test(hint))return;var key=null;
if(/e-?mail/.test(hint))key='email';else if(/phone|mobile|\btel/.test(hint))key='phone';else if(/first.?name|given/.test(hint))key='first';
else if(/last.?name|surname|family/.test(hint))key='last';else if(/full.?name|\bname\b/.test(hint))key='name';else if(/city|town/.test(hint))key='city';
if(key&&v[key]){set(el,v[key]);filled.push(key);}});return filled.join(',');}"""

        private const val FOCUSED_JS = """function(v){var el=document.activeElement;if(!el||(el.tagName!='INPUT'&&el.tagName!='TEXTAREA'))return 'no';
var type=(el.type||'').toLowerCase();if(['password','hidden','file'].indexOf(type)>=0)return 'no';
var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value');if(d&&d.set)d.set.call(el,v);else el.value=v;
el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));return 'ok';}"""
    }
}
