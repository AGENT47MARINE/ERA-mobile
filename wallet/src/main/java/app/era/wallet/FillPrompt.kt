package app.era.wallet

import org.json.JSONObject

/**
 * The filler's request and the parsing of its reply (desktop FILL_SYSTEM / FILL_SCHEMA): quote first, then value,
 * under a strict JSON schema. Used once a filler model is on the phone; until then the rules reader reads.
 * The filler is the one model that reads vault documents in full; its reply is checked by [Verifier] and never logged.
 */
object FillPrompt {
    val SYSTEM = """You read one of the owner's documents and decide whether it belongs in their wallet: the important papers of a life (identity cards, insurance policies, bank and tax papers, loans, agreements, property and vehicle papers, offer letters, degrees, tickets and visas, medical records, invoices with warranty, subscriptions and bills with due dates). Ordinary notes, code, articles, manuals, blank forms, samples, templates and marketing are not important.
If it is important, fill each field in two steps: quote = the exact words copied from the document that state it (one line at most, character for character, in the document's language), then value = the field taken from that quote. If the document does not state a field, leave both empty. Never guess.
type: aadhaar, pan, passport, driving_licence, voter_id for those cards; health_insurance for health or medical insurance and insurance_policy for any other insurance (car, bike, life, home); subscription for a bill or subscription with a due date (electricity, phone, internet, gas); warranty_invoice for a purchase invoice or receipt; salary_slip for a payslip; offer_letter for an offer or appointment letter; bank_account for a bank statement, passbook or account letter; rent_agreement for a rent, lease or leave and licence agreement; ticket for a travel ticket or booking.
holder: the one person the document belongs to (the cardholder, the insured, the tenant or licensee, the employee, the passenger, the customer) - never a shop or company, never a role word; issuer: the organisation that issued it; number: the document's own number (policy, ID, account, PNR, invoice, employee or consumer number); amount: the main amount with its currency.
Dates go in value as YYYY-MM-DD, also when the document writes the month in Hindi (जनवरी ... दिसंबर). issue_date: when the document was issued or starts (a date of birth is not an issue date); expiry_date: when a card, policy or agreement ends; due_date: when a payment is due (bills only). Fill each date in one field only.
Copy names and numbers exactly as the document writes them, in its own script: do not translate or transliterate them.
title: a short English name ("HDFC ERGO car insurance", "Rent agreement, Flat 402"). summary: one plain English sentence.
Reply with JSON only."""

    val SCHEMA: String = JSONObject().apply {
        put("type", "object"); put("additionalProperties", false)
        put("required", org.json.JSONArray(listOf("important", "type", "fields", "title", "summary")))
        put("properties", JSONObject().apply {
            put("important", JSONObject().put("type", "boolean"))
            put("type", JSONObject().put("type", "string").put("enum", org.json.JSONArray(CardTypes.ALL.keys.toList())))
            put("fields", JSONObject().apply {
                put("type", "object"); put("additionalProperties", false)
                put("required", org.json.JSONArray(Reading.FIELDS))
                put("properties", JSONObject().apply {
                    for (f in Reading.FIELDS) put(f, JSONObject().put("type", "object").put("additionalProperties", false)
                        .put("required", org.json.JSONArray(listOf("quote", "value")))
                        .put("properties", JSONObject().put("quote", JSONObject().put("type", "string")).put("value", JSONObject().put("type", "string"))))
                })
            })
            put("title", JSONObject().put("type", "string")); put("summary", JSONObject().put("type", "string"))
        })
    }.toString()

    fun prompt(fileName: String, text: String, maxChars: Int = 8000): String = "$SYSTEM\n\nFile: $fileName\n\n${text.take(maxChars)}"

    /** The filler's JSON reply as a [Reading], or null when it is an error or not the expected shape. */
    fun parse(json: String, filler: String): Reading? = runCatching {
        val o = JSONObject(json)
        if (o.has("error")) return null
        val fields = o.optJSONObject("fields") ?: JSONObject()
        Reading(
            important = o.getBoolean("important"),
            type = o.optString("type").ifBlank { null },
            fields = Reading.FIELDS.associateWith { f ->
                val fo = fields.optJSONObject(f)
                FieldReading(fo?.optString("quote").orEmpty(), fo?.optString("value").orEmpty(), fo?.optDouble("conf")?.takeIf { !it.isNaN() })
            },
            title = o.optString("title"), summary = o.optString("summary"),
            importantConf = o.optJSONObject("conf")?.optDouble("important")?.takeIf { !it.isNaN() },
            typeConf = o.optJSONObject("conf")?.optDouble("type")?.takeIf { !it.isNaN() },
            filler = filler)
    }.getOrNull()
}
