package app.era.wallet

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A card as every screen and Ask see it: the number only masked. */
data class CardView(
    val id: Long, val type: String, val title: String, val holder: String?, val issuer: String?, val numberMasked: String?,
    val issueDate: String?, val expiryDate: String?, val dueDate: String?, val amount: String?, val status: String,
    val check: List<String> = emptyList(), val evidence: Map<String, String> = emptyMap(), val sources: List<String> = emptyList(),
    val filler: String? = null, val placeholder: String? = null,
) {
    val section get() = CardTypes.section(type)
    val hasNumber get() = numberMasked != null

    /** The date that matters next: expiry or due. */
    fun keyDate(): Pair<String, LocalDate>? = listOfNotNull(
        expiryDate?.let { "expires" to LocalDate.parse(it) }, dueDate?.let { "is due" to LocalDate.parse(it) }).minByOrNull { it.second }

    companion object {
        private val FMT = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        fun show(iso: String?): String? = iso?.let { LocalDate.parse(it).format(FMT) }

        fun inDays(d: LocalDate, today: LocalDate): String = ChronoUnit.DAYS.between(today, d).let { n ->
            when { n == 0L -> "today"; n == 1L -> "tomorrow"; n == -1L -> "yesterday"; n > 0 -> "in $n days"; else -> "${-n} days ago" }
        }

        /** "Expires in 12 days", "Due 20 Nov 2026", "Expired": the line on a card's face (desktop keyDate). */
        fun face(c: CardView, today: LocalDate): String? {
            val (verb, d) = c.keyDate() ?: return null
            val n = ChronoUnit.DAYS.between(today, d)
            return when {
                n < 0 && verb == "expires" -> "Expired ${show(d.toString())}"
                n < 0 -> "Was due ${show(d.toString())}"
                n <= 90 -> (if (verb == "expires") "Expires " else "Due ") + inDays(d, today)
                else -> (if (verb == "expires") "Expires " else "Due ") + d.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH))
            }
        }
    }
}
