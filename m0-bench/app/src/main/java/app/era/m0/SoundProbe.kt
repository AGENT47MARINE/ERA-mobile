package app.era.m0

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import org.json.JSONObject

/**
 * M0 reel check 1 (reel pipeline design §8): can another app's sound be recorded by playback capture? Records 10 s
 * from the chosen package (Instagram by default) and writes only counts to sound.jsonl: bytes, peak, silent. Never the
 * microphone; the samples are dropped at once.
 */
class SoundProbe : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("probe", "M0 sound probe", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "probe").setSmallIcon(android.R.drawable.presence_audio_online)
            .setContentTitle("M0: recording the app's sound for 10 s").build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val code = intent?.getIntExtra("code", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra("data")
        val pkg = intent?.getStringExtra("pkg") ?: PKG
        if (code != Activity.RESULT_OK || data == null) { report(pkg, JSONObject().put("error", "not_allowed")); return START_NOT_STICKY }
        Thread({ report(pkg, record(code, data, pkg)) }, "m0-sound").start()
        return START_NOT_STICKY
    }

    private fun record(code: Int, data: Intent, pkg: String): JSONObject {
        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: return JSONObject().put("error", "no_projection")
        projection.registerCallback(object : MediaProjection.Callback() {}, null)
        return try {
            val uid = packageManager.getApplicationInfo(pkg, 0).uid
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUid(uid)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            @Suppress("MissingPermission")
            val r = AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt).setBufferSizeInBytes(64 * 1024).build()
            r.startRecording()
            val buf = ShortArray(4096); var total = 0L; var peak = 0
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end) {
                val n = r.read(buf, 0, buf.size); if (n <= 0) break
                total += n * 2L; for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i].toInt()))
            }
            r.stop(); r.release()
            JSONObject().put("bytes", total).put("peak", peak).put("silent", peak < 64)
        } catch (e: Exception) {
            JSONObject().put("error", e.javaClass.simpleName)
        } finally { projection.stop() }
    }

    private fun report(pkg: String, o: JSONObject) {
        o.put("pkg", pkg).put("ts", System.currentTimeMillis())
        Results.append(this, "sound.jsonl", o)
        onResult?.invoke(o.toString())
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    companion object {
        const val PKG = "com.instagram.android"
        const val REQUEST = 7301
        @Volatile var onResult: ((String) -> Unit)? = null

        fun ask(a: Activity) {
            if (a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST); return
            }
            @Suppress("DEPRECATION")
            a.startActivityForResult(a.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), REQUEST)
        }

        fun result(a: Activity, code: Int, data: Intent?, pkg: String = PKG) {
            a.startForegroundService(Intent(a, SoundProbe::class.java).putExtra("code", code).putExtra("data", data).putExtra("pkg", pkg))
        }
    }
}
