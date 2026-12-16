package app.era.brain

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.math.pow

/**
 * The time-of-day slots (PLAN.md §6.3): weekday or weekend × four parts of the day. Slot −1 is "overall".
 * Morning 05–12, afternoon 12–17, evening 17–22, night 22–05.
 */
object Slots {
    const val OVERALL = -1
    val PARTS = listOf("morning", "afternoon", "evening", "night")

    fun of(ts: Long, zone: ZoneId): Int {
        val t = Instant.ofEpochMilli(ts).atZone(zone)
        val part = when (t.hour) { in 5..11 -> 0; in 12..16 -> 1; in 17..21 -> 2; else -> 3 }
        val weekend = t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY
        return (if (weekend) 4 else 0) + part
    }

    fun name(slot: Int): String = if (slot < 0) "any time" else (if (slot >= 4) "weekend " else "weekday ") + PARTS[slot % 4] + "s"
}

/**
 * One thing you did that says something about your taste (PLAN.md §6.1–6.2), read from what the database already
 * holds: saves (a share to ERA, weight 1.0) and events (feedback on For You cards now; watched items from M4).
 * [key] names the item ("save:12", "item:40") so feedback on a resurfaced save and the save itself are one item.
 */
data class Signal(val key: String, val text: String, val ts: Long, val weight: Double, val kind: String, val app: String, val slot: Int,
                  val handles: List<String> = emptyList())

object Weights {
    const val SHARE = 1.0
    const val SAVE_OR_LIKE = 0.7
    const val COMMENT = 0.6
    const val SEARCHED = 0.6
    const val STAYED_LONG = 0.4
    const val STAYED_SHORT = 0.15
    const val SKIPPED = -0.05
    const val NOT_FOR_ME = -0.6
    const val MORE_LIKE_THIS = 0.8
    const val AD = 0.3

    /** For You feedback → (event kind, weight). "Open" counts like staying on something (≥ 8 s). */
    fun feedback(action: String): Pair<String, Double>? = when (action) {
        Feedback.KEEP -> "saved" to SAVE_OR_LIKE
        Feedback.MORE -> "liked" to MORE_LIKE_THIS
        Feedback.NOT_FOR_ME -> "skipped" to NOT_FOR_ME
        Feedback.OPEN -> "viewed" to STAYED_LONG
        else -> null
    }
}

object Feedback {
    const val KEEP = "keep"
    const val NOT_FOR_ME = "not_for_me"
    const val MORE = "more"
    const val OPEN = "open"
    const val DISMISS = "dismiss"
}

/** Small JSON documents the brain keeps in `model_state` (taste model, ranker, your sliders and names, dismissals). */
class State(private val sql: Sql, private val clock: () -> Long = System::currentTimeMillis) {
    fun get(name: String): JSONObject? = (sql.one("SELECT blob FROM model_state WHERE name = ?", name)?.get("blob") as ByteArray?)
        ?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() }

    fun put(name: String, value: JSONObject, metrics: String? = null) {
        val prev = sql.one("SELECT version FROM model_state WHERE name = ?", name)?.get("version") as Number?
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, blob, metrics, promoted_at) VALUES (?, ?, ?, ?, ?)",
            name, (prev?.toLong() ?: 0) + 1, value.toString().toByteArray(Charsets.UTF_8), metrics, clock())
    }

    fun delete(vararg names: String) = names.forEach { sql.exec("DELETE FROM model_state WHERE name = ?", it) }

    fun dismissed(): Set<String> = get(DISMISSED)?.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
    fun dismiss(key: String) = put(DISMISSED, JSONObject().put("keys", JSONArray((dismissed() + key).toList().takeLast(500))))

    companion object {
        const val DISMISSED = "brain.dismissed"
        const val PREFS = "brain.interest_prefs"
        const val TASTE_NAMES = "brain.taste_names"
        const val TASTE_MODEL = "taste_model"
        const val RANKER = "ranker"
        const val RANKER_DATA = "brain.ranker_data"
        const val RESURFACE = "brain.resurface"
        const val INSIGHT = "brain.insight"
    }
}

/** Reads every signal (saves and events), newest first. Saves only if [saves] (consent), events from any source. */
class SignalReader(private val sql: Sql, private val zone: ZoneId) {
    fun all(now: Long, saves: Boolean, days: Int = 400): List<Signal> {
        val since = now - days * DAY
        val out = ArrayList<Signal>()
        if (saves) sql.rows("""SELECT s.id, s.shared_at, i.url, i.title, i.card_text, c.json FROM saves s JOIN items i ON i.id = s.item_id
            LEFT JOIN cards c ON c.save_id = s.id WHERE s.shared_at >= ? ORDER BY s.shared_at DESC LIMIT 2000""", since).forEach { r ->
            val ts = (r["shared_at"] as Number?)?.toLong() ?: return@forEach
            out += Signal("save:${r["id"]}", saveText(r), ts, Weights.SHARE, "shared", appOf(r["url"] as String?), Slots.of(ts, zone))
        }
        sql.rows("""SELECT e.ts, e.kind, e.weight, e.app, e.slot, e.item_id, e.handles, e.topics, i.title, i.card_text, i.is_ad,
            (SELECT s.id FROM saves s WHERE s.item_id = e.item_id LIMIT 1) AS save_id
            FROM events e LEFT JOIN items i ON i.id = e.item_id WHERE e.ts >= ? AND e.source <> 'usage' ORDER BY e.ts DESC LIMIT 5000""", since).forEach { r ->
            val ts = (r["ts"] as Number).toLong()
            val text = listOfNotNull(r["title"] as String?, (r["card_text"] as String?)?.take(600), r["topics"] as String?).joinToString(". ")
            if (text.isBlank()) return@forEach
            val w = (r["weight"] as Number).toDouble() * (if ((r["is_ad"] as Number?)?.toInt() == 1) Weights.AD else 1.0)
            val key = (r["save_id"] as Number?)?.let { "save:$it" } ?: "item:${r["item_id"]}"
            out += Signal(key, text, ts, w, r["kind"] as String, (r["app"] as String?) ?: "era", (r["slot"] as Number?)?.toInt() ?: Slots.of(ts, zone),
                (r["handles"] as String?)?.let { h -> runCatching { JSONArray(h) }.getOrNull()?.let { a -> (0 until a.length()).map { a.getString(it) } } }.orEmpty())
        }
        return out.sortedByDescending { it.ts }
    }

    companion object {
        const val DAY = 86_400_000L

        fun saveText(r: Map<String, Any?>): String {
            val card = (r["json"] as String?)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val tags = card?.optJSONArray("tags")?.let { a -> (0 until a.length()).joinToString(" ") { a.optString(it) } }.orEmpty()
            return listOf(card?.optString("title").orEmpty().ifBlank { (r["title"] as String?).orEmpty() }, card?.optString("summary").orEmpty(), tags,
                (r["card_text"] as String?).orEmpty().take(600)).filter { it.isNotBlank() }.joinToString(". ")
        }

        fun appOf(url: String?): String {
            val h = url?.substringAfter("://")?.substringBefore('/')?.lowercase().orEmpty()
            return when {
                h.endsWith("instagram.com") -> "instagram"
                h.endsWith("youtube.com") || h == "youtu.be" -> "youtube"
                h.isBlank() -> "note"
                else -> "web"
            }
        }

        fun decay(ageMs: Long, halfDays: Double): Double = 0.5.pow(ageMs.coerceAtLeast(0) / (halfDays * DAY))
    }
}
