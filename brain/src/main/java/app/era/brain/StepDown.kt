package app.era.brain

/**
 * ERA measures itself (R9.11): over the load limit two days running, the highest watching rung that is on gets paused.
 * Paused, never withdrawn: withdrawing would delete what it gathered.
 */
object StepDown {
    data class Load(val cpuSeconds: Double, val wakes: Double)

    const val CPU_LIMIT = 600.0
    const val WAKE_LIMIT = 96.0
    /** Highest (costliest) first. Imports are one-off, so not a rung. */
    val LADDER = listOf("ocr", "notification", "media", "usage")

    fun over(l: Load) = l.cpuSeconds > CPU_LIMIT || l.wakes > WAKE_LIMIT

    /**
     * [days]: oldest first, the last two are checked. [on]: sources that are on (consented, not paused). At most one
     * step per [today] ([lastDay] = the day of the last step), and never a rung already [stepped] down: if you turned
     * it back on, that stands.
     */
    fun decide(days: List<Load>, on: List<String>, stepped: Set<String> = emptySet(), lastDay: Long? = null, today: Long? = null): String? {
        if (today != null && lastDay == today) return null
        if (days.size < 2 || !days.takeLast(2).all { over(it) }) return null
        return LADDER.firstOrNull { it in on && it !in stepped }
    }
}
