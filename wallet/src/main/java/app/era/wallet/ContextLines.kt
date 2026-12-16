package app.era.wallet

import org.json.JSONArray
import org.json.JSONObject

/**
 * Context Wallet layer 2 (PLAN.md §8A): short lines about you, by family, that Ask, Trees and Tasks read.
 * Your words win (desktop memory rules): a line you add or edit is yours and locked, and learning never changes it;
 * a line you delete leaves a tombstone and is never learned again. Every change you make can be undone.
 */
class ContextLines(private val sql: Sql, private val clock: () -> Long = System::currentTimeMillis) {

    data class Family(val key: String, val label: String, val cap: Int, val youCanAdd: Boolean, val hint: String)

    data class Line(val id: Long, val family: String, val text: String, val textAlt: String?, val origin: String,
                    val locked: Boolean, val private: Boolean, val weight: Double, val evidence: List<String>, val updated: Long) {
        val yours get() = origin == "yours"
    }

    /** What learning proposes for one line. */
    data class Learned(val text: String, val textAlt: String? = null, val weight: Double, val evidence: List<String>)

    companion object {
        val FAMILIES = listOf(
            Family("about", "About me", 12, true, "I'm a baker in Pune; I work from home on weekdays"),
            Family("goals", "Goals", 8, true, "Open a second shop by next summer"),
            Family("routines", "Routines", 10, true, "Gym on Monday, Wednesday and Friday mornings"),
            Family("people", "People and brands", 24, true, "Ravi is my business partner"),
            Family("places", "Places", 12, true, "Home is in Kothrud, Pune"),
            Family("taste", "Taste", 16, true, "I like filter coffee and South Indian food"),
            Family("rules", "Rules for ERA", 20, true, "Never suggest flights before 9 am"),
            Family("keywords", "Keywords", 40, true, "sourdough"),
            Family("trees", "Active trees", 10, false, "Your context trees appear here (M2)"),
            Family("commitments", "Commitments", 20, false, "Dates from your vault cards, without their numbers"),
        )
        fun family(key: String) = FAMILIES.firstOrNull { it.key == key }
        fun key(family: String, text: String) = "$family:${Translit.matchKey(text).ifBlank { Text.norm(text) }}"
        private fun clean(text: String) = text.trim().replace(Regex("\\s+"), " ").take(400)
    }

