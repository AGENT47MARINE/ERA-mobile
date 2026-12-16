package app.era.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.era.consent.Purpose
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import kotlin.math.abs

/**
 * Tap to scan (PLAN R10.1–R10.3, SYSTEM-DESIGN §3.8). The only accessibility service ERA has, and it does three
 * things: shows a small bubble while an app on your list is in front, and when you tap it, reads that screen's visible
 * text and takes a screenshot every [EVERY_MS] for up to [MAX_MS] (tap again to stop). Each frame is read by OCR on the
 * phone and dropped at once. Nothing is read or captured without a tap; with the Scan purpose off it switches itself off.
 */
class ScanService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private var bubble: ScanChip? = null
    private var front: String? = null

    // the scan in progress
    private var scanning = false
    private var scanPkg: String? = null
    private var screen: ScanText.Screen? = null
    private val frames = ArrayList<String>()
    // frames that may be kept for the night: (hash, JPEG, did the OCR text change), in memory only, at most MAX_KEEP_CANDIDATES
    private val candidates = ArrayList<Triple<Long, ByteArray, Boolean>>()
    private var lastOcr = ""
    private var pendingOcr = 0
    private var started = 0L
    private var note: String? = null

    override fun onServiceConnected() {
        if (!allowed()) { disableSelf(); return }
        instance = this
        refreshApps()
    }

    /** Events come from the apps on your list only (R10.2); nothing is heard from any other app. */
    fun refreshApps() {
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            packageNames = apps(this@ScanService).toTypedArray()
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 500
        }
    }

    /** No event from a listed app for a while: you have left it (or it is still), so the bubble goes until the next one. */
    private val quiet = Runnable { if (!scanning) hideBubble() }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!allowed()) { hideBubble(); disableSelf(); return }
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in apps(this)) return
        front = pkg                         // only the package name is looked at; no screen is read until you tap
        showBubble()
        main.removeCallbacks(quiet)
        main.postDelayed(quiet, QUIET_MS)
    }

    override fun onInterrupt() {}

    override fun onDestroy() { if (instance === this) instance = null; SoundCaptureService.Recorder.stop(); hideBubble(); scope.cancel(); super.onDestroy() }

    /** Scan is on only while its purpose is granted (and ERA is set up). */
    private fun allowed() = era.setupDone && era.consent.granted(Purpose.SCAN)

    // -- the bubble ---------------------------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun showBubble() {
        if (bubble != null) return
        val size = (52 * resources.displayMetrics.density).toInt()      // 46 dp chip + 4 dp pink offset shadow
        val v = ScanChip(this).apply { contentDescription = "Scan with ERA" }
        val prefs = prefs(this)
        val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("scan_x", resources.displayMetrics.widthPixels - size - 24)
            y = prefs.getInt("scan_y", resources.displayMetrics.heightPixels / 3)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var downAt = 0L
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; downAt = e.eventTime }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) + abs(dy) > 12) moved = true
                    if (moved) { lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt(); runCatching { wm.updateViewLayout(v, lp) } }
                }
                MotionEvent.ACTION_UP -> when {
                    moved -> prefs.edit().putInt("scan_x", lp.x).putInt("scan_y", lp.y).apply()
                    e.eventTime - downAt >= LONG_PRESS_MS && !scanning -> longPress()
                    else -> tap()
                }
            }
            true
        }
        runCatching { wm.addView(v, lp); bubble = v }
    }

    private fun hideBubble() { bubble?.let { runCatching { wm.removeView(it) } }; bubble = null }

    @SuppressLint("SetTextI18n")
    private fun setBubble(label: String, color: String) {
        bubble?.let { it.label = label; it.recording = color == REC; it.invalidate() }
    }

    // -- a scan -------------------------------------------------------------------------------------------------------

    private fun tap() { if (scanning) finish(null) else start() }

    private var withSound = false

    /** Scan with sound (reel pipeline design §5.1): Android's prompt first; the scan starts only after Allow ([startWithSound]). */
    private fun longPress() {
        val pkg = front?.takeIf { it in apps(this) } ?: return
        val ok = era.consent.granted(Purpose.SCAN_SOUND) && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!ok) { android.widget.Toast.makeText(this, "Turn on Scan sound in ERA", android.widget.Toast.LENGTH_SHORT).show(); return }
        startActivity(Intent(this, SoundGrantActivity::class.java).putExtra(SoundGrantActivity.EXTRA_PKG, pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    /** Called after you allow recording: the 20 s clock, the frames and the sound start now. */
    fun startWithSound(pkg: String) {
        main.post {
            if (scanning) return@post
            front = pkg
            withSound = true
            start()
            // the prompt may have paused the reel: if the picture hasn't changed after 3 s, ask for play
            main.postDelayed({ if (scanning && withSound && synchronized(frames) { candidates.map { it.first }.distinct().size <= 1 }) setBubble("▶", REC) }, PLAY_HINT_MS)
        }
    }

    private fun start() {
        val pkg = front?.takeIf { it in apps(this) } ?: return
        scanning = true; scanPkg = pkg; frames.clear(); pendingOcr = 0; note = null
        synchronized(frames) { candidates.clear(); lastOcr = "" }
        started = System.currentTimeMillis()
        screen = runCatching { rootInActiveWindow?.let { ScanText.read(pkg, copy(it, 0)) } }.getOrNull() ?: ScanText.Screen(ScanText.appOf(pkg), emptyList(), null)
        setBubble("●", REC)
        shoot()
    }

    /** One frame now and the next one [EVERY_MS] later, until a second tap, the limit, or a change of app. */
    private fun shoot() {
        if (!scanning) return
        if (System.currentTimeMillis() - started >= MAX_MS) { finish(null); return }
        takeScreenshot(Display.DEFAULT_DISPLAY, Executor { it.run() }, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                hw?.recycle(); result.hardwareBuffer.close()
                if (bmp != null) ocr(bmp)
                main.post { if (scanning) { setBubble((frames.size + pendingOcr).toString(), REC); main.postDelayed({ shoot() }, EVERY_MS) } }
            }
            override fun onFailure(errorCode: Int) {
                main.post {
                    if (errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) finish("This screen is marked secure, so it can't be captured")
                    else if (scanning) main.postDelayed({ shoot() }, EVERY_MS)   // too soon or busy: try again
                }
            }
        })
    }

    private fun ocr(bmp: Bitmap) {
        synchronized(frames) { pendingOcr++ }
        scope.launch {
            val text = runCatching { DocText.ocr(InputImage.fromBitmap(bmp, 0)) }.getOrDefault("")
            val small = runCatching { FramePick.shrink(bmp) }.getOrNull()   // a small copy may be kept for the night (sealed on Save)
            bmp.recycle()                                         // the full picture is gone
            synchronized(frames) {
                pendingOcr--; if (text.isNotBlank()) frames += text
                if (small != null && candidates.size < MAX_KEEP_CANDIDATES) { candidates += Triple(small.first, small.second, text != lastOcr); lastOcr = text }
            }
            main.post { if (!scanning && waitingToShow) show() }
        }
    }

    private var waitingToShow = false
    private var sound: ByteArray? = null
    private var soundSeconds = 0.0

    private fun finish(why: String?) {
        if (!scanning) return
        scanning = false
        note = why
        if (withSound) {
            withSound = false
            val pcm = SoundCaptureService.Recorder.stop()
            if (pcm == null || Wav.silent(pcm)) { sound = null; soundSeconds = 0.0; if (note == null) note = NO_SOUND }
            else { sound = Wav.encode(pcm, SoundCaptureService.RATE); soundSeconds = pcm.size.toDouble() / SoundCaptureService.RATE }
        } else { sound = null; soundSeconds = 0.0 }
        setBubble("…", IDLE)
        waitingToShow = true
        if (synchronized(frames) { pendingOcr } == 0) show()
        main.postDelayed({ if (waitingToShow) show() }, 4000)     // never wait on OCR for long
        main.postDelayed(quiet, QUIET_MS)
    }

    /** Hands the scan to ERA's sheet, where you check it and choose Save or Discard. */
    private fun show() {
        if (!waitingToShow) return
        waitingToShow = false
        setBubble("ERA", IDLE)
        val s = screen ?: return
        val got = synchronized(frames) { frames.toList() }
        val keep = synchronized(frames) {
            FramePick.pick(candidates.map { it.first }, candidates.map { it.third }).map { candidates[it].second }.also { candidates.clear() }
        }
        ScanSession.pending = ScanSession.Pending(s, ScanText.ocrLines(got, s.lines), got.size, note, System.currentTimeMillis(), keep, sound, soundSeconds)
        sound = null; soundSeconds = 0.0
        startActivity(Intent(this, ScanSheetActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
    }

    /** Copies the screen's nodes (text, description, id, and whether editable or a password field) and recycles nothing it doesn't own. */
    private fun copy(n: AccessibilityNodeInfo, depth: Int): ScanText.Node {
        val kids = if (depth > 60) emptyList() else (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.let { c -> copy(c, depth + 1) } }
        return ScanText.Node(n.text?.toString(), n.contentDescription?.toString(), n.viewIdResourceName, n.isEditable, n.isPassword, kids)
    }

    companion object {
        const val EVERY_MS = 1500L
        const val MAX_MS = 20_000L
        private const val REC = "rec"
        private const val IDLE = "idle"
        const val QUIET_MS = 4_000L
        const val MAX_KEEP_CANDIDATES = 14
        const val LONG_PRESS_MS = 500L
        const val PLAY_HINT_MS = 3_000L
        const val NO_SOUND = "No sound: this app doesn't allow its sound to be recorded"

        @Volatile var instance: ScanService? = null

        fun prefs(c: Context) = c.getSharedPreferences("era", Context.MODE_PRIVATE)

        /** The apps the bubble shows in (R10.2): your list, or Instagram, YouTube and Chrome. */
        fun apps(c: Context): Set<String> = prefs(c).getStringSet("scan_apps", null) ?: ScanText.DEFAULT_APPS.keys

        fun setApps(c: Context, pkgs: Set<String>) { prefs(c).edit().putStringSet("scan_apps", pkgs).apply(); instance?.refreshApps() }

        /** True when Android has the service switched on in Accessibility settings. */
        fun enabled(c: Context): Boolean {
            val on = android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return on.split(':').any { it.equals("${c.packageName}/${ScanService::class.java.name}", true) }
        }
    }
}

/** The scan waiting on ERA's sheet (memory only; gone when ERA's process ends). */
object ScanSession {
    /** [keep]: JPEG frames to seal on Save; [sound]: WAV of the reel's sound (a long-press scan). Memory only, never logged. */
    class Pending(val screen: ScanText.Screen, val ocr: List<String>, val frames: Int, val note: String?, val at: Long,
                  val keep: List<ByteArray> = emptyList(), val sound: ByteArray? = null, val soundSeconds: Double = 0.0)
    @Volatile var pending: Pending? = null
}


/**
 * The scan chip (docs/DESIGN-SYSTEM.md · Components): a black square with its bottom-right corner cut, a pink offset
 * shadow, a scan mark and "ERA" in Bungee. While recording the square turns pink and shows the frame count.
 */
@SuppressLint("ViewConstructor")
class ScanChip(context: android.content.Context) : android.view.View(context) {
    var label = "ERA"
    var recording = false
    private val d = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val bungee = runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, R.font.bungee) }.getOrNull()

    override fun onDraw(canvas: android.graphics.Canvas) {
        val s = 46 * d; val o = 4 * d; val cut = s * 0.22f
        fun chip(dx: Float, dy: Float) = android.graphics.Path().apply {
            moveTo(dx, dy); lineTo(dx + s, dy); lineTo(dx + s, dy + s - cut); lineTo(dx + s - cut, dy + s); lineTo(dx, dy + s); close()
        }
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (recording) Color.parseColor("#0E0E0E") else Color.parseColor("#FF7A9C")
        canvas.drawPath(chip(o, o), paint)
        paint.color = if (recording) Color.parseColor("#FF7A9C") else Color.parseColor("#0E0E0E")
        canvas.drawPath(chip(0f, 0f), paint)
        paint.color = Color.WHITE
        paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 2 * d
        val m = 11 * d; val l = 6 * d; val top = 8 * d; val bot = 25 * d
        // corner marks of the scan icon
        canvas.drawLines(floatArrayOf(m, top, m + l, top, m, top, m, top + l, s - m, top, s - m - l, top, s - m, top, s - m, top + l,
            m, bot, m + l, bot, m, bot, m, bot - l, s - m, bot, s - m - l, bot, s - m, bot, s - m, bot - l), paint)
        paint.style = android.graphics.Paint.Style.FILL
        paint.typeface = bungee; paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.textSize = (if (label.length > 3) 8f else 10f) * d
        canvas.drawText(label, s / 2, 38 * d, paint)
    }
}
