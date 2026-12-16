package app.era.android

import android.content.Context
import android.net.Uri
import app.era.wallet.EraSql
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Your data, exported (PLAN.md §8D "Rights": Markdown and JSON). Written straight to the file you pick (the system's
 * "Save to" screen), never to a share target or the network. Sealed values (vault numbers, task details, the outside log's
 * details) are not opened: vault numbers appear masked, as on the Wallet's face. The words a vault field was read from
 * are left out too, since they can hold the full number.
 */
object Export {
    /** Tables and the columns left out of each (besides every sealed BLOB, which is always left out). */
    private val TABLES: List<Pair<String, Set<String>>> = listOf(
        "saves" to emptySet(), "cards" to emptySet(), "items" to emptySet(), "events" to emptySet(),
        "context_lines" to emptySet(), "vault_cards" to setOf("evidence", "filler", "sources"), "card_labels" to emptySet(),
        "trees" to emptySet(), "tree_dots" to emptySet(), "tree_links" to emptySet(), "tree_readings" to emptySet(),
        "tasks" to emptySet(), "task_steps" to setOf("result"), "task_questions" to emptySet(), "task_approvals" to emptySet(),
        "outside_log" to emptySet(), "interests" to emptySet(), "taste_clusters" to emptySet(), "entities" to emptySet(),
        "feed_items" to emptySet(), "feedback" to emptySet(), "consent_log" to emptySet(), "backup_log" to emptySet(),
        "automations" to emptySet(), "automation_fires" to emptySet(), "agent_cards" to emptySet(), "collections" to emptySet(),
        "routine_candidates" to emptySet(), "suggestions" to emptySet(), "suggestion_stats" to emptySet(),
    )

    fun fileName(): String = "era-export-${LocalDate.now()}.zip"

    /** Writes era-export.json and README.md into a zip at [to]. Returns the number of rows written. */
    fun write(context: Context, to: Uri): Int {
        val sql = EraSql(context.era.db)
        val json = JSONObject().put("exported", Instant.now().toString()).put("app", "ERA ${BuildConfig.VERSION_NAME}")
        val md = StringBuilder("# Your ERA data\n\nExported ${LocalDate.now()} from this phone. Everything ERA keeps about you, as it stands.\n\n")
        md.append("Vault numbers are masked; full numbers stay sealed on the phone (open a card's Show in the Wallet). ")
        md.append("The full data is in era-export.json.\n\n")
        var total = 0
        val tables = JSONObject()
        for ((t, drop) in TABLES) {
            val rows = runCatching { sql.rows("SELECT * FROM $t") }.getOrDefault(emptyList())
            val arr = JSONArray()
            rows.forEach { r ->
                val o = JSONObject()
                r.forEach { (k, v) -> if (k !in drop && v !is ByteArray && v != null) o.put(k, v) }
                arr.put(o)
            }
            tables.put(t, arr); total += rows.size
        }
        json.put("tables", tables)

        fun section(title: String, rows: List<String>) {
            md.append("## $title (${rows.size})\n\n")
            if (rows.isEmpty()) md.append("Nothing.\n\n") else { rows.take(500).forEach { md.append("- ").append(it.replace("\n", " ")).append('\n') }; md.append('\n') }
        }
        section("Saves", sql.rows("""SELECT s.shared_at, i.title, i.url, c.json FROM saves s JOIN items i ON i.id = s.item_id
            LEFT JOIN cards c ON c.save_id = s.id ORDER BY s.shared_at DESC""").map { r ->
            val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
            "${day(r["shared_at"])}: ${card?.optString("title")?.ifBlank { null } ?: r["title"] ?: "a save"}${(r["url"] as String?)?.let { " ($it)" } ?: ""}"
        })
        section("About you (Context Wallet lines)", sql.rows("SELECT family, text, private FROM context_lines ORDER BY family").map {
            "${it["family"]}: ${it["text"]}${if ((it["private"] as Number?)?.toInt() == 1) " (private)" else ""}" })
        section("Wallet cards", sql.rows("SELECT title, issuer, number_masked, expiry_date, due_date, status FROM vault_cards ORDER BY title").map {
            listOfNotNull(it["title"], it["issuer"], it["number_masked"], (it["expiry_date"] as String?)?.let { d -> "expires $d" },
                (it["due_date"] as String?)?.let { d -> "due $d" }, it["status"]).joinToString(" · ") })
        section("Trees", sql.rows("SELECT title, purpose FROM trees").map { "${it["title"]}: ${it["purpose"]}" })
        section("Tasks", sql.rows("SELECT goal, state, created FROM tasks ORDER BY created DESC").map { "${day(it["created"])}: ${it["goal"]} (${it["state"]})" })
        section("Outside log (what ERA opened or handed off for you)", sql.rows("SELECT ts, kind, target FROM outside_log ORDER BY ts DESC").map { "${day(it["ts"])}: ${it["kind"]} ${it["target"] ?: ""}" })
        section("Interests", sql.rows("SELECT category, score FROM interests WHERE slot = -1 ORDER BY score DESC").map { "${it["category"]}: ${"%.2f".format((it["score"] as Number).toDouble())}" })
        section("Tastes", sql.rows("SELECT name FROM taste_clusters").map { it["name"].toString() })
        section("Consent log", sql.rows("SELECT ts, purpose, action, notice_version FROM consent_log ORDER BY id").map { "${day(it["ts"])}: ${it["purpose"]} ${it["action"]} (notice v${it["notice_version"]})" })

        context.contentResolver.openOutputStream(to, "wt")!!.use { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("era-export.json")); z.write(json.toString(1).toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("README.md")); z.write(md.toString().toByteArray()); z.closeEntry()
            }
        }
        return total
    }

    private fun day(ts: Any?): String = (ts as Number?)?.let { LocalDate.ofInstant(Instant.ofEpochMilli(it.toLong()), java.time.ZoneId.systemDefault()).toString() } ?: "?"
}
