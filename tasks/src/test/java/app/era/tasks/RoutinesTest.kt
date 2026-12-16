package app.era.tasks

import app.era.wallet.CardView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Synthetic data only. */
class RoutinesTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-14T02:00")
    private val day = 24 * 3600_000L
    private val key = SecretKeySpec(ByteArray(32) { 7 }, "HmacSHA256")
    private val mac: (ByteArray) -> ByteArray = { Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(it) }
    private val posted = ArrayList<Note>()
    private var prepared = ArrayList<Pair<String, Long?>>()

    private fun save(sql: JdbcSql, kind: String, title: String, text: String, at: Long) {
        sql.exec("INSERT INTO items(app, item_key, url, title, card_text, first_seen, last_seen) VALUES ('share', ?, null, ?, ?, ?, ?)", "k$at$title", title, text, at, at)
        sql.exec("INSERT INTO saves(item_id, shared_at, status, kind) VALUES (?, ?, 'carded', ?)", sql.lastId(), at, kind)
        sql.exec("INSERT INTO cards(save_id, schema_v, json, quotes, grounded) VALUES (?, 1, ?, '', 0)", sql.lastId(), JSONObject().put("kind", kind).put("title", title).toString())
    }

    private fun setup(): Triple<JdbcSql, AutoEngine, Miner> {
        val sql = JdbcSql.fresh()
        val e = AutoEngine(sql, mac, zone, { emptyList<CardView>() }, null, { posted += it }, prepareTask = { g, c -> prepared += g to c; "t1" })
        return Triple(sql, e, Miner(sql, zone, SuggestionQueue(sql, zone)) { e.store.all() })
    }

    @Test fun recipesSavedWeekAfterWeekBecomeAnOffer() {
        val (sql, e, miner) = setup()
        for (w in 0..3) for (i in 0..1) save(sql, "food", "Recipe $w-$i", "Recipe\n1 cup rice $w$i\n2 tbsp ghee", now - w * 7 * day - 2 * day - i * 3600_000)
        save(sql, "idea", "A thought", "x", now - day)                 // one-off: no pattern
        assertEquals(2, miner.run(now))
        assertEquals(0, miner.run(now + 1000))                           // offered once
        val q = SuggestionQueue(sql, zone)
        val s = q.top(now)!!
        assertTrue(s.why, s.why.contains("4 of the last 5 weeks"))
        val job = s.job!!
        // accepting goes through the same bounded, signed path as a typed job
        val saved = e.store.save(job, now); q.accepted(s.id, saved.id, now)
        assertTrue(saved.signed)
        assertEquals(1, miner.run(now + day).let { SuggestionQueue(sql, zone).top(now + day)?.let { 1 } ?: 0 })   // the other offer is still there
        // the accepted one is never offered again
        assertTrue(sql.rows("SELECT key FROM suggestions WHERE state IN ('waiting','shown')").none { it["key"] == s.key })
    }

    @Test fun preparedShoppingListMergesTheWeeksRecipes() {
        val (sql, e, _) = setup()
        save(sql, "food", "Dal", "Dal recipe\n1 cup toor dal\n2 tbsp ghee", now - day)
        save(sql, "food", "Khichdi", "Khichdi\n1 cup rice\n2 tbsp ghee", now - 2 * day)
        val j = e.store.save((Jobs.parse("every Saturday at 9 make my shopping list", now, zone) as Parsed.Job).job, now)
        assertEquals("prepare", j.action.type)
        val out = e.act(j, FireCtx(), now)
        assertTrue(out, out.startsWith("prepared"))
        val card = e.agents.active(now).first { it.agent == "prepared" }
        assertEquals(listOf("☐ 1 cup toor dal", "☐ 2 tbsp ghee", "☐ 1 cup rice"), card.lines)
        assertEquals(now + Agents.PREPARED_FOR, card.expires)
    }

    @Test fun aTaskRepeatedMonthlyIsOfferedAsPrepareAndStopsAtYou() {
        val (sql, e, miner) = setup()
        for ((i, d) in listOf("2026-09-05T10:00", "2026-10-06T10:00", "2026-11-05T10:00", "2026-12-04T10:00").withIndex())
            sql.exec("INSERT INTO tasks(id, goal, recipe, autonomy, state, ground, created, updated) VALUES (?, 'Pay the electricity bill', 'pay_bill', 'balanced', 'done', ?, ?, ?)",
                "t$i", JSONObject().put("card", 7).toString(), at(d), at(d))
        assertEquals(1, miner.run(now))
        val s = SuggestionQueue(sql, zone).top(now)!!
        assertEquals("month", s.job!!.trigger.every); assertEquals("task", s.job!!.action.what); assertEquals(7L, s.job!!.action.cardId)
        assertTrue(s.job!!.flags.privateData && !s.job!!.flags.outside)
        val j = e.store.save(s.job!!, now)
        assertEquals("task prepared", e.act(j, FireCtx(), now))
        assertEquals("Pay the electricity bill" to 7L, prepared.single())
        assertEquals("TASKS", posted.single().open)
    }

    @Test fun decliningQuietsAKindAndMutesAPattern() {
        val (sql, _, _) = setup()
        val q = SuggestionQueue(sql, zone)
        for (i in 1..3) { assertTrue(q.offer("routine_save", "k$i", "Offer $i", "why", null, 0.8, now)); q.declined(q.top(now)!!.id, now) }
        assertTrue(q.quiet("routine_save", now + day))
        assertFalse(q.offer("routine_save", "k4", "Offer 4", "why", null, 0.8, now + day))
        assertFalse(q.quiet("routine_save", now + 31 * day))
        // at most five new a day
        for (i in 1..5) assertTrue(q.offer("other", "o$i", "t", "w", null, 0.5, now + 40 * day))
        assertFalse(q.offer("other", "o6", "t", "w", null, 0.5, now + 40 * day))
        assertNotNull(q.top(now + 40 * day)); assertNull(q.top(now + 60 * day))       // they expire
    }

    @Test fun aPreparedTaskNobodyApprovesExpires() {
        val sql = JdbcSql.fresh(); val cancelled = ArrayList<String>()
        val e = AutoEngine(sql, mac, zone, { emptyList<CardView>() }, null, { posted += it }, prepareTask = { _, _ -> "t9" }, cancelTask = { cancelled += it })
        sql.exec("INSERT INTO tasks(id, goal, recipe, autonomy, state, ground, counters, created, updated) VALUES ('t9', 'Pay rent', 'pay_bill', 'ask_first', 'planned', '{}', '{}', ?, ?)", now, now)
        val j = e.store.save(Jobs.bound(AutoJob("j", "r", "Pay rent", Trigger("time", "month", "09:00", dayOfMonth = 3), Action("prepare", "Pay rent", what = "task", cardId = 7), Flags(true, true, false), now), now, zone), now)
        e.act(j, FireCtx(), now)
        assertTrue(e.expirePrepared(now + 2 * day).isEmpty())
        assertEquals(1, e.expirePrepared(now + 4 * day).size); assertEquals(listOf("t9"), cancelled)
        assertTrue(e.expirePrepared(now + 5 * day).isEmpty())
    }

    @Test fun followUpsGoThroughTheQueueWhenRoutinesAreOn() {
        val sql = JdbcSql.fresh()
        val e = AutoEngine(sql, mac, zone, { emptyList<CardView>() }, null, { posted += it }, routines = { true })
        save(sql, "food", "Dal tadka", "Dal tadka recipe\n1 cup toor dal\n2 tbsp ghee", now)
        val sid = (sql.one("SELECT max(id) AS id FROM saves")!!["id"] as Number).toLong()
        e.onSave(saveFacts(sql, sid) { emptyList() }!!, now)
        val s = e.suggest.top(now)!!
        assertEquals("followup", s.kind); assertEquals("followup:$sid", s.cardKey)
        assertNotNull(e.agents.get(s.cardKey!!, now))
    }

    @Test fun questionsLeadTimeAndTimeOfDay() {
        val (sql, e, miner) = setup()
        val log = org.json.JSONArray(); for (i in 0..2) log.put(JSONObject().put("q", "When does my car insurance expire?").put("t", now - i * 3 * day))
        log.put(JSONObject().put("q", "something else").put("t", now))
        sql.exec("INSERT INTO model_state(name, version, blob) VALUES ('ask.recent', 1, ?)", JSONObject().put("log", log).toString().toByteArray())
        for (i in 0..2) sql.exec("INSERT INTO tasks(id, goal, recipe, autonomy, state, ground, created, updated) VALUES (?, 'Renew', 'renew', 'balanced', 'done', ?, ?, ?)",
            "l$i", JSONObject().put("card", 3 + i).put("blanks", JSONObject().put("expiry", JSONObject().put("v", "2026-0${4 + 2 * i}-20"))).toString(),
            at("2026-0${4 + 2 * i}-0${1 + i}T10:00"), at("2026-0${4 + 2 * i}-0${2 + i}T10:00"))
        for (d in 0..3) sql.exec("INSERT INTO events(ts, app, surface, kind, weight, source, slot) VALUES (?, 'era', 'for_you', 'viewed', 0.4, 'feedback', 2)", now - d * 2 * day)
        assertEquals(3, miner.run(now))
        val all = sql.rows("SELECT kind, payload_json FROM suggestions").associate { it["kind"] as String to JSONObject(it["payload_json"] as String) }
        assertEquals("When does my car insurance expire?", all.getValue("routine_ask").getJSONObject("extra").getString("pin"))
        assertTrue(all.getValue("routine_task").getString("title"), all.getValue("routine_task").getString("title").contains("days before Wallet dates"))
        assertEquals("19:00", all.getValue("routine_time").getJSONObject("trigger").getString("at"))
        assertNotNull(e)
    }

    @Test fun regularity() {
        assertTrue(Miner.regular(listOf(0L, 30 * day, 61 * day, 90 * day)))
        assertFalse(Miner.regular(listOf(0L, 2 * day, 60 * day, 61 * day)))
    }
}
