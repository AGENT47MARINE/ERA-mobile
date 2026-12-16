package app.era.wallet

/**
 * Reads a document without any model: the type from cheap signals, and each field from the line that labels it
 * ("Policy No:", "Valid Till", "Consumer Name:", "अंतिम तिथि:"), quoting that line as evidence. It is the reader
 * until the filler model is on the phone (PLAN.md R6.5), and its readings go through the same checks. It never
 * gives a confidence, so every card it makes is "Check" until you confirm it.
 */
object RuleReader {
    const val NAME = "rules"

    private val STRONG = mapOf("AADHAAR" to "aadhaar", "PAN" to "pan", "PASSPORT" to "passport", "IFSC" to "bank_account",
        "BANK_ACCOUNT" to "bank_account", "VEHICLE" to "vehicle", "GSTIN" to "warranty_invoice")
    private val I = RegexOption.IGNORE_CASE

    /** The most likely type, or null when nothing suggests a wallet document. */
    fun type(text: String): String? {
        val head = text.take(3000)
        val score = CardTypes.SIGNALS.mapValues { (_, rx) -> rx.findAll(head).count().toDouble() }.toMutableMap()
        for (s in Identifiers.detect(head)) {
            val t = STRONG[s.type] ?: continue
            if (s.type == "AADHAAR" && !s.validated) continue
            score[t] = (score[t] ?: 0.0) + 2
        }
        // the specific kind wins over the general one when both are named
        if ((score["health_insurance"] ?: 0.0) > 0) score["health_insurance"] = maxOf(score["health_insurance"]!!, (score["insurance_policy"] ?: 0.0) + 0.5)
        if ((score["rent_agreement"] ?: 0.0) > 0) score["subscription"] = 0.0      // "किराया" bills are rent, not utilities
        val best = score.filterValues { it > 0 }.maxWithOrNull(compareBy({ it.value }, { CardTypes.ALL[it.key]?.importance ?: 0.0 }))
        return best?.key
    }

    private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    // -- numbers -----------------------------------------------------------------------------------------------------
    private const val NUM_TOKEN = """[A-Z0-9/\-]*\d[A-Z0-9/\-]*"""
    private val NUMBER_LABEL = Regex(
        """(?i:\b(?:policy|account|a/c|consumer|customer|ca|invoice|bill|pnr|booking|employee|emp|registration|reg|licen[cs]e|dl|loan|""" +
            """reference|ref|certificate|roll|enrol?ment|member|uan|ticket|order|receipt|folio|card|epic)\b\.?\s*""" +
            """(?:no\b\.?|number|num|id|#|code)?\s*[:.\-]?\s*|(?:उपभोक्ता|खाता|पॉलिसी|बिल|ग्राहक)\s*(?:संख्या|नंबर|क्रमांक)\s*[:\-]?\s*|pnr\s*[:\-]?\s*)""" +
            """(?<num>$NUM_TOKEN(?: $NUM_TOKEN)*)""")

    private fun number(type: String, text: String): FieldReading? {
        val idType = mapOf("aadhaar" to "AADHAAR", "pan" to "PAN", "passport" to "PASSPORT")[type]
        if (idType != null) {
            val s = Identifiers.detect(text).firstOrNull { it.type == idType && (idType != "AADHAAR" || it.validated) } ?: return null
            return FieldReading(lineAt(text, s.start), s.text)
        }
        for (ln in lines(text)) {
            val m = NUMBER_LABEL.toPattern().matcher(ln)
            while (m.find()) {
                val n = m.group("num").trim()
                if (n.count(Char::isDigit) >= 4 && Dates.parse(n)?.takeIf { n.length <= 10 } == null) return FieldReading(ln, n)
            }
        }
        return null
    }

    private fun lineAt(text: String, pos: Int): String {
        val start = text.lastIndexOf('\n', pos - 1) + 1
        val end = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
        return text.substring(start, end).trim()
    }

    // -- the holder --------------------------------------------------------------------------------------------------
    private const val PERSON = """[\p{L}\p{M}.']+(?: [\p{L}\p{M}.']+){0,5}"""
    private val NOT_NAME_LABEL = Regex("""father|mother|husband|spouse|nominee|guardian|place|branch|bank|company|employer|course|item|train|vehicle|plan|पिता|माता|पति""", I)
    private val HOLDER_LABEL = Regex(
        """(?<label>(?i:(?:account\s+holder|policy\s*holder|customer|consumer|employee|candidate|student|passenger|applicant|card\s*holder|member)(?:'s)?\s+name|""" +
            """name\s+of\s+(?:the\s+)?(?:insured|employee|candidate|holder|account\s+holder)|insured(?:\s+person)?|proposer|policy\s*holder|passenger|tenant|""" +
            """licensee|lessee|name(?!\s+of\b)|dear)|[\p{L}\p{M} ]{0,20}नाम)\s*(?:\(s\))?\s*[:\-,]?\s*(?<name>$PERSON)?\s*[,(]?""")
    private val PARTY = Regex("""(?<name>[^()\n,:]{2,60}?)\s*\((?i:licensee|tenant|lessee|किरायेदार)\)""")
    private val LEAD_WORDS = Regex("""^(?:.*\b(?:between|and|by)\s+|.*\s(?:और|तथा)\s+)""", I)
    private val NAME_LINE = Regex("""^[\p{L}\p{M}.']+(?: [\p{L}\p{M}.']+){1,4}$""")
    private val NOT_A_PERSON = Regex("""\d|government|india|authority|department|republic|ltd|limited|bank|insurance|card|account|income|tax|""" +
        """statement|male|female|सरकार|प्राधिकरण|भारत""", I)

