package app.era.android

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Records the sound another app is playing during a long-press scan (reel pipeline design §5.1, §7). Playback capture
 * only (AudioPlaybackCaptureConfiguration, matched to the scanned app's uid); the microphone is never a source. Samples stay
 * in memory and are handed to the scan; nothing is written to disk or logged. Runs as a media-projection foreground service,
 * as Android requires, with its notification showing while it records.
 */
class SoundCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        val pkg = intent?.getStringExtra(EXTRA_PKG)
        startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (code != Activity.RESULT_OK || data == null || pkg == null) { stopSelf(); return START_NOT_STICKY }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { mpm.getMediaProjection(code, data) }.getOrNull()
        if (projection == null) { stopSelf(); return START_NOT_STICKY }
        projection.registerCallback(object : MediaProjection.Callback() { override fun onStop() { Recorder.stop() } }, null)
        val uid = runCatching { packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull()
        if (uid == null || !Recorder.start(projection, uid)) { projection.stop(); stopSelf(); return START_NOT_STICKY }
        current = this
        // the scan starts only now that sound is being recorded; with no scan service there is nothing to record for
        val scan = ScanService.instance
        if (scan == null) Recorder.stop() else scan.startWithSound(pkg)
        // never longer than a scan, whatever happens to the scan service
        android.os.Handler(mainLooper).postDelayed({ Recorder.stop() }, ScanService.MAX_MS + 10_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() { if (current === this) current = null; Recorder.stop(); super.onDestroy() }

    private fun note(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Scan sound", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.presence_audio_online).setContentTitle("ERA is recording this reel's sound")
            .setContentText("Only the app's sound, never the microphone. Tap the bubble to stop.").setOngoing(true).build()
    }

    /** One recording at a time; samples kept in memory, at most [ScanService.MAX_MS] of them. */
    object Recorder {
        private var record: AudioRecord? = null
        private var projection: MediaProjection? = null
        private var thread: Thread? = null
        private val pcm = ByteArrayOutputStream()
        @Volatile private var running = false

        @Synchronized fun start(p: MediaProjection, uid: Int): Boolean {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUid(uid)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val r = runCatching {
                @Suppress("MissingPermission")
                AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt)
                    .setBufferSizeInBytes(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4).build()
            }.getOrNull() ?: return false
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
            record?.release(); projection?.stop()          // an old recording that was never stopped
            pcm.reset(); record = r; projection = p; running = true
            r.startRecording()
            val max = (RATE * 2L * ScanService.MAX_MS / 1000).toInt()
            thread = Thread({
                val buf = ByteArray(4096)
                while (running) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) break
                    synchronized(pcm) { if (pcm.size() < max) pcm.write(buf, 0, minOf(n, max - pcm.size())) }
                    if (pcm.size() >= max) break
                }
            }, "era-scan-sound").apply { start() }
            return true
        }

        /** Stops and returns what was recorded (null if nothing was); the projection and its notification end too. */
        fun stop(): ShortArray? {
            val (r, p, t) = synchronized(this) { val x = Triple(record, projection, thread); record = null; projection = null; thread = null; running = false; x }
            runCatching { r?.stop() }
            t?.join(1000)
            runCatching { r?.release() }
            runCatching { p?.stop() }
            current?.let { it.stopForeground(STOP_FOREGROUND_REMOVE); it.stopSelf() }
            val bytes = synchronized(pcm) { pcm.toByteArray().also { pcm.reset() } }
            if (r == null || bytes.isEmpty()) return null
            return ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        }
    }

    companion object {
        const val RATE = 16_000
        private const val CHANNEL = "scan_sound"
        private const val NOTE_ID = 4711
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_PKG = "pkg"
        @Volatile private var current: SoundCaptureService? = null

        fun start(c: Context, code: Int, data: Intent, pkg: String) {
            c.startForegroundService(Intent(c, SoundCaptureService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data).putExtra(EXTRA_PKG, pkg))
        }
    }
}
