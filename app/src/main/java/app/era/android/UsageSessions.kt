package app.era.android

import java.time.Instant
import java.time.ZoneId

/**
 * App sessions from Android's usage events (PLAN.md §5.1 source 4), for timing and time-of-day profiles. A session
 * with no pause is closed by the next app or after [MAX_SESSION_MS]; sessions are split at midnight; blips are dropped.
 */
object UsageSessions {
    const val RESUMED = 1   // UsageEvents.Event.ACTIVITY_RESUMED
    const val PAUSED = 2    // UsageEvents.Event.ACTIVITY_PAUSED
    const val MAX_SESSION_MS = 3 * 3_600_000L
    const val MIN_SESSION_MS = 5_000L

    data class Ev(val pkg: String, val type: Int, val ts: Long)
    data class Session(val pkg: String, val start: Long, val end: Long)
    /** [openSince]: a session still running at [now]; read again from there next time. */
    data class Result(val sessions: List<Session>, val openSince: Long?)

    fun fold(events: List<Ev>, now: Long, zone: ZoneId): Result {
        val out = ArrayList<Session>()
        var open: Pair<String, Long>? = null
        fun close(end: Long) {
            val (p, s) = open ?: return
            open = null
            val e = minOf(end, s + MAX_SESSION_MS)
            if (e - s >= MIN_SESSION_MS) out += split(p, s, e, zone)
        }
        for (e in events.sortedBy { it.ts }) when (e.type) {
            RESUMED -> if (open?.first != e.pkg) { close(e.ts); open = e.pkg to e.ts }
            PAUSED -> if (open?.first == e.pkg) close(e.ts)
        }
        val still = open
        if (still != null && now - still.second >= MAX_SESSION_MS) close(now)
        return Result(out, open?.second)
    }

    private fun split(pkg: String, start: Long, end: Long, zone: ZoneId): List<Session> {
        val parts = ArrayList<Session>()
        var s = start
        while (true) {
            val midnight = Instant.ofEpochMilli(s).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            if (end <= midnight) { parts += Session(pkg, s, end); return parts }
            parts += Session(pkg, s, midnight); s = midnight
        }
    }
}