    private fun cleanName(s: String?): String? = s?.trim()?.trimEnd('.', ',')?.takeIf { n ->
        n.length >= 3 && !NOT_A_PERSON.containsMatchIn(n) && n.split(' ').size <= 5 && !n.contains("__")
    }

    private fun holder(type: String, text: String): FieldReading? {
        val ls = lines(text)
        if (type == "passport") {
            val sur = ls.firstNotNullOfOrNull { Regex("""(?i:surname)\s*[:\-]?\s*($PERSON)""").find(it)?.let { m -> it to m.groupValues[1] } }
            val given = ls.firstNotNullOfOrNull { Regex("""(?i:given\s+name(?:\(s\))?)\s*[:\-]?\s*($PERSON)""").find(it)?.let { m -> it to m.groupValues[1] } }
            if (sur != null && given != null) return FieldReading(given.first, "${given.second} ${sur.second}")
        }
        if (type == "rent_agreement") PARTY.find(text)?.let { m ->
            cleanName(m.groups["name"]!!.value.replace(LEAD_WORDS, ""))?.let { return FieldReading(lineAt(text, m.range.first), it) }
        }
        for ((i, ln) in ls.withIndex()) {
            val m = HOLDER_LABEL.toPattern().matcher(ln)
            while (m.find()) {
                val before = ln.substring(0, m.start("label"))
                if (NOT_NAME_LABEL.containsMatchIn(m.group("label")) || NOT_NAME_LABEL.containsMatchIn(before.takeLast(20))) continue
                val name = cleanName(m.group("name"))
                if (name != null) return FieldReading(ln, name)
                // "Name" alone on its line, the name on the next (PAN cards)
                if (ln.substring(m.end()).isBlank() && i + 1 < ls.size && NAME_LINE.matches(ls[i + 1]))
                    cleanName(ls[i + 1])?.let { return FieldReading(ls[i + 1], it) }
            }
        }
        if (type in setOf("aadhaar", "voter_id", "driving_licence")) {
            // a bare name line just above the date of birth or gender line (Aadhaar's front)
            val at = ls.indexOfFirst { Dates.hasLabel("birth", it) || Regex("""(?i)\bgender\b|\bsex\b|लिंग""").containsMatchIn(it) }
            if (at > 0 && NAME_LINE.matches(ls[at - 1])) cleanName(ls[at - 1])?.let { return FieldReading(ls[at - 1], it) }
        }
        return null
    }

    // -- the issuer --------------------------------------------------------------------------------------------------
    private val KNOWN_ISSUER = linkedMapOf(
        "aadhaar" to Regex("""unique identification authority of india|भारतीय विशिष्ट पहचान प्राधिकरण""", I),
        "pan" to Regex("income tax department", I),
        "passport" to Regex("republic of india", I),
        "voter_id" to Regex("election commission of india", I))
    private val ISSUED_BY = Regex("""(?i:issued\s+by)\s*[:\-]?\s*(?<org>[^\n,]{3,60})""")
    private val ORG = Regex("""\b(?:ltd|limited|bank|insurance|assurance|power|electricity|technologies|pvt|corporation|board|""" +
        """authority|company|services|solutions|telecom|airtel|jio|irctc|railways?|airlines?|university|hospital|finance)\b""", I)
    private val DOC_WORDS = Regex("""^(?:tax invoice|invoice|electricity bill|bill|receipt|statement.*|payslip.*|policy schedule|.*\bagreement\b.*)$""", I)
    private val TRAILING_DOC = Regex("""\s+(?:electronic reservation slip.*|private car.*|policy schedule.*|-.*)$""", I)

    private fun issuer(type: String, text: String): FieldReading? {
        KNOWN_ISSUER[type]?.find(text)?.let { return FieldReading(lineAt(text, it.range.first), it.value) }
        ISSUED_BY.find(text)?.let { return FieldReading(lineAt(text, it.range.first), it.groups["org"]!!.value.trim()) }
        val ls = lines(text).take(4)
        ls.firstOrNull { ORG.containsMatchIn(it) && !it.contains(':') && it.length <= 70 && !Regex("(?i)\\bform\\b").containsMatchIn(it) }?.let { ln ->
            val org = ln.replace(TRAILING_DOC, "").trim().trimEnd('.')
            val short = if (Regex("(?i)^irctc\\b").containsMatchIn(org)) "IRCTC" else org
            return FieldReading(ln, short)
        }
        // a short name on the first lines, above the document's own kind ("Croma" under "TAX INVOICE")
        ls.firstOrNull { it.length in 3..40 && !DOC_WORDS.matches(it) && !it.contains(':') && it.split(' ').size <= 4 &&
            !it.any(Char::isDigit) && it.first().isUpperCase() && CardTypes.SIGNALS.values.none { rx -> rx.containsMatchIn(it) } }
            ?.let { return FieldReading(it, it) }
        return null
    }

