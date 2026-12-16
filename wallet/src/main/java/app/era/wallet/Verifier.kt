package app.era.wallet

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * From a reading to a card, or to nothing (desktop engine/cards.py `finalize` and `verify`). Code decides what is
 * kept: the quote must be in the document and the value in the quote; identity numbers must be well-formed; dates
 * must be written in the document; a date the document labels as a date of birth is never a card date.
 */
object Verifier {
    data class Calibration(val accept: Double = 0.9, val drop: Double = 0.35)

    const val IMPORTANT_FLOOR = 0.5
    const val TYPE_FLOOR = 0.5
    private val ID_TYPES = mapOf("aadhaar" to "AADHAAR", "pan" to "PAN", "passport" to "PASSPORT")
    private val ID_PATTERNS = mapOf(
        "voter_id" to Regex("""\b[A-Z]{3}\d{7}\b"""),
        "driving_licence" to Regex("""\b[A-Z]{2}[- ]?\d{2}[- ]?(?:19|20)\d{2}\d{7}\b"""))
    private val NEEDS_MONEY_OR_NUMBER = setOf("warranty_invoice", "ticket", "subscription", "salary_slip", "loan")

    private fun digits(s: String) = s.replace(Regex("""[.,]00\b"""), "").filter(Char::isDigit)

    fun quoteInText(quote: String, textNorm: String) = Text.norm(quote).let { it.length >= 3 && it in textNorm }

    fun valueInQuote(field: String, value: String, quote: String): Boolean {
        if (value.isBlank() || quote.isBlank()) return false
        if (field in Dates.DATE_FIELDS) return Dates.iso(value)?.let { Dates.grounded(it, quote) } ?: false
        if (field == "amount") return digits(value).let { it.length >= 2 && it in quote.filter(Char::isDigit) }
        val q = Text.norm(quote); val v = Text.norm(value)
        if (Text.grounded(value, q) || (v.length >= 2 && v in q)) return true
        val words = value.split(Regex("[\\s,]+")).map(Text::norm).filter { it.length >= 2 }
        return words.size >= 2 && words.all { it in q }
    }

    fun valueInDocument(field: String, value: String, text: String, textNorm: String): Boolean = when {
        field in Dates.DATE_FIELDS -> Dates.iso(value)?.let { Dates.grounded(it, text) } ?: false
        field == "amount" -> digits(value).let { it.length >= 3 && it in text.filter(Char::isDigit) }
        else -> Text.grounded(value, textNorm) || (field == "holder" && Text.wordsGrounded(value, textNorm))
    }

    fun finalize(r: Reading, text: String, cal: Calibration = Calibration()): Outcome {
        val t = r.type
        if (!r.important || t == null || t !in CardTypes.ALL || t == "other") return Outcome(null, "not important")
        if (r.importantConf != null && r.importantConf < IMPORTANT_FLOOR) return Outcome(null, "abstained: unsure it is important")
        val norm = Text.norm(text)
        val review = mutableListOf<String>(); val unsupported = mutableListOf<String>()
        val values = linkedMapOf<String, String?>(); val confidence = linkedMapOf<String, Double>(); val evidence = linkedMapOf<String, String>()
        for (f in Reading.FIELDS) {
            val fr = r.fields[f] ?: FieldReading()
            var value = fr.value.trim(); val quote = fr.quote.trim(); val c = fr.conf
            if (value.isNotEmpty() && (!quoteInText(quote, norm) || !valueInQuote(f, value, quote))) {
                // a quote is not always verbatim (odd spacing, columns): keep the value only if the document states it
                if (valueInDocument(f, value, text, norm)) review += f else { unsupported += f; value = "" }
            }
            if (value.isNotEmpty() && c != null && c < cal.drop) value = ""
            if (value.isNotEmpty() && f in Dates.DATE_FIELDS && Dates.labelled(quote, "birth").any { Dates.dateIs(Dates.iso(value), it.second) }) value = ""
            values[f] = if (f in Dates.DATE_FIELDS) Dates.iso(value) else value
            if (!values[f].isNullOrEmpty()) {
                if (c != null) { confidence[f] = c; if (c < cal.accept) review += f }
                if (quote.isNotEmpty()) evidence[f] = quote.take(200)
            }
        }
        val read = Dates.DATE_FIELDS.associateWith { values[it] }.toMutableMap()
        if (!verify(t, values, text)) return Outcome(null, "failed the checks", unsupported)
        for ((f, words) in Dates.birthDateOut(read, text)) {
            confidence.remove(f); evidence.remove(f)
            if (!values[f].isNullOrEmpty() && words != null) { evidence[f] = words; review += f }
        }
        confidence.keys.retainAll { !values[it].isNullOrEmpty() }
        evidence.keys.retainAll { !values[it].isNullOrEmpty() }
        val unsure = (r.typeConf != null && r.typeConf < TYPE_FLOOR) || r.importantConf == null   // no confidence: you check it
        val status = if (review.isNotEmpty() || unsure) "review" else "auto"
        val fields = values.filterValues { !it.isNullOrEmpty() }.mapValues { it.value!! }
        val check = if (r.importantConf == null) fields.keys.toList() else review.distinct()
        return Outcome(Card(t, r.title.ifBlank { CardTypes.label(t) }, r.summary, fields, status, confidence, evidence, r.filler, check), status, unsupported)
    }

