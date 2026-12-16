package app.era.brain

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Your interests (PLAN.md §6.3, the laptop's `context/interests.py`): each signal adds weight × relevance to at most
 * three of the 35 categories, halving every 30 days, overall and per time slot. An interest's place on your map is the
 * larger of its score now against the strongest and (at most [LONG_KEEP] of) its share of the long run (a year), so a
 * steady interest survives a quiet month. Your sliders (0–2×) and mutes, and rules you wrote ("less cricket"), shape
 * it; a muted interest is off the map and its stories stay out of For You.
 */
class Interests(private val sql: Sql, private val state: State) {

    data class Prefs(val weight: Map<String, Double>, val muted: Set<String>) {
        fun w(id: String) = if (id in muted) 0.0 else weight[id] ?: 1.0
        fun json(): JSONObject = JSONObject().put("w", JSONObject(weight)).put("mute", JSONArray(muted.toList()))
    }

    /** The map as it stands: values 0..1 (1 = your strongest), per slot, with this week's counts and trend. */
    data class Profile(
        val overall: Map<String, Double>,
        val slots: Map<Int, Map<String, Double>>,
        val week: Map<String, Int>,
        val lastWeek: Map<String, Int>,
        val prefs: Prefs,
        val ruleMuted: Set<String>,
        val ruleMore: Set<String>,
    ) {
        val muted: Set<String> get() = prefs.muted + ruleMuted
        fun top(n: Int): List<String> = overall.entries.filter { it.key !in muted && it.value > 0 }.sortedByDescending { it.value }.take(n).map { it.key }

        /** 70 % your overall profile, 30 % the profile for this time slot (§6.3), times your slider. */
        fun blended(id: String, slot: Int): Double {
            if (id in muted) return 0.0
            val o = overall[id] ?: 0.0
            val s = slots[slot]?.get(id) ?: o
            val more = if (id in ruleMore) 1.5 else 1.0
            return min(1.0, (0.7 * o + 0.3 * s) * prefs.w(id) * more)
        }

        /** How well this slot suits a category against your day as a whole: 0.8–1.2 (the ranking's slot factor). */
        fun slotFactor(id: String, slot: Int): Double {
            val o = overall[id] ?: return 1.0
            val s = slots[slot]?.get(id) ?: return 1.0
            return (1.0 + 0.4 * (s - o)).coerceIn(0.8, 1.2)
        }

        fun trend(id: String): Int = (week[id] ?: 0) - (lastWeek[id] ?: 0)
        val empty: Boolean get() = overall.values.none { it > 0 }
    }

    fun prefs(): Prefs {
        val j = state.get(State.PREFS) ?: return Prefs(emptyMap(), emptySet())
        val w = j.optJSONObject("w")?.let { o -> o.keys().asSequence().associateWith { o.getDouble(it).coerceIn(0.0, 2.0) } }.orEmpty()
        val m = j.optJSONArray("mute")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
        return Prefs(w, m)
    }

    fun setWeight(id: String, w: Double) { val p = prefs(); state.put(State.PREFS, p.copy(weight = p.weight + (id to w.coerceIn(0.0, 2.0))).json()) }
    fun setMuted(id: String, muted: Boolean) { val p = prefs(); state.put(State.PREFS, p.copy(muted = if (muted) p.muted + id else p.muted - id).json()) }

    /** Rules from the Context Wallet ("less cricket", "no crypto", "more travel"): which interests they mute or lift. */
    fun rules(): Pair<Set<String>, Set<String>> {
        val less = HashSet<String>(); val more = HashSet<String>()
        runCatching { sql.rows("SELECT text FROM context_lines WHERE family = 'rules'") }.getOrDefault(emptyList()).forEach { r ->
            val t = (r["text"] as String?)?.trim().orEmpty()
            LESS.find(t)?.let { m -> Taxonomy.named(m.groupValues[2])?.let { less += it.id } }
            MORE.find(t)?.let { m -> Taxonomy.named(m.groupValues[2])?.let { more += it.id } }
        }
        return less to more
    }

    fun build(signals: List<Signal>, now: Long, write: Boolean = true): Profile {
        val now30 = HashMap<String, Double>(); val long = HashMap<String, Double>()
        val bySlot = HashMap<Int, HashMap<String, Double>>()
        val week = HashMap<String, Int>(); val lastWeek = HashMap<String, Int>()
        for (s in signals) {
            val age = now - s.ts
            val rel = Taxonomy.match(s.text)
            if (rel.isEmpty()) continue
            val d30 = SignalReader.decay(age, HALF_LIFE_DAYS)
            val dl = if (age <= LONG_KNEE_DAYS * DAY) SignalReader.decay(age, LONG_RUN_DAYS)
                     else SignalReader.decay(LONG_KNEE_DAYS * DAY, LONG_RUN_DAYS) * SignalReader.decay(age - LONG_KNEE_DAYS * DAY, QUIET_HALF_DAYS)
            for ((id, r) in rel) {
                now30[id] = (now30[id] ?: 0.0) + s.weight * r * d30
                long[id] = (long[id] ?: 0.0) + s.weight * r * dl
                bySlot.getOrPut(s.slot) { HashMap() }.let { it[id] = (it[id] ?: 0.0) + s.weight * r * d30 }
                if (s.weight > 0 && r >= 0.3) when {
                    age <= 7 * DAY -> week[id] = (week[id] ?: 0) + 1
                    age <= 14 * DAY -> lastWeek[id] = (lastWeek[id] ?: 0) + 1
                }
            }
        }
        val maxNow = now30.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val maxLong = long.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val overall = Taxonomy.ALL.associate { i ->
            i.id to max((now30[i.id] ?: 0.0) / maxNow, LONG_KEEP * (long[i.id] ?: 0.0) / maxLong).coerceAtLeast(0.0)
        }
        val slots = bySlot.mapValues { (_, m) -> val mx = m.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0; m.mapValues { (it.value / mx).coerceAtLeast(0.0) } }
        val (ruleLess, ruleMore) = rules()
        val p = Profile(overall, slots, week, lastWeek, prefs(), ruleLess, ruleMore)
        if (write) sql.tx {
            sql.exec("DELETE FROM interests")
            overall.filter { it.value > 0 }.forEach { (id, v) -> sql.exec("INSERT INTO interests(category, slot, score, updated) VALUES (?, ?, ?, ?)", id, Slots.OVERALL, v, now) }
            slots.forEach { (slot, m) -> m.filter { it.value > 0 }.forEach { (id, v) -> sql.exec("INSERT INTO interests(category, slot, score, updated) VALUES (?, ?, ?, ?)", id, slot, v, now) } }
        }
        return p
    }

    companion object {
        const val DAY = 86_400_000L
        const val HALF_LIFE_DAYS = 30.0
        const val LONG_RUN_DAYS = 365.0
        const val LONG_KNEE_DAYS = 120L
        const val QUIET_HALF_DAYS = 180.0
        const val LONG_KEEP = 0.6
        private val LESS = Regex("^(less|fewer|no|not|never|stop|don'?t show|nothing about|कम)\\b\\s*(?:about|on|of)?\\s*(.+)$", RegexOption.IGNORE_CASE)
        private val MORE = Regex("^(more|lots of|show me more)\\b\\s*(?:about|on|of)?\\s*(.+)$", RegexOption.IGNORE_CASE)
    }
}