    // -- dates -------------------------------------------------------------------------------------------------------
    private val ISSUE_LIKE = Regex("""(?i:(?:bill|invoice|booking|pay|statement|policy|issue|letter)\s+date|^date|दिनांक|बिल\s+तिथि)\s*[:\-]?\s*(?<date>${Dates.TOKEN})""")
    private val RANGE = Regex("""(?<from>${Dates.TOKEN})\s*(?i:to|till|until|upto|-|–|से)\s*(?<to>${Dates.TOKEN})""")
    private val NOT_ISSUE = Regex("""birth|joining|due|expir|valid|जन्म|अंतिम""", I)

    private fun dates(type: String, text: String): Map<String, FieldReading> {
        val out = mutableMapOf<String, FieldReading>()
        for (f in Dates.DATE_FIELDS) Dates.labelled(text, f).firstOrNull()?.let { (words, d) ->
            Dates.iso(d)?.let { out[f] = FieldReading(words, it) }
        }
        if (type !in setOf("ticket", "warranty_invoice", "salary_slip", "subscription", "offer_letter")) {
            for (ln in lines(text)) {
                val m = RANGE.toPattern().matcher(ln)
                if (!m.find() || Dates.hasLabel("birth", ln)) continue
                val a = Dates.iso(m.group("from")); val b = Dates.iso(m.group("to"))
                if (a != null && b != null && a < b) {
                    if ("issue_date" !in out) out["issue_date"] = FieldReading(ln, a)
                    if ("expiry_date" !in out) out["expiry_date"] = FieldReading(ln, b)
                    break
                }
            }
        }
        if ("issue_date" !in out) for (ln in lines(text)) {
            val m = ISSUE_LIKE.toPattern().matcher(ln)
            if (m.find() && !NOT_ISSUE.containsMatchIn(ln.substring(0, m.start("date")))) { Dates.iso(m.group("date"))?.let { out["issue_date"] = FieldReading(ln, it) }; break }
        }
        return out
    }

    // -- the amount --------------------------------------------------------------------------------------------------
    private val AMOUNT_LABELS = listOf("amount payable|amount due|total amount|grand total|net pay|net salary|total premium|premium|total fare|fare",
        "cost to company|ctc|licence fee|monthly rent|rent|किराया|देय राशि|राशि|total|amount|salary")
        .map { Regex(it, I) }

    private fun amount(text: String): FieldReading? {
        val ls = lines(text)
        for (label in AMOUNT_LABELS) for (ln in ls) {
            val lm = label.find(ln) ?: continue
            Identifiers.detect(ln.substring(lm.range.first), setOf("AMOUNT")).firstOrNull()?.let { return FieldReading(ln, it.text.trim()) }
        }
        return null
    }

    // -- titles ------------------------------------------------------------------------------------------------------
    private fun title(type: String, text: String): String = when {
        type == "insurance_policy" && Regex("""(?i)\b(?:car|motor|private car|two.?wheeler|bike|vehicle)\b""").containsMatchIn(text) -> "Car insurance"
        type == "insurance_policy" && Regex("""(?i)\blife\b""").containsMatchIn(text) -> "Life insurance"
        type == "subscription" && Regex("""(?i)electricity|बिजली""").containsMatchIn(text) -> "Electricity bill"
        type == "subscription" && Regex("""(?i)\bgas\b""").containsMatchIn(text) -> "Gas bill"
        type == "subscription" && Regex("""(?i)broadband|internet|fibre|wifi""").containsMatchIn(text) -> "Internet bill"
        type == "subscription" && Regex("""(?i)mobile|postpaid|prepaid""").containsMatchIn(text) -> "Phone bill"
        type == "ticket" && Regex("""(?i)train|irctc|rail""").containsMatchIn(text) -> "Train ticket"
        type == "ticket" && Regex("""(?i)boarding pass|flight|airline""").containsMatchIn(text) -> "Flight ticket"
        type == "rent_agreement" -> "Rent agreement"
        else -> CardTypes.label(type)
    }

    fun read(text: String): Reading {
        val type = type(text)
        // a blank form (several "______" to fill in) or a specimen is not a document of yours
        val blanks = Regex("_{4,}").findAll(text).count() >= 2
        if (type == null || blanks || CardTypes.NOT_REAL.containsMatchIn(text)) return Reading(important = false, type = null, filler = NAME)
        val f = mutableMapOf<String, FieldReading>()
        holder(type, text)?.let { f["holder"] = it }
        issuer(type, text)?.let { f["issuer"] = it }
        number(type, text)?.let { f["number"] = it }
        f += dates(type, text)
        amount(text)?.let { f["amount"] = it }
        return Reading(important = true, type = type, fields = f, title = title(type, text), filler = NAME)
    }
}
