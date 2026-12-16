package app.era.trees

import java.security.MessageDigest

/**
 * The word rules the tree engine shares with the laptop (`context/tree.py`, `tastemap._content_words`): which words
 * are specific, which names and numbers a sentence states, and the small clean-ups a model's sentence gets.
 */
object TreeText {
    private val FILLER = """
about above after again against also always among another around away back because been before being below best
better between beyond both bring brings came come comes could daily does doing done down during each early either
else enough even ever every everyone everything first from full gets give given gives going good great have having
here high however into just keep know known last late later latest least less life like likely little live long
look looks made main make makes making many more most much must near need needs never news next night only open
other others over part past people place plan plans post posts read real really reel reels right said same says
second seen should show shows side since some something soon start still story such take takes than that their
them then there these they thing things think third this those though three through time times today together
told took top towards under until update updates upon used using very video videos want ways week weeks well
were what when where which while whole will with within without work world would year years your youtube
instagram twitter tiktok linkedin facebook india indian indians city country
""".trim().split(Regex("\\s+")).toSet()

    private val GENERIC = setOf("ai", "api", "ui", "ux", "mvp", "faq", "ok", "pdf", "url", "i", "id", "it", "tv", "us", "uk", "eu", "ceo", "cto")
    private val WORD = Regex("[A-Za-z][A-Za-z0-9+#&'-]*")