    private fun line(r: Map<String, Any?>) = Line(
        (r["id"] as Number).toLong(), r["family"] as String, r["text"] as String, r["text_alt"] as String?,
        r["origin"] as String, (r["locked"] as Number?)?.toInt() == 1, (r["private"] as Number?)?.toInt() == 1,
        (r["weight"] as Number?)?.toDouble() ?: 0.0,
        (r["evidence"] as String?)?.let { e -> runCatching { JSONArray(e).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull() } ?: emptyList(),
        (r["updated"] as Number?)?.toLong() ?: 0)

    /** Active lines, yours first, then by weight. */
    fun lines(family: String? = null): List<Line> = sql.rows(
        "SELECT * FROM context_lines ${if (family != null) "WHERE family = ?" else ""} ORDER BY locked DESC, weight DESC, id",
        *(if (family != null) arrayOf<Any?>(family) else emptyArray())).map(::line)

    fun get(id: Long): Line? = sql.one("SELECT * FROM context_lines WHERE id = ?", id)?.let(::line)

    private fun json(l: Line) = JSONObject().put("id", l.id).put("family", l.family).put("text", l.text).put("text_alt", l.textAlt ?: JSONObject.NULL)
        .put("origin", l.origin).put("locked", l.locked).put("private", l.private).put("weight", l.weight)
        .put("evidence", JSONArray(l.evidence)).put("updated", l.updated).toString()

    private fun history(lineId: Long, before: Line?, after: Line?) {
        sql.exec("INSERT INTO context_history(line_id, before, after, ts) VALUES (?, ?, ?, ?)", lineId, before?.let(::json), after?.let(::json), clock())
        sql.exec("DELETE FROM context_history WHERE id NOT IN (SELECT id FROM context_history ORDER BY id DESC LIMIT 200)")
    }

    private fun alt(text: String) = if (Translit.isDevanagari(text)) Translit.romanise(text) else null

    /** A line you write: yours and locked. A line you deleted before can be written again by you. */
    fun add(family: String, text: String): Long = sql.tx {
        val t = clean(text); require(t.isNotEmpty() && family(family) != null)
        sql.exec("DELETE FROM context_tombstones WHERE text_key = ?", key(family, t))
        sql.exec("INSERT INTO context_lines(family, text, text_alt, origin, locked, private, weight, evidence, updated) VALUES (?, ?, ?, 'yours', 1, 0, 1.0, '[]', ?)",
            family, t, alt(t), clock())
        val id = sql.lastId()
        history(id, null, get(id))
        id
    }

    /** Editing a line makes it yours and locks it. The old wording is tombstoned so learning doesn't bring it back. */
    fun edit(id: Long, text: String) = sql.tx {
        val before = get(id) ?: return@tx
        val t = clean(text); require(t.isNotEmpty())
        if (t == before.text) return@tx
        tombstone(before.family, before.text)
        sql.exec("UPDATE context_lines SET text = ?, text_alt = ?, origin = 'yours', locked = 1, updated = ? WHERE id = ?", t, alt(t), clock(), id)
        history(id, before, get(id))
    }

    fun setLocked(id: Long, locked: Boolean) = change(id) { sql.exec("UPDATE context_lines SET locked = ? WHERE id = ?", if (locked) 1 else 0, id) }

    /** A private line is still used on the phone; it is left out of the summary you export. */
    fun setPrivate(id: Long, private: Boolean) = change(id) { sql.exec("UPDATE context_lines SET private = ? WHERE id = ?", if (private) 1 else 0, id) }

    private fun change(id: Long, block: () -> Unit) = sql.tx {
        val before = get(id) ?: return@tx
        block(); history(id, before, get(id))
    }

    /** Deletes a line and leaves a tombstone: learning never brings it back. */
    fun delete(id: Long) = sql.tx {
        val before = get(id) ?: return@tx
        tombstone(before.family, before.text)
        sql.exec("DELETE FROM context_lines WHERE id = ?", id)
        history(id, before, null)
    }

    private fun tombstone(family: String, text: String) =
        sql.exec("INSERT OR REPLACE INTO context_tombstones(text_key, deleted) VALUES (?, ?)", key(family, text), clock())

    fun isTombstoned(family: String, text: String) = sql.one("SELECT 1 AS x FROM context_tombstones WHERE text_key = ?", key(family, text)) != null

    /** The latest change you can undo, in plain words ("You deleted: sourdough"), or null. */
    fun lastChange(): String? = sql.one("SELECT before, after FROM context_history ORDER BY id DESC LIMIT 1")?.let { r ->
        val b = (r["before"] as String?)?.let(::JSONObject); val a = (r["after"] as String?)?.let(::JSONObject)
        when {
            b == null && a != null -> "You added: ${a.getString("text")}"
            b != null && a == null -> "You deleted: ${b.getString("text")}"
            b != null && a != null && b.getString("text") != a.getString("text") -> "You changed: ${b.getString("text")}"
            a != null && b != null && b.getBoolean("locked") != a.getBoolean("locked") -> (if (a.getBoolean("locked")) "You locked: " else "You unlocked: ") + a.getString("text")
            a != null -> (if (a.getBoolean("private")) "You made private: " else "You made shareable: ") + a.getString("text")
            else -> null
        }
    }

    /** Reverses the latest change you made. An undo is not itself undoable. */
    fun undo(): Boolean = sql.tx {
        val r = sql.one("SELECT id, line_id, before, after FROM context_history ORDER BY id DESC LIMIT 1") ?: return@tx false
        val lineId = (r["line_id"] as Number).toLong()
        val before = (r["before"] as String?)?.let(::JSONObject)
        val after = (r["after"] as String?)?.let(::JSONObject)
        when {
            before == null -> sql.exec("DELETE FROM context_lines WHERE id = ?", lineId)                 // undo an add
            else -> {
                if (after == null || after.getString("text") != before.getString("text"))
                    sql.exec("DELETE FROM context_tombstones WHERE text_key = ?", key(before.getString("family"), before.getString("text")))
                sql.exec("INSERT OR REPLACE INTO context_lines(id, family, text, text_alt, origin, locked, private, weight, evidence, updated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    lineId, before.getString("family"), before.getString("text"), before.optString("text_alt").takeIf { before.has("text_alt") && !before.isNull("text_alt") },
                    before.getString("origin"), if (before.getBoolean("locked")) 1 else 0, if (before.getBoolean("private")) 1 else 0,
                    before.getDouble("weight"), before.getJSONArray("evidence").toString(), before.getLong("updated"))
            }
        }
        sql.exec("DELETE FROM context_history WHERE id = ?", r["id"])
        true
    }

    /**
     * Learning's view of a family, re-derived from kept evidence (never appended): learned lines that are no longer
     * supported go, supported ones get fresh weight and evidence, new ones are added unless tombstoned. Your own and
     * locked lines are never changed. At most the family's cap of learned lines is kept.
     */
    fun replaceLearned(family: String, proposed: List<Learned>) = sql.tx {
        val cap = family(family)?.cap ?: 20
        val current = lines(family)
        val protectedKeys = current.filter { it.yours || it.locked }.map { key(family, it.text) }.toSet()
        val wanted = proposed.distinctBy { key(family, it.text) }
            .filter { key(family, it.text) !in protectedKeys && !isTombstoned(family, it.text) }
            .sortedByDescending { it.weight }.take(cap)
        val wantedKeys = wanted.associateBy { key(family, it.text) }
        for (l in current.filter { !it.yours && !it.locked }) {
            val w = wantedKeys[key(family, l.text)]
            if (w == null) sql.exec("DELETE FROM context_lines WHERE id = ?", l.id)
            else sql.exec("UPDATE context_lines SET weight = ?, evidence = ? WHERE id = ?", w.weight, JSONArray(w.evidence.take(12)).toString(), l.id)
        }
        val have = current.map { key(family, it.text) }.toSet()
        for ((k, w) in wantedKeys) if (k !in have)
            sql.exec("INSERT INTO context_lines(family, text, text_alt, origin, locked, private, weight, evidence, updated) VALUES (?, ?, ?, 'learned', 0, 0, ?, ?, ?)",
                family, clean(w.text), w.textAlt ?: alt(w.text), w.weight, JSONArray(w.evidence.take(12)).toString(), clock())
    }
}
