package app.era.android

import app.era.brain.Seen
import app.era.brain.Weights

/**
 * What played, per app (PLAN.md §5.1 source 2): fed by the media sessions the notification listener sees. A track is
 * recorded when it changes or stops, if it was heard for at least [MIN_MS]; time paused doesn't count.
 */
class MediaTracker(private val emit: (Seen) -> Unit) {
    private class Track(val title: String, val artist: String?, val durationMs: Long, var heardMs: Long = 0, var since: Long? = null)
    private val now = HashMap<String, Track>()

    @Synchronized fun meta(app: String, title: String?, artist: String?, durationMs: Long, at: Long) {
        val t = title?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cur = now[app]
        if (cur != null && cur.title.equals(t, true) && (cur.artist ?: "").equals(artist?.trim() ?: "", true)) return
        val wasPlaying = cur?.since != null
        flush(app, at)
        now[app] = Track(t, artist?.trim()?.takeIf { it.isNotEmpty() }, durationMs, since = if (wasPlaying) at else null)
    }

    @Synchronized fun playing(app: String, at: Long) { now[app]?.let { if (it.since == null) it.since = at } }

    @Synchronized fun paused(app: String, at: Long) { now[app]?.let { t -> t.since?.let { t.heardMs += at - it }; t.since = null } }

    @Synchronized fun stopped(app: String, at: Long) { flush(app, at); now.remove(app) }

    @Synchronized fun stopAll(at: Long) = now.keys.toList().forEach { stopped(it, at) }

    private fun flush(app: String, at: Long) {
        val t = now[app] ?: return
        t.since?.let { t.heardMs += at - it; t.since = at }
        if (t.heardMs >= MIN_MS) {
            val long = t.heardMs >= LONG_MS || (t.durationMs > 0 && t.heardMs * 2 >= t.durationMs)
            emit(Seen("media", app, "listened", if (long) Weights.STAYED_LONG else Weights.STAYED_SHORT, at,
                key = "media:$app:${t.title.lowercase()}|${t.artist.orEmpty().lowercase()}", title = t.title, text = t.artist, dwellMs = t.heardMs))
        }
        t.heardMs = 0
    }

    companion object {
        const val MIN_MS = 30_000L
        const val LONG_MS = 180_000L
    }
}
