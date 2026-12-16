package app.era.wallet

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * List questions about the Wallet (PLAN.md §8, R7.2): "what expires this year?", "all my IDs", "bills due this
 * week". Built by code from card fields, soonest first, numbers masked, rejected cards never listed. No model.
 */
object WalletList {
    data class Line(val card: CardView, val text: String)
    data class ListAnswer(val heading: String, val lines: List<Line>, val more: Int, val expired: List<Line>, val section: String?) {
        val empty get() = lines.isEmpty() && expired.isEmpty()
        val text get() = buildString {
            append(heading)
            lines.forEach { append("\n• ").append(it.text) }
            if (more > 0) append("\n…and $more more in the Wallet.")
            if (expired.isNotEmpty()) { append("\nAlready expired:"); expired.forEach { append("\n• ").append(it.text) } }
        }
    }

    const val MAX = 10
    private val I = RegexOption.IGNORE_CASE

    /** A window of dates; [from] may be before today (the expired part of "this year"). */
    data class Window(val from: LocalDate, val to: LocalDate, val words: String)

    private enum class Kind(val label: String, val section: String?, val types: Set<String>?, val rx: Regex) {
        IDS("IDs", "identity", null, Regex("""\bids?\b|identity|identification|id cards?|पहचान""", I)),
        INSURANCE("insurance policies", null, setOf("insurance_policy", "health_insurance"), Regex("""insurances?|polic(?:y|ies)|बीमा|\bbima\b""", I)),
        BILLS("bills", null, setOf("subscription"), Regex("""\bbills?\b|subscriptions?|बिल|bijli|बिजली""", I)),
        TICKETS("tickets and bookings", "travel", null, Regex("""tickets?|bookings?|\bpnrs?\b|trips?|टिकट""", I)),
        WORK("work and study papers", "work", null, Regex("""salary|payslips?|offer letters?|certificates?|marksheets?|degrees?""", I)),
        HOME("home papers", "home", null, Regex("""\brent\b|lease|property|vehicle|warrant(?:y|ies)|invoices?""", I)),
        HEALTH("health papers", "health", null, Regex("""\bhealth\b|medical|prescriptions?|reports?""", I)),
        ALL("documents", null, null, Regex("""documents?|cards?|papers?|everything|anything|kagaz|kaagaz|दस्तावेज़?|कागज़?""", I));

        fun has(c: CardView) = (section == null || c.section == section) && (types == null || c.type in types)
    }

    private val DATE_CUE = Regex("""expir|renew|\bdue\b|ending|run(?:s|ning)? out|lapse|समाप्त|ख़त्म|खत्म|expire ho|due ho""", I)
    private val LIST_CUE = Regex("""\b(?:what|which|list|show|all|every|any|anything|everything|kya|kaun|kaunse|sab|sabhi|saare)\b|सब|कौन|क्या""", I)
    private val SINGLE = Regex("""\bwhen\b|\bkab\b|कब""", I)