    /** {normalised word: as written} for a text's specific words: 4+ letters and not everyday filler, or an acronym. */
    fun words(text: String?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in WORD.findAll(text.orEmpty())) {
            val w = m.value.trim('\'', '-')
            val lw = w.lowercase()
            if (lw in FILLER || !(lw.length >= 4 || (w.length >= 2 && w.all { !it.isLetter() || it.isUpperCase() }))) continue
            out.putIfAbsent(stem(lw), w)
        }
        return out
    }

    /** One key for a word and its plural (the laptop drops a final s; the phone also folds "beaches", "cities"). */
    fun stem(lw: String): String = when {
        lw.length > 5 && lw.endsWith("ies") -> lw.dropLast(3) + "y"
        lw.length > 5 && (lw.endsWith("ches") || lw.endsWith("shes") || lw.endsWith("sses") || lw.endsWith("xes")) -> lw.dropLast(2)
        lw.length > 4 && lw.endsWith("s") && !lw.endsWith("ss") -> lw.dropLast(1)
        else -> lw
    }

    fun keys(text: String?): Set<String> = words(text).keys

    /** The most specific word two texts both use ("" when none): the longest shared one, as the first writes it. */
    fun sharedTopic(a: String, b: String): String {
        val wa = words(a); val wb = words(b)
        return wa.filterKeys { it in wb }.values.maxWithOrNull(compareBy<String>({ it.length }, { it })) ?: ""
    }

    fun clip(s: Any?, n: Int): String {
        val t = s?.toString().orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (t.length <= n) t else t.take(n - 1).trimEnd() + "…"
    }

    fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** What makes two dots the same link: the address without its query, fragment, scheme or trailing slash. */
    fun uidUrl(url: String): String {
        val u = url.trim().lowercase().replace(Regex("[?#].*$"), "").replace(Regex("^https?://(www\\.|m\\.)?"), "").trimEnd('/')
        return "url:" + sha1(u).take(16)
    }

    private val NUMBER = Regex("[$€£₹]?\\d[\\d,.]*\\d%?|\\d%|[$€£₹]\\d")
    private val SENT = Regex("(?<=[.!?:;])\\s+|\\n+")
    private val TOKEN = Regex("[A-Za-z][A-Za-z0-9+#&'’-]*")

    /** The names and numbers a sentence states (lower case): numbers of two or more digits, words in capitals, and
     *  capitalised words that don't start a sentence. */
    fun specifics(text: String?): Set<String> {
        val out = HashSet<String>()
        val t = text.orEmpty()
        NUMBER.findAll(t).forEach { out += it.value.trim('.', ',').lowercase() }
        for (sent in t.split(SENT)) {
            TOKEN.findAll(sent).map { it.value }.forEachIndexed { k, raw ->
                val w = raw.trim('\'', '’', '-')
                val lw = w.lowercase()
                if (lw in GENERIC || w.length < 2) return@forEachIndexed
                val caps = w.all { !it.isLetter() || it.isUpperCase() } && w.any { it.isLetter() }
                if (caps || (k > 0 && w[0].isUpperCase()) || w.any { it.isDigit() }) out += lw
            }
        }
        return out
    }

    fun known(spec: String, corpus: String): Boolean {
        if (spec in corpus) return true
        val s = if (spec.length >= 4 && spec.endsWith("s")) spec.dropLast(1) else spec
        return s in corpus
    }

    private val BY_NUMBER = Regex("\\b(?:[Dd]ots? \\d+|[Bb]ranch(?:es)? \\d+|[Tt]hreads? \\d+|[Ll]ines? \\d+|[Tt]he dots)\\b")
    private val REF = Regex("\\b([DM])(\\d{1,3})\\b")

    /** Does a sentence point at a dot, a branch or a memory line by its number instead of saying what it is? */
    fun byNumber(text: String, nDots: Int, nLines: Int, corpus: String): Boolean {
        if (BY_NUMBER.containsMatchIn(text)) return true
        for (m in REF.findAll(text)) {
            val n = m.groupValues[2].toInt()
            if (m.value.lowercase() in corpus) continue
            if ((m.groupValues[1] == "D" && n in 1..nDots) || (m.groupValues[1] == "M" && n in 1..nLines)) return true
        }
        return false
    }

    val NEWS = Regex("\\b(?:public news|the news|news stor(?:y|ies)|headlines)\\b", RegexOption.IGNORE_CASE)

    private val THIRD = mapOf("needs" to "need", "wants" to "want", "has" to "have", "is" to "are", "was" to "were", "does" to "do",
        "works" to "work", "uses" to "use", "codes" to "code", "lives" to "live", "studies" to "study", "plans" to "plan")

    /** A sentence about "the user" or "the person", said to you (a model slips into the third person). */
    fun toYou(text: String): String {
        var s = text.replace(Regex("\\b[Tt]he (?:user|person)(?:'|’)s\\b"), "your")
        s = Regex("\\b[Tt]he (?:user|person) (" + THIRD.keys.joinToString("|") + ")\\b").replace(s) { "you " + THIRD.getValue(it.groupValues[1]) }
        s = s.replace(Regex("\\b[Tt]he (?:user|person)\\b"), "you")
        return s.replaceFirstChar { it.uppercaseChar() }
    }

    private val LABEL = Regex("^((?:[A-Za-z]+ ){0,3}[A-Za-z]+)(?: \\d+)?\\s*[:—–-]\\s+(?=\\S)")
    val LABEL_WORDS = setOf("the", "your", "a", "step", "first", "second", "third", "fourth", "fifth", "next", "then", "finally", "concept",
        "vision", "plan", "build", "timeline", "resources", "resource", "goal", "summary", "action", "actions", "direction", "idea", "and")

    /** A step without the heading a model put in front of it ("The Build Plan: Download …" → "Download …"). */
    fun unlabel(text: String, labels: Set<String>): String {
        val m = LABEL.find(text) ?: return text
        if (!m.groupValues[1].split(' ').all { it.lowercase() in labels }) return text
        return text.substring(m.range.last + 1).replaceFirstChar { it.uppercaseChar() }
    }

    /**
     * The stretch of [text] a model's quote matches, in the text's own words, or "" when most of the quote isn't there
     * (models copy loosely; what is shown as a quote is never the model's version). The matching blocks are found the
     * way Python's difflib does it, without its junk heuristic: the longest common run, then the same on each side.
     */
    fun ownWords(quote: String, text: String): String {
        val q = quote.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val t = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (q.length < 12 || t.isEmpty()) return ""
        val blocks = matchingBlocks(t.lowercase(), q.lowercase()).filter { it.third >= 6 }
        if (blocks.isEmpty()) return ""
        var a = blocks.first().first
        var b = blocks.last().first + blocks.last().third
        if (blocks.sumOf { it.third } < 0.7 * q.length || b - a > 1.35 * q.length + 10) {
            val m = blocks.maxBy { it.third }
            if (m.third < maxOf(24, (0.6 * q.length).toInt())) return ""
            a = m.first; b = m.first + m.third
        }
        while (a > 0 && t[a - 1].isLetterOrDigit()) a--
        while (b < t.length && t[b].isLetterOrDigit()) b++
        return clip(t.substring(a, b).trim(' ', ',', ';', ':'), 240)
    }

    /** (start in a, start in b, length), in order. */
    private fun matchingBlocks(a: String, b: String): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>()
        fun go(alo: Int, ahi: Int, blo: Int, bhi: Int) {
            if (alo >= ahi || blo >= bhi) return
            var best = Triple(alo, blo, 0)
            var prev = IntArray(bhi - blo + 1)
            for (i in alo until ahi) {
                val cur = IntArray(bhi - blo + 1)
                for (j in blo until bhi) if (a[i] == b[j]) {
                    val k = prev[j - blo] + 1
                    cur[j - blo + 1] = k
                    if (k > best.third) best = Triple(i - k + 1, j - k + 1, k)
                }
                prev = cur
            }
            if (best.third == 0) return
            go(alo, best.first, blo, best.second)
            out += best
            go(best.first + best.third, ahi, best.second + best.third, bhi)
        }
        go(0, a.length, 0, b.length)
        return out
    }
}
