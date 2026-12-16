package app.era.android

import android.app.Notification
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.Executors

/**
 * ERA's notification listener (PLAN.md §5.1 sources 2 and 3). It gives ERA the media sessions (what plays, for how long)
 * and the allow-listed apps' notification topics. Every record goes through [Watch.writer], which checks consent and
 * pause each time. Nothing is posted, dismissed or acted on.
 */
class EraListener : NotificationListenerService() {
    private val io = Executors.newSingleThreadExecutor()
    private val tracker = MediaTracker { s -> io.execute { runCatching { Watch.writer(application as EraApp).write(s) } } }
    private val callbacks = HashMap<android.media.session.MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var sessions: MediaSessionManager? = null
    private val onSessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> attach(list.orEmpty()) }

    private val app get() = application as EraApp
    private fun now() = System.currentTimeMillis()

    override fun onListenerConnected() {
        val m = getSystemService(MediaSessionManager::class.java) ?: return
        sessions = m
        val me = ComponentName(this, EraListener::class.java)
        runCatching { m.addOnActiveSessionsChangedListener(onSessions, me); attach(m.getActiveSessions(me)) }
    }

    override fun onListenerDisconnected() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(onSessions) }
        callbacks.values.forEach { (c, cb) -> c.unregisterCallback(cb) }; callbacks.clear()
        tracker.stopAll(now())
    }

    override fun onDestroy() { onListenerDisconnected(); io.shutdown(); super.onDestroy() }

    private fun attach(list: List<MediaController>) {
        val live = list.map { it.sessionToken }.toSet()
        callbacks.keys.filter { it !in live }.forEach { t -> callbacks.remove(t)?.let { (c, cb) -> c.unregisterCallback(cb); tracker.stopped(c.packageName, now()) } }
        for (c in list) {
            if (c.sessionToken in callbacks || c.packageName == packageName || c.packageName in NotificationTopics.MESSAGING) continue
            val pkg = c.packageName
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(md: MediaMetadata?) = meta(pkg, md)
                override fun onPlaybackStateChanged(st: PlaybackState?) = state(pkg, st)
                override fun onSessionDestroyed() = tracker.stopped(pkg, now())
            }
            c.registerCallback(cb)
            callbacks[c.sessionToken] = c to cb
            meta(pkg, c.metadata); state(pkg, c.playbackState)
        }
    }

    private fun meta(pkg: String, md: MediaMetadata?) {
        if (md == null || !Watch.allowed(app, "media")) return
        tracker.meta(pkg, md.getString(MediaMetadata.METADATA_KEY_TITLE),
            md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            md.getLong(MediaMetadata.METADATA_KEY_DURATION), now())
    }

    private fun state(pkg: String, st: PlaybackState?) = when (st?.state) {
        PlaybackState.STATE_PLAYING -> tracker.playing(pkg, now())
        PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE, PlaybackState.STATE_ERROR -> tracker.stopped(pkg, now())
        null -> Unit
        else -> tracker.paused(pkg, now())
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName !in NotificationTopics.ALLOW || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (!Watch.allowed(app, "notification")) return
        val x = n.extras
        val messaging = x.getString(Notification.EXTRA_TEMPLATE).orEmpty().contains("Messaging") || x.containsKey(Notification.EXTRA_MESSAGES)
        val text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        val channel = n.channelId.orEmpty().lowercase()
        val seen = NotificationTopics.read(sbn.packageName, n.category, messaging, x.getCharSequence(Notification.EXTRA_TITLE)?.toString(), text, sbn.postTime,
            conversation = n.shortcutId != null || listOf("direct", "message", "chat", "dm").any { it in channel })
            ?: return
        io.execute { runCatching { Watch.writer(app).write(seen) } }
    }
}