    private val MONTHS = Month.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() } +
        Month.entries.associateBy { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase() }

    fun window(q: String, today: LocalDate): Window? {
        val s = q.lowercase()
        val eow = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        Regex("""\b(?:in|within|next)\s+(\d{1,3})\s+(day|week|month)s?\b""").find(s)?.let { m ->
            val n = m.groupValues[1].toLong()
            val to = when (m.groupValues[2]) { "day" -> today.plusDays(n); "week" -> today.plusWeeks(n); else -> today.plusMonths(n) }
            return Window(today, to, "in the next $n ${m.groupValues[2]}${if (n == 1L) "" else "s"}")
        }
        Regex("""\b(?:before|by|until|till)\s+([a-z]{3,9})(?:\s+(\d{4}))?\b""").find(s)?.let { m ->
            val month = MONTHS[m.groupValues[1]] ?: return@let
            var y = m.groupValues[2].toIntOrNull() ?: today.year
            if (m.groupValues[2].isEmpty() && month.value < today.monthValue) y++
            val start = LocalDate.of(y, month, 1)
            return Window(today, start.minusDays(1), "before ${m.groupValues[1].replaceFirstChar { it.uppercase() }}${if (m.groupValues[2].isNotEmpty()) " $y" else ""}")
        }
        return when {
            // "this week" is the coming seven days: on a Sunday the calendar week has nothing left
            Regex("""this week|is hafte|इस हफ्ते|इस सप्ताह""").containsMatchIn(s) -> Window(today, today.plusDays(6), "this week")
            Regex("""next week|agle hafte|अगले हफ्ते""").containsMatchIn(s) -> Window(eow.plusDays(1), eow.plusDays(7), "next week")
            Regex("""this month|is mahine|इस महीने""").containsMatchIn(s) ->
                Window(today.withDayOfMonth(1), today.with(TemporalAdjusters.lastDayOfMonth()), "this month")
            Regex("""next month|agle mahine|अगले महीने""").containsMatchIn(s) -> today.plusMonths(1).let {
                Window(it.withDayOfMonth(1), it.with(TemporalAdjusters.lastDayOfMonth()), "next month") }
            Regex("""this year|is saal|इस साल|इस वर्ष""").containsMatchIn(s) ->
                Window(today.withDayOfYear(1), today.with(TemporalAdjusters.lastDayOfYear()), "this year")
            Regex("""next year|agle saal|अगले साल""").containsMatchIn(s) -> today.plusYears(1).let {
                Window(it.withDayOfYear(1), it.with(TemporalAdjusters.lastDayOfYear()), "next year") }
            Regex("""\bsoon\b|coming up|upcoming|jaldi|जल्दी""").containsMatchIn(s) -> Window(today, today.plusDays(60), "in the next 60 days")
            else -> null
        }
    }

    /** True when the question asks for many cards rather than one. */
    fun isList(q: String, today: LocalDate = LocalDate.now()): Boolean {
        val kind = Kind.entries.firstOrNull { it.rx.containsMatchIn(q) }
        val plural = Regex("""\b(?:ids|policies|bills|tickets|documents|cards|papers|bookings|subscriptions|insurances)\b|\ball\b|\bsab|सब""", I).containsMatchIn(q)
        val win = window(q, today) != null
        if (SINGLE.containsMatchIn(q) && !plural && !win) return false
        return (DATE_CUE.containsMatchIn(q) && (win || LIST_CUE.containsMatchIn(q))) || (plural && kind != null) || (win && kind != null)
    }

    private fun line(c: CardView, today: LocalDate): Line {
        val parts = mutableListOf(c.title)
        c.issuer?.let { parts += it }
        c.keyDate()?.let { (verb, d) ->
            val past = d < today
            val v = when { verb == "expires" && past -> "expired"; verb == "expires" -> "expires"; past -> "was due"; else -> "due" }
            parts += "$v ${CardView.show(d.toString())} (${CardView.inDays(d, today)})"
        }
        c.numberMasked?.let { parts += it }
        if (c.status == "review") parts += "Check"
        return Line(c, parts.joinToString(" · "))
    }

    /** Null when the question isn't a list question; an empty answer when nothing matches. */
    fun answer(q: String, cards: List<CardView>, today: LocalDate): ListAnswer? {
        if (!isList(q, today)) return null
        val live = cards.filter { it.status != "rejected" }
        val kind = Kind.entries.firstOrNull { it != Kind.ALL && it.rx.containsMatchIn(q) } ?: Kind.ALL
        val pool = live.filter { kind.has(it) }
        val win = window(q, today) ?: if (DATE_CUE.containsMatchIn(q)) Window(today, today.plusDays(90), "in the next 90 days") else null
        val noun = if (kind == Kind.ALL) "documents" else kind.label
        if (win == null) {
            val sorted = pool.sortedWith(compareBy<CardView> { it.keyDate()?.second?.let { d -> if (d < today) 1 else 0 } ?: 2 }
                .thenBy { it.keyDate()?.second ?: LocalDate.MAX }.thenBy { it.title })
            val lines = sorted.map { line(it, today) }
            val heading = if (lines.isEmpty()) "You have no $noun in the Wallet yet." else "Your $noun (${lines.size}):"
            return ListAnswer(heading, lines.take(MAX), (lines.size - MAX).coerceAtLeast(0), emptyList(), kind.section)
        }
        val dated = pool.mapNotNull { c -> c.keyDate()?.let { c to it.second } }
        val coming = dated.filter { it.second >= today && it.second >= win.from && it.second <= win.to }.sortedBy { it.second }.map { line(it.first, today) }
        val expired = dated.filter { it.second < today && it.second >= win.from }.sortedByDescending { it.second }.map { line(it.first, today) }
        val verb = if (Regex("""\bdue\b|bills?""", I).containsMatchIn(q)) "due" else "expiring or due"
        val heading = when {
            coming.isEmpty() && expired.isEmpty() -> "Nothing in your $noun is $verb ${win.words}."
            coming.isEmpty() -> "Nothing in your $noun is still $verb ${win.words}."
            else -> "${coming.size} of your $noun ${if (coming.size == 1) "is" else "are"} $verb ${win.words}:"
        }
        return ListAnswer(heading, coming.take(MAX), (coming.size - MAX).coerceAtLeast(0), expired.take(MAX), kind.section)
    }
}
