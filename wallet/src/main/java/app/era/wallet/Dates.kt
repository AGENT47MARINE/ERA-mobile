package app.era.wallet

import java.time.LocalDate

/**
 * Dates as documents write them (English and Hindi), ported from the desktop: parsing, "is this date written
 * in the text", and which date a label gives ("Date of Birth", "Valid Till", "अंतिम तिथि").
 */
object Dates {
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september",
        "october", "november", "december")
    private val HI_MONTHS = listOf(listOf("जनवरी"), listOf("फ़रवरी", "फरवरी"), listOf("मार्च"), listOf("अप्रैल", "अप्रेल"), listOf("मई"),
        listOf("जून"), listOf("जुलाई"), listOf("अगस्त"), listOf("सितंबर", "सितम्बर"), listOf("अक्टूबर", "अक्तूबर"),
        listOf("नवंबर", "नवम्बर"), listOf("दिसंबर", "दिसम्बर"))

    private fun month(word: String): Int? {
        val w = word.lowercase().trimEnd('.')
        MONTHS.forEachIndexed { i, m -> if (w == m || (w.length >= 3 && m.startsWith(w) && (w.length == 3 || w == "sept"))) return i + 1 }
        HI_MONTHS.forEachIndexed { i, names -> if (w in names) return i + 1 }
        return null
    }

    private fun year(y: String): Int = y.toInt().let { if (y.length == 2) (if (it < 70) 2000 + it else 1900 + it) else it }

    private fun of(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    private val ISO = Regex("""(\d{4})\s?[-/.]\s?(\d{1,2})\s?[-/.]\s?(\d{1,2})""")
    private val DMY = Regex("""(?<!\d)(\d{1,2})\s?[/.\-]\s?(\d{1,2})\s?[/.\-]\s?(\d{4}|\d{2})(?!\d)""")
    private val D_MON_Y = Regex("""(?<!\d)(\d{1,2})(?:st|nd|rd|th)?[\s\-]*(?:of\s+)?([^\s\d,./:;|()\-]{3,12})\.?,?[\s\-]*(\d{4}|\d{2})(?!\d)""", RegexOption.IGNORE_CASE)
    private val MON_D_Y = Regex("""([^\s\d,./:;|()\-]{3,12})\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})""", RegexOption.IGNORE_CASE)
    private val EIGHT = Regex("""^(\d{2})(\d{2})(\d{4})$""")

    /** The first date in [raw], read day first for numbers (Indian usage), or null. */
    fun parse(raw: String?): LocalDate? {
        val s = Text.asciiDigits(raw ?: "").trim()
        if (s.isEmpty()) return null
        ISO.find(s)?.let { m -> return of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }
        D_MON_Y.find(s)?.let { m -> month(m.groupValues[2])?.let { mo -> return of(year(m.groupValues[3]), mo, m.groupValues[1].toInt()) } }
        MON_D_Y.find(s)?.let { m -> month(m.groupValues[1])?.let { mo -> return of(m.groupValues[3].toInt(), mo, m.groupValues[2].toInt()) } }
        DMY.find(s)?.let { m -> return of(year(m.groupValues[3]), m.groupValues[2].toInt(), m.groupValues[1].toInt()) }
        EIGHT.find(s)?.let { m -> return of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) }
        return null
    }

    fun iso(raw: String?): String? = parse(raw)?.toString()

    /** This ISO date is written in [text] in one of about 40 common forms. */
    fun grounded(iso: String?, text: String): Boolean {
        val date = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        val y = date.year; val m = date.monthValue; val d = date.dayOfMonth; val yy = y % 100
        val low = Text.asciiDigits(text).lowercase().replace(Regex("\\s+"), " ")
        val month = MONTHS[m - 1]; val mon = month.take(3)
        fun p2(n: Int) = "%02d".format(n)
        val forms = mutableListOf(
            "${p2(d)}/${p2(m)}/$y", "$d/$m/$y", "${p2(d)}-${p2(m)}-$y", "$d-$m-$y", "${p2(d)}.${p2(m)}.$y",
            "$y-${p2(m)}-${p2(d)}", "${p2(d)}/${p2(m)}/${p2(yy)}", "${p2(d)}-${p2(m)}-${p2(yy)}",
            "$d $month $y", "${p2(d)} $month $y", "$d $mon $y", "${p2(d)} $mon $y", "$month $d, $y",
            "$mon $d, $y", "$d-$mon-$y", "${p2(d)}-$mon-$y", "$y/${p2(m)}/${p2(d)}", "$y.${p2(m)}.${p2(d)}",
            "${p2(d)}.${p2(m)}.${p2(yy)}", "$d.$m.$y", "${p2(d)}${p2(m)}$y")
        val suffix = if (d in 11..13) "th" else when (d % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        forms += listOf("$d$suffix $month $y", "$d$suffix $month, $y", "$month $d$suffix, $y", "$mon $d$suffix, $y",
            "$d$suffix $mon $y", "$d $month, $y", "$d-$month-$y")
        forms += listOf("${p2(d)}-$mon-${p2(yy)}", "$d-$mon-${p2(yy)}", "${p2(d)} $mon ${p2(yy)}", "$d $mon ${p2(yy)}",
            "$d/$m/${p2(yy)}", "${p2(d)}.${p2(m)}.${p2(yy)}")
        for (hi in HI_MONTHS[m - 1]) forms += listOf("$d $hi $y", "${p2(d)} $hi $y", "$d $hi, $y", "$hi $d, $y")
        return forms.any { it in low }
    }

    /** This date, written out, is that ISO date ("12/03/1990" is not 12 March 2019, though "12/03/19" is inside it). */
    fun dateIs(iso: String?, written: String): Boolean =
        iso != null && grounded(iso, written) && (iso.take(4) in written || !Regex("\\d{4}").containsMatchIn(written))

    // -- labels: a date of birth is not an issue date ------------------------------------------------------------
    private val LABELS = mapOf(
        "birth" to """date\s+of\s+birth|birth\s*date|\bd\.?\s?o\.?\s?b\b\.?|जन्म\s*(?:की\s*)?(?:तिथि|तारीख|दिनांक)|जन्मतिथि""",
        "issue_date" to """date\s+of\s+(?:first\s+)?issue|issue\s+date|issued\s+on|\bd\.?\s?o\.?\s?i\b\.?|जारी\s*(?:करने\s*)?(?:की\s*)?(?:तिथि|तारीख|दिनांक)""",
        "expiry_date" to """date\s+of\s+expiry|expiry\s+date|expires\s+on|valid\s+(?:till|until|upto|up\s+to|through)|validity|समाप्ति\s*(?:की\s*)?(?:तिथि|तारीख)|वैधता""",
        "due_date" to """due\s+date|pay\s+by|last\s+date|अंतिम\s+तिथि|देय\s+तिथि""",
    ).mapValues { Regex(it.value, RegexOption.IGNORE_CASE) }

    private const val WORD = """[^\s\d,./:;|()\-]{3,12}"""
    const val TOKEN = """\d{1,2}\s?[/.\-]\s?\d{1,2}\s?[/.\-]\s?\d{2,4}|\d{4}\s?[/.\-]\s?\d{1,2}\s?[/.\-]\s?\d{1,2}""" +
        """|\d{1,2}(?:st|nd|rd|th)?[\s\-]*$WORD\.?,?[\s\-]*\d{2,4}|$WORD\.?\s+\d{1,2}(?:st|nd|rd|th)?,?\s+\d{4}|\d{8}"""
    private val AFTER = Regex("""(?<gap>[^\d]{0,40}?)(?<date>$TOKEN)""", RegexOption.IGNORE_CASE)
    private val OTHER_DATE = Regex("""\bdate|\bdated\b|issue|expir|\bvalid|\bdue\b|तिथि|तारीख|दिनांक|जारी|वैध""", RegexOption.IGNORE_CASE)
    private val FIRST = Regex("""\s*[:|\-]?\s*(?<date>$TOKEN)""", RegexOption.IGNORE_CASE)
    private val LAST = Regex("""(?<date>$TOKEN)\s*[.|]?\s*$""", RegexOption.IGNORE_CASE)
    private val DIGIT = Regex("\\d")

    private fun Regex.lookingAt(s: String): java.util.regex.Matcher? = toPattern().matcher(s).takeIf { it.lookingAt() }
    private fun squash(s: String) = s.trim().split(Regex("\\s+")).joinToString(" ").take(200)

    fun hasLabel(kind: String, text: String) = LABELS.getValue(kind).containsMatchIn(text)

    /**
     * The dates [text] gives for a label of [kind] ("birth", "issue_date", "expiry_date", "due_date"), on the label's
     * line or the one below: (the label with its date, the date as written).
     */
    fun labelled(text: String, kind: String): List<Pair<String, String>> {
        val own = LABELS.getValue(kind)
        val out = mutableListOf<Pair<String, String>>()
        val lines = Text.asciiDigits(text).lines().filter { it.isNotBlank() }
        lines.forEachIndexed { i, ln ->
            for (m in own.findAll(ln)) {
                val left = own.replace(ln.substring(0, m.range.first), " ")
                val right = ln.substring(m.range.last + 1)
                val same = AFTER.lookingAt(right)
                if (same != null) {
                    if (!OTHER_DATE.containsMatchIn(own.replace(same.group("gap"), " ")))
                        out += squash(m.value + same.group()) to same.group("date")
                    continue
                }
                if (i + 1 == lines.size || DIGIT.containsMatchIn(right)) continue
                if (i > 0 && OTHER_DATE.containsMatchIn(lines[i - 1]) && !DIGIT.containsMatchIn(lines[i - 1])) continue
                var below: String? = null
                if (!Text.WORD_CHAR.containsMatchIn(left)) below = FIRST.lookingAt(lines[i + 1])?.group("date")
                if (below == null && !Text.WORD_CHAR.containsMatchIn(own.replace(right, " ")))
                    below = LAST.toPattern().matcher(lines[i + 1]).let { if (it.find()) it.group("date") else null }
                if (below != null) out += squash("${m.value} $below") to below
            }
        }
        return out
    }

    /**
     * A date the text labels as a date of birth is never when a card was issued, expires or is due: such a field is
     * emptied, or filled with the date the text labels as that field's own when it names exactly one. Returns the
     * fields it changed, with the words the new date was read from (null when the field is now empty).
     */
    fun birthDateOut(card: MutableMap<String, String?>, text: String): Map<String, String?> {
        val changed = mutableMapOf<String, String?>()
        if (DATE_FIELDS.none { !card[it].isNullOrEmpty() } || !hasLabel("birth", text)) return changed
        val born = labelled(text, "birth").map { it.second }
        if (born.isEmpty()) return changed
        for (f in DATE_FIELDS) {
            val iso = card[f]
            if (iso.isNullOrEmpty() || born.none { dateIs(iso, it) }) continue
            val own = labelled(text, f)
            if (own.any { dateIs(iso, it.second) }) continue
            val found = linkedMapOf<String, String>()
            for ((words, d) in own) { val x = iso(d); if (x != null && born.none { dateIs(x, it) }) found[x] = words }
            card[f] = if (found.size == 1) found.keys.first() else null
            changed[f] = card[f]?.let { found[it] }
        }
        return changed
    }

    val DATE_FIELDS = listOf("issue_date", "expiry_date", "due_date")
}