    /** Deterministic checks; cleans [card] in place (fields the document doesn't state are emptied). False = no card. */
    fun verify(type: String, card: MutableMap<String, String?>, text: String): Boolean {
        val norm = Text.norm(text)
        for (f in listOf("holder", "issuer", "number", "amount")) {
            val v = card[f]
            if (!v.isNullOrEmpty() && !Text.grounded(v, norm) && !(f == "holder" && Text.wordsGrounded(v, norm))) card[f] = ""
        }
        for (f in Dates.DATE_FIELDS) if (!card[f].isNullOrEmpty() && !Dates.grounded(card[f], text)) card[f] = null
        when {
            type in ID_TYPES -> {
                var found = Identifiers.detect(text.take(20000)).filter { it.type == ID_TYPES[type] }
                if (type == "aadhaar") found = found.filter { it.validated }
                if (found.isEmpty()) return false
                if (card["number"].isNullOrEmpty()) card["number"] = found[0].text
            }
            type in ID_PATTERNS -> {
                val m = ID_PATTERNS.getValue(type).find(text) ?: return false
                if (card["number"].isNullOrEmpty()) card["number"] = m.value
            }
            type in NEEDS_MONEY_OR_NUMBER -> {
                val money = !card["amount"].isNullOrEmpty() || !card["number"].isNullOrEmpty()
                if (!money || Dates.DATE_FIELDS.all { card[it].isNullOrEmpty() }) return false
            }
            else -> if (listOf("holder", "issuer", "number", "issue_date", "expiry_date", "due_date").count { !card[it].isNullOrEmpty() } < 2) return false
        }
        Dates.birthDateOut(card, text)
        return true
    }

    /** `ABCPK1234F` → `••••••234F`: the last four letters or digits (two for short numbers), spaces kept. */
    fun mask(number: String): String {
        val s = number.trim().replace(Regex("\\s+"), " ")
        val keep = if (s.count(Char::isLetterOrDigit) > 6) 4 else 2
        var seen = 0
        return s.reversed().map { ch -> if (ch.isLetterOrDigit()) { seen++; if (seen <= keep) ch else '•' } else ch }.joinToString("").reversed()
    }

    /** Evidence words with the card's number masked as on the card, and any other run of 5+ digits down to its last two. */
    fun maskIn(quote: String, number: String?): String {
        var q = quote
        if (!number.isNullOrBlank()) {
            val alnum = number.filter(Char::isLetterOrDigit)
            if (alnum.length >= 4) q = Regex(alnum.map { Regex.escape(it.toString()) }.joinToString("[\\s\\-/.]?"), RegexOption.IGNORE_CASE)
                .replace(q) { mask(it.value) }
        }
        return Regex("""(?<!\d)\d{5,}(?!\d)""").replace(q) { m -> "•".repeat(m.value.length - 2) + m.value.takeLast(2) }
    }

    /** Ranking in the Wallet: importance, +0.1 for a number, up to +0.3 for a date 0–90 days away. */
    fun score(card: Card, today: LocalDate): Double {
        var s = (CardTypes.ALL[card.type] ?: CardTypes.ALL.getValue("other")).importance + if (card["number"] != null) 0.1 else 0.0
        for (k in listOf("expiry_date", "due_date")) card[k]?.let { d ->
            val days = ChronoUnit.DAYS.between(today, LocalDate.parse(d))
            if (days in 0..90) s += 0.3 * (1 - days / 90.0)
        }
        return Math.round(s * 1000) / 1000.0
    }
}
