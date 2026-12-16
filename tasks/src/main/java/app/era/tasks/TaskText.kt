package app.era.tasks

import java.net.URI
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Reading a goal, checking blanks, filling templates and masking: plain code, no model. */
object TaskText {
    // -- money ---------------------------------------------------------------------------------------------------
    private val AMOUNT_BEFORE = Regex("""(?i)(?:₹|\brs\.?|\binr|\brupees?)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val AMOUNT_AFTER = Regex("""(?i)\b([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(?:₹|rs\b\.?|rupees?\b|inr\b|/-)""")

    /** The first amount written with a rupee sign or word ("₹1,240", "Rs. 500", "300 rupees"). */
    fun amountIn(text: String): Double? = listOfNotNull(AMOUNT_BEFORE.find(text), AMOUNT_AFTER.find(text)).minByOrNull { it.range.first }
        ?.groupValues?.get(1)?.let(::money)

    /** A typed amount ("1,240.50", "₹ 300") as a number, or null. */
    fun money(raw: String?): Double? = raw?.replace(Regex("[₹,\\s]|(?i)rs\\.?|(?i)inr"), "")?.toDoubleOrNull()?.takeIf { it > 0 && it < 1e8 }

    /** Indian grouping: 1240 → "1,240", 125000 → "1,25,000", 99.5 → "99.50". */
    fun rupees(v: Double): String {
        val whole = v.toLong()
        val paise = Math.round((v - whole) * 100)
        val s = whole.toString()
        val grouped = if (s.length <= 3) s else {
            val head = s.dropLast(3); val tail = s.takeLast(3)
            head.reversed().chunked(2).joinToString(",").reversed() + "," + tail
        }
        return if (paise == 0L) grouped else "$grouped.${"%02d".format(paise)}"
    }

    // -- identifiers ---------------------------------------------------------------------------------------------
    val VPA = Regex("""\b[a-zA-Z0-9][a-zA-Z0-9._-]{1,255}@[a-zA-Z][a-zA-Z0-9]{1,63}\b""")
    fun isVpa(s: String?) = s != null && VPA.matches(s.trim()) && !s.contains("..") && !s.trim().contains(Regex("""\.[a-z]{2,}$"""))
    fun vpaIn(text: String): String? = VPA.findAll(text).map { it.value }.firstOrNull { isVpa(it) }

    fun phone(raw: String?): String? {
        val d = raw?.filter { it.isDigit() || it == '+' } ?: return null
        val digits = d.filter { it.isDigit() }
        return when {
            digits.length == 10 && digits[0] in "6789" -> "+91$digits"
            digits.length == 12 && digits.startsWith("91") -> "+$digits"
            digits.length in 6..9 -> digits   // a landline with its code
            else -> null
        }
    }

    fun url(raw: String?): String? {
        var s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!s.contains("://")) s = "https://$s"
        val u = runCatching { URI(s) }.getOrNull() ?: return null
        if (u.scheme?.lowercase() != "https") return null
        val host = u.host?.lowercase() ?: return null
        if (!host.contains('.') || host.startsWith('.') || host.endsWith('.')) return null
        return u.toString()
    }
    private val URL_IN = Regex("""(?i)\bhttps://[^\s<>"']+""")
    fun urlIn(text: String): String? = URL_IN.find(text)?.value?.trimEnd('.', ',', ')')?.let(::url)
    fun host(url: String?): String? = runCatching { URI(url!!).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    /** Hosts that belong together: the same, a subdomain, or the same registrable part (roughly, last two or three labels). */
    fun sameSite(a: String, b: String): Boolean {
        fun base(h: String): String { val p = h.lowercase().removePrefix("www.").split('.')
            val n = if (p.size >= 3 && p[p.size - 2].length <= 3 && p.last().length == 2) 3 else 2   // co.in, gov.in, com.au
            return p.takeLast(n).joinToString(".") }
        return base(a) == base(b)
    }

    // -- time ----------------------------------------------------------------------------------------------------
    private val TIME = Regex("""(?i)\b(?:at\s+)?([01]?\d|2[0-3])(?:[:.]([0-5]\d))?\s*(am|pm|a\.m\.|p\.m\.)|\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    fun timeIn(text: String): String? = TIME.find(text)?.let { m ->
        if (m.groupValues[4].isNotEmpty()) "%02d:%s".format(m.groupValues[4].toInt(), m.groupValues[5])
        else { var h = m.groupValues[1].toInt() % 12; if (m.groupValues[3].lowercase().startsWith("p")) h += 12
            "%02d:%s".format(h, m.groupValues[2].ifEmpty { "00" }) }
    }
    fun time(raw: String?): String? = raw?.trim()?.let { r -> Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""").find(r)?.let { "%02d:%s".format(it.groupValues[1].toInt(), it.groupValues[2]) } ?: timeIn(r) }

    // -- dates ---------------------------------------------------------------------------------------------------
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MON = """(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"""
    private const val ORD = """(?:st|nd|rd|th)?"""
    private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private fun month(w: String) = MONTHS.indexOf(w.lowercase().take(3)) + 1

    private fun ymd(y: Int?, m: Int, d: Int, today: LocalDate): LocalDate? = runCatching {
        if (y != null) LocalDate.of(if (y < 100) 2000 + y else y, m, d)
        else LocalDate.of(today.year, m, d).let { if (it.isBefore(today)) it.plusYears(1) else it }
    }.getOrNull()

    /** Dates written in a goal, in the order they appear: "tomorrow", "next Friday", "15 March", "10-14 Mar", "3/4". */
    fun datesIn(text: String, today: LocalDate): List<LocalDate> {
        val t = text.lowercase()
        val found = mutableListOf<Pair<IntRange, LocalDate>>()
        fun add(r: IntRange, d: LocalDate?) { if (d != null && found.none { it.first.first <= r.last && r.first <= it.first.last }) found += r to d }
        Regex("""\b(\d{1,2})$ORD\s*(?:-|–|to|till|until)\s*(\d{1,2})$ORD\s+(?:of\s+)?$MON\b(?:,?\s+(\d{4}))?""").findAll(t).forEach { m ->
            val mo = month(m.groupValues[3]); val y = m.groupValues[4].toIntOrNull()
            val a = ymd(y, mo, m.groupValues[1].toInt(), today); val b = ymd(y, mo, m.groupValues[2].toInt(), today)
            if (a != null && b != null) { val b2 = if (b.isBefore(a)) b.plusYears(1) else b
                add(m.range.first..m.range.first + m.groupValues[1].length, a); add(m.range.first + m.groupValues[1].length + 1..m.range.last, b2) }
        }
        Regex("""\bday after tomorrow\b""").findAll(t).forEach { add(it.range, today.plusDays(2)) }
        Regex("""\b(today|tonight)\b""").findAll(t).forEach { add(it.range, today) }
        Regex("""\btomorrow\b""").findAll(t).forEach { add(it.range, today.plusDays(1)) }
        Regex("""\bin (\d{1,3}) (day|days|week|weeks|month|months)\b""").findAll(t).forEach { m ->
            val n = m.groupValues[1].toLong()
            add(m.range, when (m.groupValues[2].first()) { 'd' -> today.plusDays(n); 'w' -> today.plusWeeks(n); else -> today.plusMonths(n) })
        }
        Regex("""\bnext week\b""").findAll(t).forEach { add(it.range, today.plusWeeks(1)) }
        Regex("""\b(next |this )?weekend\b""").findAll(t).forEach { m ->
            val sat = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
            add(m.range, if (m.groupValues[1].startsWith("next")) sat.plusWeeks(1) else sat)
        }
        Regex("""\b(\d{1,2})$ORD\s+(?:of\s+)?$MON\b(?:,?\s+(\d{4}))?""").findAll(t).forEach { m ->
            add(m.range, ymd(m.groupValues[3].toIntOrNull(), month(m.groupValues[2]), m.groupValues[1].toInt(), today))
        }
        Regex("""\b$MON\s+(\d{1,2})$ORD\b(?:,?\s+(\d{4}))?""").findAll(t).forEach { m ->
            add(m.range, ymd(m.groupValues[3].toIntOrNull(), month(m.groupValues[1]), m.groupValues[2].toInt(), today))
        }
        Regex("""\b(\d{1,2})[/.](\d{1,2})(?:[/.](\d{2,4}))?\b""").findAll(t).forEach { m ->
            val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt()
            if (mo in 1..12 && d in 1..31) add(m.range, ymd(m.groupValues[3].toIntOrNull(), mo, d, today))
        }
        Regex("""\b(next |this |on |coming )?(mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)(day|nesday|rsday|urday|sday)?\b""").findAll(t).forEach { m ->
            val i = WEEKDAYS.indexOfFirst { it.startsWith(m.groupValues[2]) }
            if (i >= 0 && (m.groupValues[3].isNotEmpty() || m.groupValues[1].isNotEmpty()))
                add(m.range, today.with(TemporalAdjusters.next(DayOfWeek.of(i + 1))))
        }
        return found.sortedBy { it.first.first }.map { it.second }
    }

    fun date(raw: String?, today: LocalDate): LocalDate? = raw?.trim()?.let { r ->
        runCatching { LocalDate.parse(r) }.getOrNull() ?: datesIn(r, today).firstOrNull() ?: app.era.wallet.Dates.parse(r)
    }

    private val DAY_WORDS = mapOf("every day" to DAYS_ALL, "daily" to DAYS_ALL, "weekdays" to DAYS_WEEK, "weekends" to listOf("Sat", "Sun"))
    private val DAYS_ALL get() = Recipes.DAYS
    private val DAYS_WEEK get() = Recipes.DAYS.take(5)
    fun daysIn(text: String): List<String>? {
        val t = text.lowercase()
        DAY_WORDS.entries.firstOrNull { t.contains(it.key) }?.let { return it.value }
        val named = Recipes.DAYS.filter { d -> Regex("""\b${d.lowercase()}(day|s|nesday|rsday|urday|sday)?\b""").containsMatchIn(t) }
        return named.takeIf { it.isNotEmpty() }
    }

    private val PEOPLE = Regex("""(?i)\b(\d{1,2})\s*(?:people|persons|of us|adults|pax)\b""")
    fun peopleIn(text: String): Int? = PEOPLE.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..50 }

    private val DAY_FMT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAY_FMT_Y = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    fun showDate(d: LocalDate, today: LocalDate = LocalDate.now()): String = d.format(if (d.year == today.year) DAY_FMT else DAY_FMT_Y)

    /**
     * When a remind or schedule step happens: `due-2d@09:00`, `now+5d@19:00`, `date@{time}`, `next:days@07:00`.
     * Null when the date it rests on is missing.
     */
    fun at(expr: String, blanks: Map<String, String>, now: ZonedDateTime): ZonedDateTime? {
        val e = Regex("""\{(\w+)}""").replace(expr) { blanks[it.groupValues[1]] ?: "09:00" }
        val m = Regex("""^([\w:]+?)([+-]\d+d)?(?:@(\d{1,2}:\d{2}))?$""").find(e) ?: return null
        val base = m.groupValues[1]
        val tm = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { LocalTime.parse(time(it)) } ?: LocalTime.of(9, 0)
        val day: LocalDate = when {
            base == "now" -> now.toLocalDate()
            base.startsWith("next:") -> {
                val days = blanks[base.removePrefix("next:")]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
                (0..7L).map { now.toLocalDate().plusDays(it) }.firstOrNull { d ->
                    Recipes.DAYS[d.dayOfWeek.value - 1] in days && (d != now.toLocalDate() || tm.isAfter(now.toLocalTime()))
                } ?: return null
            }
            else -> blanks[base]?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        }
        val off = m.groupValues[2].takeIf { it.isNotEmpty() }?.dropLast(1)?.toLong() ?: 0
        return day.plusDays(off).atTime(tm).atZone(now.zone)
    }

    // -- templates -----------------------------------------------------------------------------------------------
    private val GENERIC = mapOf("biller" to "the biller", "amount" to "the amount", "insurer" to "your insurer", "doc" to "your document",
        "who" to "them", "place" to "your trip", "thing" to "it", "topic" to "it", "what" to "it", "to" to "them", "service" to "the subscription",
        "seller" to "the seller", "for" to "your application")

    /** A blank as people read it: dates as "12 Mar", amounts in Indian grouping, days as "Mon, Wed". */
    fun show(key: String, type: String?, v: String?, today: LocalDate = LocalDate.now()): String = when {
        v.isNullOrBlank() -> GENERIC[key] ?: "it"
        type == "date" -> runCatching { showDate(LocalDate.parse(v), today) }.getOrDefault(v)
        type == "amount" -> money(v)?.let(::rupees) ?: v
        type == "multi" -> v.split(',').joinToString(", ") { it.trim() }
        else -> v
    }

    fun fill(t: String, blanks: Map<String, String>, recipe: Recipe?, goal: String, today: LocalDate = LocalDate.now()): String =
        Regex("""\{(\w+)}""").replace(t) { m ->
            val k = m.groupValues[1]
            if (k == "goal") goal.take(80) else show(k, recipe?.blank(k)?.type, blanks[k], today)
        }

    // -- masking (the outside log, approval cards) --------------------------------------------------------------
    private fun luhn(d: String): Boolean {
        var sum = 0; var alt = false
        for (i in d.indices.reversed()) { var n = d[i] - '0'; if (alt) { n *= 2; if (n > 9) n -= 9 }; sum += n; alt = !alt }
        return sum % 10 == 0
    }
    private val DIGIT_RUN = Regex("""\d(?:[ -]?\d){11,18}""")
    private val PAN = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""")
    private val SECRET_LABEL = Regex("""(?i)pass|pin\b|otp|cvv|cvc|security code|token|secret|one.time""")

    /** Card numbers (13–19 digits passing Luhn) and 12-digit ID numbers become their last four; a PAN is masked. */
    fun mask(s: String): String = PAN.replace(DIGIT_RUN.replace(s) { m ->
        val d = m.value.filter { it.isDigit() }
        if ((d.length in 13..19 && luhn(d)) || d.length == 12) "•••• ${d.takeLast(4)}" else m.value
    }) { "••••••••" + it.value.takeLast(2) }

    fun secretLabel(label: String) = SECRET_LABEL.containsMatchIn(label)

    // -- payment safety --------------------------------------------------------------------------------------------
    val URGENT = Regex("""(?i)within \d+ ?(min|minutes|hours?|hrs?)|immediately|urgent(ly)?|account (will be )?(blocked|suspended|closed|deactivated)|""" +
        """last (chance|warning)|disconnect(ed|ion) (today|tonight)|power (will be )?(cut|disconnected)|kyc (expired|pending|update)|""" +
        """refund (is )?pending|lottery|prize|you have won|तुरंत|बंद हो जाएगा|ब्लॉक""")

    // -- words -----------------------------------------------------------------------------------------------------
    val FILLER = setOf("the", "a", "an", "my", "our", "to", "for", "of", "and", "or", "on", "in", "at", "by", "with", "before", "after",
        "it", "its", "it's", "is", "be", "me", "i", "we", "this", "that", "next", "from", "please", "can", "you", "get", "do", "make", "some")
    fun words(s: String): List<String> = Regex("""[\p{L}\p{N}]+""").findAll(s.lowercase()).map { it.value }.toList()
    fun keyWords(s: String) = words(s).filter { it.length > 2 && it !in FILLER }.toSet()
}
