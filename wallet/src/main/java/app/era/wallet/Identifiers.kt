package app.era.wallet

/**
 * Deterministic detectors for Indian identifiers, ported from the desktop's privacy/identifiers.py.
 * Checksum types (Aadhaar's Verhoeff digit, Luhn for payment cards, phone structure) are dropped when the
 * check fails, which removes most random 12- and 16-digit numbers. Passport and bank account numbers count
 * only with a context word shortly before them.
 */
object Identifiers {
    data class Span(val type: String, val start: Int, val end: Int, val text: String, val value: String, val validated: Boolean) {
        fun overlaps(o: Span) = start < o.end && o.start < end
    }

    private val D = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 2, 3, 4, 0, 6, 7, 8, 9, 5), intArrayOf(2, 3, 4, 0, 1, 7, 8, 9, 5, 6),
        intArrayOf(3, 4, 0, 1, 2, 8, 9, 5, 6, 7), intArrayOf(4, 0, 1, 2, 3, 9, 5, 6, 7, 8), intArrayOf(5, 9, 8, 7, 6, 0, 4, 3, 2, 1),
        intArrayOf(6, 5, 9, 8, 7, 1, 0, 4, 3, 2), intArrayOf(7, 6, 5, 9, 8, 2, 1, 0, 4, 3), intArrayOf(8, 7, 6, 5, 9, 3, 2, 1, 0, 4),
        intArrayOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0))
    private val P = arrayOf(
        intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), intArrayOf(1, 5, 7, 6, 2, 8, 3, 0, 9, 4), intArrayOf(5, 8, 0, 3, 7, 9, 6, 1, 4, 2),
        intArrayOf(8, 9, 1, 6, 0, 4, 3, 5, 2, 7), intArrayOf(9, 4, 5, 3, 1, 2, 6, 8, 7, 0), intArrayOf(4, 2, 8, 6, 5, 7, 3, 9, 0, 1),
        intArrayOf(2, 7, 9, 3, 8, 0, 6, 4, 1, 5), intArrayOf(7, 0, 4, 6, 9, 1, 3, 2, 5, 8))
    private val INV = intArrayOf(0, 4, 3, 2, 1, 5, 6, 7, 8, 9)

    fun verhoeffValid(digits: String): Boolean {
        var c = 0
        digits.reversed().forEachIndexed { i, ch -> c = D[c][P[i % 8][ch - '0']] }
        return c == 0
    }

    fun verhoeffCheckDigit(digits: String): Char {
        var c = 0
        digits.reversed().forEachIndexed { i, ch -> c = D[c][P[(i + 1) % 8][ch - '0']] }
        return '0' + INV[c]
    }

    fun luhnValid(digits: String): Boolean = digits.reversed().mapIndexed { i, ch ->
        var n = ch - '0'
        if (i % 2 == 1) { n *= 2; if (n > 9) n -= 9 }
        n
    }.sum() % 10 == 0

    private val PRIORITY = mapOf("GSTIN" to 95, "AADHAAR" to 90, "PAN" to 90, "CARD" to 85, "IFSC" to 85, "EMAIL" to 80, "UPI" to 80,
        "PHONE" to 75, "PASSPORT" to 70, "BANK_ACCOUNT" to 70, "VEHICLE" to 60, "AMOUNT" to 50)

    private val RE: Map<String, Regex> = linkedMapOf(
        "EMAIL" to Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}"""),
        "UPI" to Regex("""(?<![\w.@])[A-Za-z0-9][A-Za-z0-9._-]{1,255}@[A-Za-z][A-Za-z0-9]{1,63}(?![\w.@])"""),
        "GSTIN" to Regex("""\b\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]\b"""),
        "PAN" to Regex("""\b[A-Z]{3}[ABCFGHJLPT][A-Z]\d{4}[A-Z]\b"""),   // 4th letter: holder type (P person, C company…)
        "AADHAAR" to Regex("""(?<!\d)[2-9]\d{3}[ -]?\d{4}[ -]?\d{4}(?!\d)"""),
        "IFSC" to Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b"""),
        "CARD" to Regex("""(?<!\d)(?:\d[ -]?){12,18}\d(?!\d)"""),
        "PHONE" to Regex("""(?<![\d+])(?:\+?91[\s-]?|0)?[6-9]\d{4}[\s-]?\d{5}(?!\d)"""),
        "PASSPORT" to Regex("""\b[A-PR-WY][1-9]\d\s?\d{4}[1-9]\b"""),
        "BANK_ACCOUNT" to Regex("""(?<!\d)\d{9,18}(?!\d)"""),
        "VEHICLE" to Regex("""\b[A-Z]{2}[ -]?\d{1,2}[ -]?[A-Z]{1,3}[ -]?\d{4}\b"""),
        "AMOUNT" to Regex("""(?:₹|\bRs\.?|\bINR|रु\.?)\s?\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s?(?:rupees|रुपये|INR)\b""", RegexOption.IGNORE_CASE),
    )
    private val CONTEXT = mapOf(
        "PASSPORT" to Regex("passport|पासपोर्ट", RegexOption.IGNORE_CASE),
        "BANK_ACCOUNT" to Regex("""a/?c\b|acct|account|खाता|bank""", RegexOption.IGNORE_CASE),
    )

    private fun digits(s: String) = s.filter(Char::isDigit)

    private fun normalise(kind: String, text: String): Pair<String, Boolean> = when (kind) {
        "AADHAAR" -> digits(text).let { it to (it.length == 12 && verhoeffValid(it)) }
        "CARD" -> digits(text).let { it to (it.length in 13..19 && luhnValid(it)) }
        "PHONE" -> digits(text).let { d ->
            val n = if (d.length == 12 && d.startsWith("91")) d.drop(2) else if (d.length == 11 && d.startsWith("0")) d.drop(1) else d
            n to (n.length == 10 && n[0] in "6789")
        }
        "PAN", "IFSC", "GSTIN", "PASSPORT", "VEHICLE" -> text.replace(Regex("[\\s-]"), "").uppercase() to true
        "EMAIL", "UPI" -> text.lowercase() to true
        "AMOUNT" -> (Regex("""\d[\d,]*(?:\.\d{1,2})?""").find(text)?.value?.replace(",", "") ?: text) to true
        else -> text.trim() to true
    }

    /** Identifiers in [text]; overlaps are resolved by priority, then length. */
    fun detect(text: String, types: Set<String>? = null): List<Span> {
        val found = mutableListOf<Span>()
        for ((kind, rx) in RE) {
            if (types != null && kind !in types) continue
            for (m in rx.findAll(text)) {
                val ctx = CONTEXT[kind]
                if (ctx != null && !ctx.containsMatchIn(text.substring(maxOf(0, m.range.first - 40), m.range.first))) continue
                val (value, ok) = normalise(kind, m.value)
                if (kind in setOf("AADHAAR", "CARD", "PHONE") && !ok) continue
                found += Span(kind, m.range.first, m.range.last + 1, m.value, value, ok)
            }
        }
        val kept = mutableListOf<Span>()
        for (s in found.sortedWith(compareBy({ -(PRIORITY[it.type] ?: 0) }, { -(it.end - it.start) }, { it.start })))
            if (kept.none { it.overlaps(s) }) kept += s
        return kept.sortedBy { it.start }
    }
}
