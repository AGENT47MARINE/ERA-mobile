package app.era.m0

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * M0 probe for the watching layer (PLAN.md §5, SYSTEM-DESIGN.md §3.2). Answers:
 *  - how much text Instagram and Chrome expose to accessibility (per settled screen),
 *  - how long a tree walk takes,
 *  - whether takeScreenshot works there (or hits secure windows / rate limits),
 *  - how long OCR of a real screen takes and how much it reads,
 *  - what it all costs in CPU time and battery.
 *
 * By default it logs counts and timings only. "Record text samples" (off by default) also writes
 * up to 2,000 characters of screen text per settled screen to samples.jsonl, for designing the
 * Instagram and Chrome adapters. Screenshots are never saved.
 */
class ProbeA11yService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val ocr by lazy { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()) }

    private var rawEvents = 0
    private var settles = 0
    private var shotsToday = 0
    private var lastShotAt = 0L
    private var lastWindowClass: String? = null

    private val settle = Runnable { onSettled() }

    private val batteryTick = object : Runnable {
        override fun run() {
            logBattery("tick")
            handler.postDelayed(this, 10 * 60_000L)
        }
    }

    private val systemEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = logBattery(i.action ?: "?")
    }

    override fun onServiceConnected() {
        Results.append(this, "a11y.jsonl", JSONObject().put("ev", "connected"))
        registerReceiver(systemEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        })
        handler.post(batteryTick)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        rawEvents++
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastWindowClass = e.className?.toString() // activity/fragment class, not content
        }
        // Settler: only act once the screen has been quiet for 500 ms
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, 500)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(systemEvents) }
        Results.append(this, "a11y.jsonl", JSONObject().put("ev", "destroyed"))
        super.onDestroy()
    }

    private class Walk {
        var nodes = 0
        var chars = 0
        var hashtags = 0
        var handles = 0
        var withId = 0
        var maxDepth = 0
        var truncated = false
        var hasUrlBar = false
        val sample = StringBuilder()
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, s: Walk, sampling: Boolean) {
        if (s.nodes >= 600 || depth > 30) { s.truncated = true; return }
        s.nodes++
        if (depth > s.maxDepth) s.maxDepth = depth
        val id = n.viewIdResourceName
        if (id != null) {
            s.withId++
            if (id == "com.android.chrome:id/url_bar") s.hasUrlBar = true
        }
        if (n.isPassword) return
        for (x in listOf(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty())) {
            if (x.isBlank()) continue
            s.chars += x.length
            s.hashtags += HASHTAG.findAll(x).count()
            s.handles += HANDLE.findAll(x).count()
            if (sampling && s.sample.length < 2000) s.sample.append(x.take(200)).append(" | ")
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, depth + 1, s, sampling)
        }
    }

    private fun onSettled() {
        val root = rootInActiveWindow ?: return
        settles++
        val sampling = Results.prefs(this).getBoolean("sample", false)
        val t0 = SystemClock.elapsedRealtimeNanos()
        val w = Walk()
        walk(root, 0, w, sampling)
        val walkMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6

        val o = JSONObject()
            .put("ev", "settle")
            .put("pkg", root.packageName?.toString())
            .put("window", lastWindowClass)
            .put("raw_events", rawEvents)
            .put("nodes", w.nodes).put("text_chars", w.chars)
            .put("hashtags", w.hashtags).put("handles", w.handles)
            .put("ids", w.withId).put("depth", w.maxDepth).put("truncated", w.truncated)
            .put("url_bar", w.hasUrlBar)
            .put("walk_ms", walkMs)
        rawEvents = 0

        if (sampling && w.sample.isNotEmpty()) {
            Results.append(this, "samples.jsonl", JSONObject()
                .put("pkg", root.packageName?.toString()).put("window", lastWindowClass)
                .put("text", w.sample.toString()))
        }

        // Screenshot + OCR when the tree is thin (the real rule), and on every 5th screen anyway
        // so we can compare tree text with OCR text on rich screens too.
        val now = SystemClock.elapsedRealtime()
        val wantShot = w.chars < 40 || settles % 5 == 0
        if (wantShot && now - lastShotAt > 2_000 && shotsToday < 600) {
            lastShotAt = now
            shotsToday++
            o.put("shot_reason", if (w.chars < 40) "thin" else "sample")
            screenshotAndOcr(o)
        } else {
            Results.append(this, "a11y.jsonl", o)
        }
    }

    private fun screenshotAndOcr(o: JSONObject) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                hw?.recycle()
                r.hardwareBuffer.close()
                o.put("shot", "ok").put("shot_ms", (SystemClock.elapsedRealtimeNanos() - t0) / 1e6)
                if (bmp == null) { Results.append(this@ProbeA11yService, "a11y.jsonl", o); return }
                o.put("shot_w", bmp.width).put("shot_h", bmp.height)
                val t1 = SystemClock.elapsedRealtimeNanos()
                ocr.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { t ->
                        o.put("ocr_ms", (SystemClock.elapsedRealtimeNanos() - t1) / 1e6)
                            .put("ocr_chars", t.text.length)
                            .put("ocr_devanagari", t.text.count { it in 'ऀ'..'ॿ' })
                    }
                    .addOnFailureListener { o.put("ocr", "fail:${it.javaClass.simpleName}") }
                    .addOnCompleteListener {
                        bmp.recycle()
                        Results.append(this@ProbeA11yService, "a11y.jsonl", o)
                    }
            }

            override fun onFailure(code: Int) {
                o.put("shot", shotError(code))
                Results.append(this@ProbeA11yService, "a11y.jsonl", o)
            }
        })
    }

    private fun logBattery(tag: String) {
        val bm = getSystemService(BatteryManager::class.java)
        Results.append(this, "battery.jsonl", JSONObject()
            .put("tag", tag)
            .put("pct", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", bm.isCharging)
            .put("cpu_ms", Process.getElapsedCpuTime())
            .put("uptime_ms", SystemClock.elapsedRealtime())
            .put("settles", settles).put("shots", shotsToday))
    }

    companion object {
        private val HASHTAG = Regex("#[\\p{L}\\p{N}_]+")
        private val HANDLE = Regex("@[A-Za-z0-9_.]+")

        fun shotError(code: Int) = when (code) {
            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "err_internal"
            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "err_no_access"
            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "err_rate_limited"
            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "err_invalid_display"
            ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "err_invalid_window"
            ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "err_secure_window"
            else -> "err_$code"
        }
    }
}
