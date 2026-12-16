package app.era.consent

/**
 * One switch per purpose (PLAN.md §8D, R6.10). Nothing runs before its switch is on, and withdrawing a
 * purpose deletes its data. [needs] lists purposes that must be on first; withdrawing one of those also
 * withdraws this one.
 */
enum class Purpose(val key: String, val group: Group, val needs: List<String> = emptyList()) {
    SAVES("saves", Group.WATCHING),
    MEDIA("media", Group.WATCHING),
    NOTIFICATIONS("notifications", Group.WATCHING),
    APP_USAGE("app_usage", Group.WATCHING),
    IMPORTS("imports", Group.WATCHING),
    /** Tap to scan (R10.1): replaces the always-on screen reader and typed searches. */
    SCAN("scan", Group.WATCHING, listOf("saves")),
    /** A long-press on the bubble also records the reel's sound, never the microphone (reel pipeline design §7). */
    SCAN_SOUND("scan_sound", Group.WATCHING, listOf("scan")),
    /** The screenshots folder you pick (R9.6). */
    SCREENSHOTS("screenshots", Group.WATCHING),
    /** ERA's browser reads saved links (R10.4). */
    READ_LINKS("read_links", Group.WATCHING, listOf("saves")),
    /** Documents in folders you pick, and photos (R10.5). */
    FILES("files", Group.WATCHING),
    PHOTOS("photos", Group.WATCHING),
    CONTEXT_WALLET("context_wallet", Group.HELPING),
    VAULT("vault", Group.HELPING, listOf("context_wallet")),
    TREES("trees", Group.HELPING),
    TASKS("tasks", Group.HELPING),
    PAYMENTS("payments", Group.HELPING, listOf("tasks", "vault")),
    FEED("feed", Group.HELPING),
    AUTOMATIONS("automations", Group.HELPING),
    ROUTINES("routines", Group.HELPING, listOf("automations"));

    enum class Group { WATCHING, HELPING }

    companion object {
        fun of(key: String): Purpose? = entries.firstOrNull { it.key == key }
        /** Every purpose that (directly or not) needs [p]; withdrawn together with it. */
        fun dependents(p: Purpose): Set<Purpose> {
            val out = mutableSetOf<Purpose>()
            var frontier = setOf(p.key)
            while (frontier.isNotEmpty()) {
                val next = entries.filter { q -> q.needs.any { it in frontier } && q !in out }.toSet()
                out += next
                frontier = next.map { it.key }.toSet()
            }
            return out
        }
    }
}
