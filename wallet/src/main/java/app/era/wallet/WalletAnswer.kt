package app.era.wallet

import java.time.LocalDate

/**
 * Wallet questions in Ask ("when does my car insurance expire?"), answered by code from a card's checked fields:
 * no model writes the sentence, so it can't state a date the card doesn't hold. Numbers are always masked.
 */
object WalletAnswer {
    data class Answer(val text: String, val cards: List<CardView>)

    private val I = RegexOption.IGNORE_CASE
    private val TYPE_WORDS: Map<String, Regex> = mapOf(
        "aadhaar" to """aadhaa?r|adhar|आधार|\buid\b""", "pan" to """\bpan\b|पैन""", "passport" to "passport|पासपोर्ट",
        "driving_licence" to """licen[cs]e|\bdl\b|driving""", "voter_id" to """voter|\bepic\b|मतदाता""",
        "insurance_policy" to """insurance|policy|बीमा|\blic\b""", "health_insurance" to """health|mediclaim|medical insurance|insurance|स्वास्थ्य""",
        "bank_account" to """bank|account|ifsc|खाता""", "subscription" to """\bbill\b|electricity|बिजली|subscription|internet|broadband|postpaid|\bgas\b""",
        "rent_agreement" to """\brent\b|lease|agreement|किराया|tenant|landlord""", "ticket" to """ticket|\bpnr\b|train|flight|booking|trip""",
        "salary_slip" to """salary|payslip|pay slip""", "offer_letter" to """offer|joining|\bctc\b|appointment""",
        "warranty_invoice" to """invoice|warranty|receipt|guarantee""", "vehicle" to """\brc\b|registration certificate""",
        "loan" to """loan|\bemi\b""", "visa" to """\bvisa\b""", "tax" to """form ?16|\bitr\b|tax""",
    ).mapValues { Regex(it.value, I) }

    private val ASK = linkedMapOf(
        "expiry" to Regex("""expir|renew|valid|validity|\bends?\b|end date|समाप्त|ख़त्म|खत्म""", I),
        "due" to Regex("""\bdue\b|pay by|last date|when (?:do|should|must) i pay|अंतिम|भुगतान""", I),
        "issue" to Regex("""issued|issue date|start|since|when did|जारी""", I),
        "number" to Regex("""number|\bno\b\.?|\bid\b|नंबर|संख्या""", I),
        "amount" to Regex("""how much|amount|premium|\brent\b|salary|fare|cost|price|kitna|कितना|कितनी""", I),
        "holder" to Regex("""whose|holder|in (?:whose|the) name|name on""", I),
    )
    private val STOP = setOf("when", "what", "does", "will", "the", "my", "is", "of", "for", "and", "do", "i", "me", "show", "tell",
        "card", "kab", "hai", "mera", "meri", "mere", "number", "date", "expire", "expires", "due", "how", "much")

    private fun score(c: CardView, q: String, words: List<String>): Int {
        var s = 0
        if (TYPE_WORDS[c.type]?.containsMatchIn(q) == true) s += 2
        val hay = Text.norm("${c.title} ${c.issuer.orEmpty()} ${CardTypes.label(c.type)}")
        s += words.count { Text.norm(it).let { w -> w.length >= 3 && w in hay } }
        return s
    }

    /** Null when no card fits the question: the caller says the Wallet has nothing on it. */
    fun answer(question: String, cards: List<CardView>, today: LocalDate): Answer? {
        val live = cards.filter { it.status != "rejected" }
        val words = question.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotBlank() && it !in STOP }
        val scored = live.map { it to score(it, question, words) }.filter { it.second > 0 }
        val top = scored.maxOfOrNull { it.second } ?: return null
        val hits = scored.filter { it.second == top }.map { it.first }.take(3)
        val ask = ASK.entries.firstOrNull { it.value.containsMatchIn(question) }?.key
        val text = hits.joinToString("\n") { sentence(it, ask, today) }
        return Answer(text, hits)
    }

    private fun name(c: CardView) = "your ${c.title.replaceFirstChar { it.lowercase() }}" + (c.issuer?.let { " from $it" } ?: "")

    private fun on(iso: String, today: LocalDate) = "${CardView.show(iso)} (${CardView.inDays(LocalDate.parse(iso), today)})"

    fun sentence(c: CardView, ask: String?, today: LocalDate): String {
        val n = name(c).replaceFirstChar { it.uppercase() }
        val s = when (ask) {
            "expiry" -> c.expiryDate?.let { "$n ${if (LocalDate.parse(it) < today) "expired" else "expires"} on ${on(it, today)}." }
                ?: c.dueDate?.let { "$n is due on ${on(it, today)}." } ?: "$n doesn't show an expiry date."
            "due" -> c.dueDate?.let { "$n is due on ${on(it, today)}." }
                ?: c.expiryDate?.let { "$n expires on ${on(it, today)}." } ?: "$n doesn't show a due date."
            "issue" -> c.issueDate?.let { "$n was issued on ${CardView.show(it)}." } ?: "$n doesn't show when it was issued."
            "number" -> c.numberMasked?.let { "The number on ${name(c)} is $it. Open the card and tap Show to see it in full." }
                ?: "$n doesn't show a number."
            "amount" -> c.amount?.let { "The amount on ${name(c)} is $it." } ?: "$n doesn't show an amount."
            "holder" -> c.holder?.let { "$n is in the name of $it." } ?: "$n doesn't name its holder."
            else -> buildList {
                c.holder?.let { add("in the name of $it") }
                c.numberMasked?.let { add("number $it") }
                c.expiryDate?.let { add("expires ${on(it, today)}") }
                c.dueDate?.let { add("due ${on(it, today)}") }
                c.amount?.let { add("amount $it") }
            }.let { parts -> if (parts.isEmpty()) "$n is in your Wallet." else "$n: ${parts.joinToString(", ")}." }
        }
        return if (c.status == "review") "$s It isn't checked yet: open the card to confirm it." else s
    }
}
