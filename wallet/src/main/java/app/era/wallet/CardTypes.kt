package app.era.wallet

/** The desktop's 24 card types: Wallet section, label and importance (used for ranking). */
object CardTypes {
    data class Type(val section: String, val label: String, val importance: Double)

    val ALL: Map<String, Type> = linkedMapOf(
        "aadhaar" to Type("identity", "Aadhaar", 1.0), "pan" to Type("identity", "PAN card", 1.0),
        "passport" to Type("identity", "Passport", 1.0), "driving_licence" to Type("identity", "Driving licence", 0.95),
        "voter_id" to Type("identity", "Voter ID", 0.9), "insurance_policy" to Type("money", "Insurance policy", 0.9),
        "health_insurance" to Type("health", "Health insurance", 0.9), "bank_account" to Type("money", "Bank account", 0.85),
        "tax" to Type("money", "Tax papers", 0.85), "loan" to Type("commitments", "Loan or EMI", 0.85),
        "salary_slip" to Type("work", "Salary slip", 0.7), "offer_letter" to Type("work", "Offer or appointment letter", 0.85),
        "education" to Type("work", "Degree or marksheet", 0.8), "resume" to Type("work", "Resume", 0.6),
        "rent_agreement" to Type("home", "Rent or lease agreement", 0.9), "property" to Type("home", "Property papers", 0.9),
        "vehicle" to Type("home", "Vehicle papers", 0.85), "warranty_invoice" to Type("home", "Invoice or warranty", 0.6),
        "medical" to Type("health", "Medical record", 0.75), "ticket" to Type("travel", "Ticket or booking", 0.65),
        "visa" to Type("travel", "Visa", 0.9), "subscription" to Type("commitments", "Subscription or bill", 0.5),
        "certificate" to Type("work", "Certificate", 0.6), "other" to Type("other", "Other", 0.3),
    )

    /** Wallet sections in screen order (PLAN.md §12). */
    val SECTIONS = linkedMapOf("identity" to "Identity", "money" to "Money and insurance", "health" to "Health",
        "home" to "Home and assets", "work" to "Work and study", "travel" to "Tickets and bookings", "commitments" to "Commitments")

    fun label(type: String) = ALL[type]?.label ?: type
    fun section(type: String) = ALL[type]?.section ?: "other"

    /** Cheap signals per type: words in a document that suggest that kind of card (desktop _SIGNALS, plus Hindi bills). */
    val SIGNALS: Map<String, Regex> = mapOf(
        "aadhaar" to "aadhaa?r|आधार|unique identification|uidai",
        "pan" to """\bpan\b|permanent account number|income tax department|आयकर""",
        "passport" to "passport|पासपोर्ट",
        "driving_licence" to """driving licen[cs]e|\bdl\b|ड्राइविंग""",
        "voter_id" to """voter|election commission|epic\b|मतदाता""",
        "insurance_policy" to "policy (?:no|number)|period of insurance|sum insured|premium|insurance",
        "health_insurance" to "health insurance|mediclaim|cashless",
        "bank_account" to "account (?:no|number)|ifsc|passbook|cheque|bank statement|statement of account",
        "tax" to """form ?16|\bitr\b|income tax return|26as|tds certificate""",
        "loan" to """\bemi\b|loan account|sanction letter|repayment schedule""",
        "salary_slip" to "pay ?slip|salary slip|earnings and deductions|net pay",
        "offer_letter" to """offer letter|appointment letter|cost to company|\bctc\b|joining date|date of joining""",
        "education" to "marksheet|mark sheet|degree|transcript|grade card|provisional certificate",
        "resume" to """\bresume\b|curriculum vitae|\bcv\b""",
        "rent_agreement" to "leave and licen[cs]e|rent agreement|rental agreement|lease deed|tenancy|किराया",
        "property" to "sale deed|property tax|khata|registry|allotment letter",
        "vehicle" to """registration certificate|\brc\b|chassis|engine no|vehicle""",
        "warranty_invoice" to "tax invoice|warranty|guarantee card|gstin",
        "medical" to "prescription|diagnosis|lab report|discharge summary|blood test",
        "ticket" to """\bpnr\b|boarding pass|e-?ticket|itinerary|booking (?:id|reference)""",
        "visa" to """\bvisa\b|immigration""",
        "subscription" to """subscription|renewal notice|bill (?:no|number|date)|due date|electricity bill|बिजली|बिल|अंतिम तिथि""",
        "certificate" to "certificate|certified that",
    ).mapValues { Regex(it.value, RegexOption.IGNORE_CASE) }

    /** Words that mark a sample, template or blank form: never a card (the filler prompt says the same). */
    val NOT_REAL = Regex("""specimen|for illustration only|\btemplate\b""", RegexOption.IGNORE_CASE)
}
