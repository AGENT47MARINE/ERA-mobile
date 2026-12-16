package app.era.android

/**
 * What a scan keeps (PLAN R10.1–R10.3, SYSTEM-DESIGN §3.8), as plain logic the tests can run: the visible text of
 * the screen, the distinct lines OCR read in the frames, the link, and from these a title and the save's text.
 * Editable and password fields are never read (Chrome's address bar is the one editable field read, for its link).
 */
object ScanText {
    /** A screen node, copied out of AccessibilityNodeInfo so the reading can be tested. */
    data class Node(val text: String? = null, val desc: String? = null, val viewId: String? = null,
                    val editable: Boolean = false, val password: Boolean = false, val children: List<Node> = emptyList())

    data class Screen(val app: String, val lines: List<String>, val url: String?)

    /** The apps the bubble may show in by default (R10.2), with the name a save records. */
    val DEFAULT_APPS = linkedMapOf("com.instagram.android" to "instagram", "com.google.android.youtube" to "youtube",
        "com.android.chrome" to "chrome")

    const val MAX_TEXT = 4000
    private const val MAX_LINES = 120

    fun appOf(pkg: String): String = DEFAULT_APPS[pkg] ?: pkg.substringAfterLast('.')

    fun appName(app: String): String = when (app) {
        "instagram" -> "Instagram"; "youtube" -> "YouTube"; "chrome" -> "Chrome"; else -> app.replaceFirstChar { it.uppercase() }
    }

    /** Buttons and tabs that say nothing about the content. */
    private val CHROME_WORDS = setOf("like", "likes", "comment", "comments", "share", "send", "save", "follow", "following", "more",
        "reels", "home", "search", "explore", "profile", "subscribe", "subscribed", "shorts", "remix", "audio", "original audio",
        "back", "close", "menu", "options", "tabs", "new tab", "reply", "view replies", "see translation", "see more", "less",
        "dislike", "download", "clip", "thanks", "library", "you", "subscriptions", "notifications", "create", "camera", "messages",
        "pause", "play", "mute", "unmute", "sponsored", "suggested for you")

    /** Reads the visible text: content first, buttons and counts dropped, each line once. */
    fun read(pkg: String, root: Node): Screen {
        val lines = LinkedHashMap<String, String>()
        var url: String? = null
        fun add(raw: String?) {
            val t = clean(raw ?: return)
            if (!worth(t)) return
            lines.putIfAbsent(t.lowercase(), t)
        }
        fun walk(n: Node, depth: Int) {
            if (depth > 60 || lines.size >= MAX_LINES) return
            if (n.password) return
            if (n.viewId?.endsWith(":id/url_bar") == true) {          // Chrome's address bar: the page's link
                url = n.text?.let { linkIn(it, true) } ?: url
                return
            }
            if (!n.editable) { add(n.text); if (n.text.isNullOrBlank()) add(n.desc) }
            n.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return Screen(appOf(pkg), lines.values.toList(), url)
    }

    /** The distinct lines read in all the frames, in the order first seen. Lines already on screen are left out. */
    fun ocrLines(frames: List<String>, onScreen: List<String> = emptyList()): List<String> {
        val seen = onScreen.map { it.lowercase() }.toMutableSet()
        val out = ArrayList<String>()
        for (f in frames) for (raw in f.lines()) {
            val t = clean(raw)
            if (!worth(t) || t.count { it.isLetter() } < 3) continue
            val k = t.lowercase()
            if (seen.any { it == k || (k.length >= 8 && it.contains(k)) }) continue
            seen += k
            out += t
        }
        return out
    }

    /** A link worth keeping from the clipboard or the address bar: Instagram, YouTube, or (from Chrome) any web page. */
    fun linkIn(text: String, anyWeb: Boolean): String? {
        val url = SaveIntake.canonicalUrl(text.trim().let { if (it.startsWith("http")) it else if (it.contains('.') && !it.contains(' ')) "https://$it" else it })
            ?: return null
        val host = url.substringAfter("://").substringBefore('/').lowercase().removePrefix("www.").removePrefix("m.")
        val known = host == "instagram.com" || host == "youtube.com" || host == "youtu.be" || host.endsWith(".instagram.com")
        return url.takeIf { known || anyWeb }
    }

    data class Result(val title: String, val text: String)

    /** The save's title and text: the screen's own words first, then what OCR read, capped. */
    /** The check sheet's line about kept media (reel pipeline design §5.1); null when nothing is kept. */
    fun mediaLine(frames: Int, soundSeconds: Int): String? = when {
        frames <= 0 && soundSeconds <= 0 -> null
        soundSeconds > 0 -> "$frames frame${if (frames == 1) "" else "s"} and $soundSeconds s of sound will be read tonight, then deleted"
        else -> "$frames frame${if (frames == 1) "" else "s"} will be read tonight, then deleted"
    }

    /** The night's reel reading, for You → Tap to scan (reel pipeline design, health counters). */
    fun reelLine(read: Int, without: Int): String = "Reels read last night: $read · read without pictures or sound: $without"

    fun compose(screen: Screen, ocr: List<String>, link: String?, frames: Int): Result {
        val caption = screen.lines.filter { it.length >= 20 }.maxByOrNull { it.length }
        val title = (caption ?: screen.lines.firstOrNull { it.length >= 6 } ?: ocr.firstOrNull { it.length >= 6 })
            ?.let { clip(it, 80) } ?: "${appName(screen.app)} scan"
        val text = buildString {
            append("Scanned in ").append(appName(screen.app))
            if (frames > 0) append(" (").append(frames).append(if (frames == 1) " frame" else " frames").append(")")
            append(".\n")
            link?.let { append(it).append('\n') }
            screen.lines.forEach { append(it).append('\n') }
            if (ocr.isNotEmpty()) { append("On screen:\n"); ocr.forEach { append(it).append('\n') } }
        }
        return Result(title, text.take(MAX_TEXT).trimEnd())
    }

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim().trim('•', '·', '|')

    private fun worth(t: String): Boolean {
        if (t.length < 2) return false
        val k = t.lowercase()
        if (k in CHROME_WORDS) return false
        if (Regex("^[\\d.,]+\\s*[kmb]?( (likes?|views?|comments?|shares?))?$").matches(k)) return false   // counts
        if (Regex("^\\d{1,2}:\\d{2}( / \\d{1,2}:\\d{2})?$").matches(k)) return false                    // a player's time
        return t.any { it.isLetter() }
    }

    private fun clip(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1).substringBeforeLast(' ').ifBlank { s.take(n - 1) } + "…"
}
