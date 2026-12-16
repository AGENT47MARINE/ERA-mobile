package app.era.brain

import app.era.trees.TreeText
import app.era.wallet.Translit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Step 1 of Ask (PLAN.md §8, the laptop's `harness/understand.py`): what the question is after. Rules read the time,
 * the app and the kind; the topic words are what's left. The question's own literals always win over a model's
 * reading, and a model may only add topic words that are in the question (the laptop's grounding rule).
 */
data class Understanding(
    val question: String,
    val intent: String,                 // find · count · recall · about_me · wallet · wallet_list
    val terms: List<String>,            // topic words as written ("goa", "café")
    val window: Window?,
    val app: String?,                   // instagram · youtube · web · note · feed
    val kind: String?,                  // reel · post · video · page · place · food · event · product · job · learning · recipe
    val wants: String?,                 // saved · seen · kept: which of your things the question is about
    val by: String = "rules",
) {
    data class Window(val from: Long, val to: Long, val words: String)

    /** "about “goa café”, on Instagram, last week": how the question was read, for the steps shown with the answer. */
    fun said(): String = listOfNotNull(terms.takeIf { it.isNotEmpty() }?.let { "about “${it.joinToString(" ")}”" },
        kind?.let { "a $it" }, app?.let { "on ${appName(it)}" }, window?.words).joinToString(", ").ifBlank { "everything" }

    companion object {
        fun appName(a: String) = when (a) { "instagram" -> "Instagram"; "youtube" -> "YouTube"; "web" -> "the web"; "feed" -> "For You"; "note" -> "a note"; else -> a }
    }
}

object Understand {
    private val I = RegexOption.IGNORE_CASE
    private val APPS = listOf(
        "instagram" to Regex("""\b(instagram|insta|ig|reels?)\b|इंस्टा""", I),
        "youtube" to Regex("""\b(youtube|yt|shorts)\b|यूट्यूब""", I),
        "web" to Regex("""\b(chrome|browser|website|web ?page|webpage|site|article|blog)\b""", I),
        "feed" to Regex("""\b(for you|my feed|news stor(?:y|ies))\b""", I),
    )
    private val KINDS = listOf(
        "reel" to Regex("""\breels?\b""", I), "video" to Regex("""\bvideos?\b|\bshorts\b""", I), "post" to Regex("""\bposts?\b""", I),
        "page" to Regex("""\b(pages?|articles?|links?|sites?)\b""", I), "recipe" to Regex("""\brecipes?\b""", I),
        "food" to Regex("""\b(caf[eé]s?|restaurants?|food|dhaba|eatery|biryani)\b""", I), "place" to Regex("""\b(places?|spots?)\b""", I),
        "event" to Regex("""\b(events?|concerts?|gigs?|meetups?|workshops?)\b""", I), "product" to Regex("""\b(products?|gadgets?|buy|shoes?|phone)\b""", I),
        "job" to Regex("""\b(jobs?|openings?|hiring)\b""", I), "learning" to Regex("""\b(courses?|tutorials?|how ?to)\b""", I),
    )
    private val SAVED = Regex("""\b(sav(e|ed|es)|shared|bookmarked)\b|सेव""", I)
    private val SEEN = Regex("""\b(saw|seen|see|watched|watch|viewed|came across|scrolled|looked at)\b|देखा|dekha|dekhi""", I)
    private val KEPT = Regex("""\b(kept|stories i kept|news i)\b""", I)
    private val COUNT = Regex("""\bhow many\b|\bcount\b|kitne|कितने""", I)
    private val RECALL = Regex("""^\s*(what|which|show|list)\b.*\b(did i|have i|i)\s+(save|saved|see|saw|watch|watched|keep|kept)\b""", I)
    private val MINE = Regex("""\b(my|mine|me|i am|i'm|mera|meri|mere)\b|मेरा|मेरी""", I)
    private val SHAPE = Regex("""^\s*(what|when|where|who|which|how|is|are|do|does|did|can|kya|kab|kahan|kaun|kaise)\b|\?\s*$""", I)

    /** Words that frame the question rather than say its topic. */
    private val FRAME = setOf("what", "when", "where", "who", "which", "how", "why", "did", "does", "do", "was", "were", "is", "are", "the", "that",
        "this", "these", "those", "about", "with", "from", "for", "and", "you", "your", "find", "show", "list", "tell", "give", "remind", "one", "some",
        "thing", "things", "stuff", "any", "all", "have", "had", "has", "can", "could", "would", "there", "into", "onto", "again", "ago", "back",
        "last", "past", "previous", "this", "next", "week", "weeks", "month", "months", "year", "years", "day", "days", "today", "yesterday",
        "tonight", "morning", "evening", "night", "afternoon", "recently", "recent", "lately", "earlier", "time", "saw", "seen", "see", "watched",
        "watch", "viewed", "saved", "save", "saves", "shared", "kept", "keep", "looked", "came", "across", "scrolled", "many", "much", "count",
        "reel", "reels", "video", "videos", "post", "posts", "page", "pages", "article", "articles", "link", "links", "site", "sites",
        "instagram", "insta", "youtube", "chrome", "browser", "website", "feed", "story", "stories", "news", "my", "mine", "me", "i", "it", "on", "in",
        "at", "of", "to", "a", "an", "kya", "kab", "hai", "tha", "thi", "maine", "mera", "meri", "mere", "wala", "wali", "wo", "woh", "jo",
        "kal", "aaj", "hafte", "pichhle", "pichle", "mahine", "dekha", "dekhi", "kitne", "monday", "tuesday", "wednesday", "thursday", "friday",
        "saturday", "sunday", "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november",
        "december", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "around", "near", "something", "someone")

    fun read(q: String, now: Long, zone: ZoneId): Understanding {
        val window = window(q, now, zone)
        val app = APPS.firstOrNull { it.second.containsMatchIn(q) }?.first
        val kind = KINDS.firstOrNull { it.second.containsMatchIn(q) }?.first
        val wants = when { SAVED.containsMatchIn(q) -> "saved"; SEEN.containsMatchIn(q) -> "seen"; KEPT.containsMatchIn(q) -> "kept"; app == "feed" -> "kept"; else -> null }
        val terms = terms(q)
        val intent = when {
            COUNT.containsMatchIn(q) && (wants != null || kind != null || app != null) -> "count"
            terms.isEmpty() && (wants != null || window != null) -> "recall"
            RECALL.containsMatchIn(q) && terms.isEmpty() -> "recall"
            wants == null && app == null && kind == null && MINE.containsMatchIn(q) && SHAPE.containsMatchIn(q) -> "about_me"
            else -> "find"
        }
        return Understanding(q, intent, terms, window, app, kind, wants)
    }

    /** Topic words: 3+ letters (or a short acronym), not framing; Devanagari kept as written (romanised for search). */
    fun terms(q: String): List<String> = Regex("""[\p{L}\p{M}][\p{L}\p{M}\p{N}'&+-]*""").findAll(q).map { it.value.trim('\'', '-') }
        .filter { w -> val l = w.lowercase(); l !in FRAME && (l.length >= 3 || (w.length >= 2 && w.all { it.isUpperCase() })) && !l.all { it.isDigit() } }
        .distinctBy { TreeText.stem(it.lowercase()) }.take(10).toList()

    /** Search keys for a term: its stem, and the romanised form of a Devanagari word. */
    fun keys(term: String): List<String> = listOfNotNull(TreeText.stem(term.lowercase()),
        if (Translit.isDevanagari(term)) Translit.romanise(term).lowercase().takeIf { it.isNotBlank() } else null)

    /** A model may add topic words only if they are in the question (word present, or its first four letters shared). */
    fun grounded(term: String, q: String): Boolean {
        val t = term.lowercase().trim(); val ql = q.lowercase()
        if (t.length < 3) return false
        if (ql.contains(t)) return true
        val p = t.take(4)
        return p.length == 4 && Regex("\\b" + Regex.escape(p)).containsMatchIn(ql)
    }

    // -- time words (one meaning each: this week = last 7 days, last week = the calendar week before, recently = 30 days) --

    fun window(q: String, now: Long, zone: ZoneId): Understanding.Window? {
        val today = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(now), zone)
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        fun w(from: LocalDate, toExcl: LocalDate, words: String) = Understanding.Window(start(from), start(toExcl), words)
        val ql = q.lowercase()
        Regex("""\b(?:in the )?(?:last|past) (\d{1,3}) (day|week|month)s?\b""").find(ql)?.let { m ->
            val n = m.groupValues[1].toLong().coerceIn(1, 3660); val unit = m.groupValues[2]
            val days = when (unit) { "day" -> n; "week" -> 7 * n; else -> 30 * n }
            return w(today.minusDays(days - 1), today.plusDays(1), "in the last $n ${unit}${if (n > 1) "s" else ""}")
        }
        Regex("""\b(\d{1,2}|a|one|two|three) (day|week|month)s? ago\b""").find(ql)?.let { m ->
            val n = when (m.groupValues[1]) { "a", "one" -> 1L; "two" -> 2L; "three" -> 3L; else -> m.groupValues[1].toLong() }
            val back = when (m.groupValues[2]) { "day" -> n; "week" -> 7 * n; else -> 30 * n }
            val c = today.minusDays(back)
            val pad = when (m.groupValues[2]) { "day" -> 0L; "week" -> 3L; else -> 10L }
            return w(c.minusDays(pad), c.plusDays(pad + 1), m.value)
        }
        when {
            Regex("""\btoday\b|\baaj\b|आज""").containsMatchIn(ql) -> return w(today, today.plusDays(1), "today")
            Regex("""\byesterday\b|\bkal\b|कल""").containsMatchIn(ql) -> return w(today.minusDays(1), today, "yesterday")
            Regex("""\bthis week\b|\bis hafte\b""").containsMatchIn(ql) -> return w(today.minusDays(6), today.plusDays(1), "this week")
            Regex("""\blast week\b|\bpi(?:c)?hh?le hafte\b|पिछले हफ्ते""").containsMatchIn(ql) -> {
                val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1)
                return w(mon, mon.plusWeeks(1), "last week")
            }
            Regex("""\bthis month\b|\bis mahine\b""").containsMatchIn(ql) -> return w(today.withDayOfMonth(1), today.plusDays(1), "this month")
            Regex("""\blast month\b|\bpi(?:c)?hh?le mahine\b""").containsMatchIn(ql) -> {
                val first = today.withDayOfMonth(1).minusMonths(1)
                return w(first, first.plusMonths(1), "last month")
            }
            Regex("""\bthis year\b|\bis saal\b""").containsMatchIn(ql) -> return w(today.withDayOfYear(1), today.plusDays(1), "this year")
            Regex("""\blast year\b|\bpi(?:c)?hh?le saal\b""").containsMatchIn(ql) -> {
                val first = today.withDayOfYear(1).minusYears(1); return w(first, first.plusYears(1), "last year")
            }
            Regex("""\b(recently|lately|the other day)\b""").containsMatchIn(ql) -> return w(today.minusDays(29), today.plusDays(1), "in the last 30 days")
        }
        DayOfWeek.entries.firstOrNull { d -> Regex("\\b(?:on |last )?" + d.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() + "\\b").containsMatchIn(ql) }?.let { d ->
            val day = today.with(TemporalAdjusters.previous(d))
            return w(day, day.plusDays(1), "on ${d.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} (${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)})")
        }
        Month.entries.firstOrNull { m -> Regex("\\b(?:in |during |back in )" + m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() + "\\b").containsMatchIn(ql) }?.let { m ->
            var first = today.withMonth(m.value).withDayOfMonth(1)
            if (first.isAfter(today)) first = first.minusYears(1)
            return w(first, first.plusMonths(1), "in ${m.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${first.year}")
        }
        return null
    }
}
