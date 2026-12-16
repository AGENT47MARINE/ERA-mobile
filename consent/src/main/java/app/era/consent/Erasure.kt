package app.era.consent

/**
 * What withdrawing a purpose deletes (PLAN.md §8D: withdrawal deletes its data). The outside log is kept
 * for a year as the record of what was done (SYSTEM-DESIGN.md §3.1); the consent log is never erased.
 * Items nothing refers to any more are removed afterwards by [ORPHAN_ITEMS].
 */
object Erasure {
    fun statements(p: Purpose): List<String> = when (p) {
        // the profile is built from your saves and your feedback on them: it goes with them
        Purpose.SAVES -> listOf("DELETE FROM cards", "DELETE FROM collections", "DELETE FROM saves", "DELETE FROM events WHERE source = 'share'",
            "DELETE FROM feedback WHERE target_kind = 'save'") + PROFILE + REEL_ORPHANS
        Purpose.MEDIA -> events("media")
        Purpose.NOTIFICATIONS -> events("notification")
        Purpose.APP_USAGE -> events("usage") + "DELETE FROM model_state WHERE name = 'usage.cursor'"
        Purpose.IMPORTS -> events("import")
        // a scan is a save you asked for: withdrawing scans deletes those saves and their cards
        // queued frames and sound (their files are swept after), and what the night read from them, go before the saves
        Purpose.SCAN -> listOf("DELETE FROM media_queue WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')",
            "DELETE FROM reel_reads WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')",
            "DELETE FROM cards WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')",
            "DELETE FROM collections WHERE save_id IN (SELECT id FROM saves WHERE kind = 'scan')",
            "DELETE FROM saves WHERE kind = 'scan'") + events("scan") + "DELETE FROM model_state WHERE name LIKE 'scan.%'" + REEL_ORPHANS
        // cards written with the transcript are rewritten (rules now, the model at night), then the words themselves go
        Purpose.SCAN_SOUND -> listOf("DELETE FROM media_queue WHERE kind = 'sound'",
            "UPDATE jobs SET state = 'pending' WHERE kind = 'card' AND ref_id IN (SELECT save_id FROM reel_reads WHERE transcript IS NOT NULL OR said IS NOT NULL)",
            "UPDATE saves SET status = 'queued' WHERE id IN (SELECT save_id FROM reel_reads WHERE transcript IS NOT NULL OR said IS NOT NULL)",
            "DELETE FROM cards WHERE save_id IN (SELECT save_id FROM reel_reads WHERE transcript IS NOT NULL OR said IS NOT NULL)",
            "UPDATE reel_reads SET transcript = NULL, said = NULL")
        Purpose.SCREENSHOTS -> events("ocr") + "DELETE FROM frame_queue" + "DELETE FROM model_state WHERE name LIKE 'shots.%'"
        Purpose.READ_LINKS -> listOf("UPDATE items SET text_alt = NULL WHERE text_alt LIKE '[page]%'")
        Purpose.FILES -> listOf("DELETE FROM items WHERE app = 'files'", "DELETE FROM phone_files WHERE kind = 'file'",
            "DELETE FROM model_state WHERE name = 'files.folders'")
        Purpose.PHOTOS -> listOf("DELETE FROM items WHERE app = 'photos'", "DELETE FROM phone_files WHERE kind = 'photo'")
        Purpose.CONTEXT_WALLET -> listOf("DELETE FROM context_lines", "DELETE FROM context_history", "DELETE FROM context_tombstones", "DELETE FROM rules")
        Purpose.VAULT -> listOf("DELETE FROM vault_values", "DELETE FROM vault_cards", "DELETE FROM card_labels", "DELETE FROM card_checked",
            "DELETE FROM context_lines WHERE family = 'commitments'")   // the dates taken from vault cards
        Purpose.TREES -> listOf("DELETE FROM tree_readings", "DELETE FROM tree_links", "DELETE FROM tree_dots", "DELETE FROM trees")
        Purpose.TASKS -> listOf("DELETE FROM task_approvals", "DELETE FROM task_questions", "DELETE FROM task_steps", "DELETE FROM tasks")
        Purpose.PAYMENTS -> listOf("UPDATE vault_cards SET paid_at = NULL")
        Purpose.FEED -> listOf("DELETE FROM feed_items", "DELETE FROM feedback WHERE target_kind = 'feed'",
            "DELETE FROM events WHERE source = 'feedback' AND item_id IN (SELECT id FROM items WHERE app = 'feed')",
            "DELETE FROM items WHERE app = 'feed'", "DELETE FROM model_state WHERE name IN ('ranker', 'brain.ranker_data')")
        Purpose.AUTOMATIONS -> listOf("DELETE FROM automations", "DELETE FROM automation_fires", "DELETE FROM notify_queue", "DELETE FROM agent_cards",
            "DELETE FROM collections", "DELETE FROM file_index", "DELETE FROM model_state WHERE name LIKE 'auto.%'")
        Purpose.ROUTINES -> listOf("DELETE FROM routine_candidates", "DELETE FROM suggestions", "DELETE FROM suggestion_stats")
    }

    /** Reel media and reads whose save is gone (one save deleted on its own, or erased under another purpose). */
    private val REEL_ORPHANS = listOf("DELETE FROM media_queue WHERE save_id NOT IN (SELECT id FROM saves)",
        "DELETE FROM reel_reads WHERE save_id NOT IN (SELECT id FROM saves)")

    /** What M5 learned about you: interests, tastes, the taste model and the ranker, your names and dismissals. */
    val PROFILE = listOf("DELETE FROM interests", "DELETE FROM taste_clusters", "DELETE FROM entities", "DELETE FROM events WHERE source = 'feedback'",
        "DELETE FROM model_state WHERE name = 'taste_model' OR name = 'ranker' OR name LIKE 'brain.%'")

    const val ORPHAN_ITEMS = """DELETE FROM items WHERE id NOT IN (SELECT item_id FROM events WHERE item_id IS NOT NULL)
        AND id NOT IN (SELECT item_id FROM saves WHERE item_id IS NOT NULL) AND app NOT IN ('files', 'photos')"""

    private fun events(source: String) = listOf("DELETE FROM events WHERE source = '$source'")
}
