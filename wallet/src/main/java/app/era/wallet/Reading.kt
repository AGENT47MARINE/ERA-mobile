package app.era.wallet

/** One field as a reader proposed it: the words it was read from, then the value. conf = first-token probability. */
data class FieldReading(val quote: String = "", val value: String = "", val conf: Double? = null)

/** What a reader (the filler model, or the rules reader when no model is on the phone) proposes for one document. */
data class Reading(
    val important: Boolean,
    val type: String?,
    val fields: Map<String, FieldReading> = emptyMap(),
    val title: String = "",
    val summary: String = "",
    val importantConf: Double? = null,
    val typeConf: Double? = null,
    val filler: String,
) {
    companion object {
        val FIELDS = listOf("holder", "issuer", "number", "issue_date", "expiry_date", "due_date", "amount")
    }
}

/** A card that passed every check. Dates are ISO strings. The number is still in clear here: Vault seals it. */
data class Card(
    val type: String,
    val title: String,
    val summary: String,
    val fields: Map<String, String>,
    val status: String,                  // auto | review
    val confidence: Map<String, Double>,
    val evidence: Map<String, String>,   // field -> the words it was read from (masked before storing)
    val filler: String,
    val check: List<String>,             // fields to check
) {
    operator fun get(f: String): String? = fields[f]?.takeIf { it.isNotBlank() }
}

data class Outcome(val card: Card?, val result: String, val unsupported: List<String> = emptyList())
