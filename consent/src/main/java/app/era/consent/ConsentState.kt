package app.era.consent

/** What the consent log adds up to: the latest action per purpose wins. Pure, so it is unit-tested. */
data class LogRow(val purpose: String, val action: String, val noticeVersion: Int, val ts: Long)

object ConsentState {
    const val GRANT = "grant"
    const val WITHDRAW = "withdraw"
    const val ERASE = "erase"

    fun granted(rows: List<LogRow>): Set<Purpose> {
        val on = mutableSetOf<Purpose>()
        for (r in rows.sortedBy { it.ts }) {
            val p = Purpose.of(r.purpose) ?: continue
            when (r.action) {
                GRANT -> on += p
                WITHDRAW, ERASE -> on -= p
            }
        }
        return on
    }

    /** Purposes [p] needs that are not on yet; granting is refused until they are. */
    fun missing(p: Purpose, on: Set<Purpose>): List<Purpose> = p.needs.mapNotNull { Purpose.of(it) }.filter { it !in on }
}
