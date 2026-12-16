package app.era.android

import app.era.brain.Seen
import app.era.brain.Weights

/**
 * Topics and handles from allow-listed apps' notifications (PLAN.md §5.1 source 3). Messaging apps, message-style and
 * call notifications, and anything with a one-time code leave no trace. Only #tags and @handles are kept, never the text.
 */
object NotificationTopics {
    // Chrome is left out: its notifications are mostly web push, which includes web mail and chat (final review #4b)
    val ALLOW = setOf("com.instagram.android", "com.google.android.youtube", "com.google.android.apps.youtube.music",
        "com.spotify.music", "com.jio.media.jiobeats", "com.gaana", "com.bsbportal.music", "com.apple.android.music")
    /** Messaging apps: never read, and their media sessions (voice notes) are never recorded. */
    val MESSAGING = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.google.android.apps.messaging",
        "com.samsung.android.messaging", "com.facebook.orca", "com.discord", "com.Slack", "com.microsoft.teams", "com.snapchat.android",
        "jp.naver.line.android", "com.viber.voip", "com.truecaller", "com.google.android.gm", "com.microsoft.office.outlook")
    private val DENY_CATEGORIES = setOf("msg", "call", "email")
    private val CODE = Regex("""(?i)(otp|code|verif|passcode|pin)\D{0,40}\b\d{4,8}\b|\b\d{4,8}\b\D{0,40}(otp|code|verif|passcode)""")
    private val TAG = Regex("""#([\p{L}\p{N}_]{2,30})""")
    private val HANDLE = Regex("""(?<![\w.])@[A-Za-z0-9_.]{2,30}""")

    /** [conversation]: the notification belongs to a conversation (it has a shortcut), as direct messages do. */
    fun read(pkg: String, category: String?, messaging: Boolean, title: String?, text: String?, now: Long, conversation: Boolean = false): Seen? {
        if (pkg !in ALLOW || pkg in MESSAGING || messaging || conversation || category in DENY_CATEGORIES) return null
        val all = listOfNotNull(title, text).joinToString(" ")
        if (CODE.containsMatchIn(all)) return null
        val topics = TAG.findAll(all).map { it.groupValues[1].lowercase() }.distinct().take(5).toList()
        val handles = HANDLE.findAll(all).map { it.value.trimEnd('.') }.distinct().take(5).toList()
        if (topics.isEmpty() && handles.isEmpty()) return null
        return Seen("notification", pkg, "notified", Weights.STAYED_SHORT, now, topics = topics, handles = handles)
    }
}
