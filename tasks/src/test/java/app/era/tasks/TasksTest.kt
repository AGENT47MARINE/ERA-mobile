package app.era.tasks

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator

/** Synthetic data only: a made-up bill, a made-up tree, made-up UPI IDs. Nothing here touches a real payment. */
class TasksTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private var now = ZonedDateTime.of(2026, 12, 13, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val today = LocalDate.of(2026, 12, 13)

    class FakeCards : CardSource {
        val all = mutableListOf<CardInfo>()
        override fun card(id: Long) = all.firstOrNull { it.id == id }
        override fun cards() = all
        override fun markPaid(id: Long, at: Long) { all.replaceAll { if (it.id == id) it.copy(paidAt = at) else it } }
    }
    class FakeScheduler : Scheduler {
        val at = mutableMapOf<String, Long>()
        override fun remind(task: String, step: String, at: Long) { this.at["$task/$step"] = at }
        override fun cancel(task: String) { at.keys.removeIf { it.startsWith("$task/") } }
    }

    private val sql = JdbcSql.fresh()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val box = AesBox { key }
    private val cards = FakeCards()
    private val sched = FakeScheduler()
    private val store = TaskStore(sql, TaskBox(sql, box)) { now }
    private val log = OutsideLog(sql, box) { now }
    private var tree: TreeInfo? = null
    private val docs = Docs(null, cards, { tree }, { _, _ -> emptyList() })
    private val runner = Runner(store, log, Executors(cards, docs, sched, zone).all(), cards, sched, { now }, zone)
    private val planner = Planner(null, cards, { tree })

    private fun bill() = CardInfo(7, "subscription", "Subscription or bill", "Electricity bill", "Tata Power", "₹1,240.00",
        today.plusDays(10).toString(), null, "confirmed", null).also { cards.all += it }

    private fun stateOf(t: String, step: String) = store.step(t, step)!!.state

    @Test fun billGoesFromCardToReminderAndUpiHandoff() {
        bill()
        val t = runner.create(Goal("Pay the electricity bill before it's due", cardId = 7), planner)
        assertEquals("pay_bill", t.recipe)
        assertEquals("1240", t.blanks["amount"]); assertEquals("Tata Power", t.blanks["biller"])
        runner.runInline(t.id)
        assertEquals("done", stateOf(t.id, "read")); assertEquals("done", stateOf(t.id, "remind"))
        val remindAt = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(sched.at.getValue("${t.id}/remind")), zone)
        assertEquals(today.plusDays(8), remindAt.toLocalDate()); assertEquals(9, remindAt.hour)
        assertEquals("planned", stateOf(t.id, "pay"))                      // waits for "how will you pay?"
        val open = runner.openQuestions(t.id).map { it.id }
        assertEquals(listOf("how"), open)                                   // the UPI ID question only matters with a UPI ID
        assertNull(runner.answer(t.id, "how", Recipes.UPI_ID))
        assertEquals(listOf("payee"), runner.openQuestions(t.id).map { it.id })
        assertNotNull(runner.answer(t.id, "payee", "not a upi id"))
        assertNull(runner.answer(t.id, "payee", "tatapower.bill@hdfcbank"))
        runner.runInline(t.id)
        assertEquals("waiting_approval", stateOf(t.id, "pay"))
        val a = store.approvals(t.id).single { it.state == "pending" }
        val warnings = a.card.getJSONArray("warnings").toString()
        assertTrue(warnings, warnings.contains("First payment"))
        assertEquals("Waiting for your approval", store.task(t.id)!!.nextLine)
        assertTrue(runner.approve(a.id, true))
        runner.runInline(t.id)
        assertEquals("your_turn", stateOf(t.id, "pay"))
        val act = runner.handOff(t.id, "pay")!!
        assertEquals("upi", act.getString("type")); assertEquals("1240.00", act.getString("am")); assertEquals("tatapower.bill@hdfcbank", act.getString("pa"))
        runner.payResult(t.id, "pay", "success", "TESTREF123")
        runner.runInline(t.id)
        assertEquals("done", stateOf(t.id, "paid"))
        assertNotNull(cards.card(7)!!.paidAt)
        assertEquals("done", store.task(t.id)!!.state)
        assertEquals(-1, log.verify())
        val said = log.entries(t.id).map(log::sentence)
        assertTrue(said.toString(), said.any { it.startsWith("Paid ₹1240.00 to tatapower.bill@hdfcbank") })
        assertEquals(listOf("tatapower.bill@hdfcbank" to 1240.0), log.paid())
        // a second bill to the same payee no longer warns "first payment"
        assertTrue(PaymentSafety.check(1300.0, "tatapower.bill@hdfcbank", "Tata Power", "Tata Power", "pay it", log.paid(), null).warnings.none { it.startsWith("First") })
    }

    @Test fun inAppPaymentNeedsNoApprovalAndDefaultsAfterGrace() {
        bill()
        val t = runner.create(Goal("Pay the electricity bill", cardId = 7), planner)
        runner.runInline(t.id)
        now += Questions.GRACE + 1_000
        runner.runInline(t.id)
        assertEquals(Recipes.IN_APP, store.task(t.id)!!.blanks["how"])
        assertEquals("your_turn", stateOf(t.id, "pay"))
        assertTrue(store.approvals(t.id).isEmpty())
        runner.yourTurnDone(t.id, "pay", true)
        runner.runInline(t.id)
        assertEquals("done", store.task(t.id)!!.state)
        assertTrue(log.entries(t.id).any { it.action == "you_paid" })
    }

    @Test fun safetyBlocksAboveTheLimitAndUnknownResultsAsk() {
        val t = runner.create(Goal("Pay Ravi ₹2,500 for dinner at ravi.k@okaxis"), planner, limit = 1000.0)
        assertEquals("pay_person", t.recipe)
        assertEquals("2500", t.blanks["amount"]); assertEquals("ravi.k@okaxis", t.blanks["payee"]); assertEquals("Ravi", t.blanks["to"])
        runner.runInline(t.id)
        val q = runner.openQuestions(t.id).single()
        assertEquals("fail:pay", q.id); assertEquals(listOf(Runner.MYSELF, Runner.LEAVE), q.options)
        assertTrue(q.text.contains("more than this task may spend"))
        runner.setLevel(t.id, Runner.BALANCED, 5000.0)
        assertNull(runner.answer(t.id, "fail:pay", Runner.LEAVE))
        assertEquals("skipped", stateOf(t.id, "pay"))

        val t2 = runner.create(Goal("Send ₹300 to asha@oksbi, it's Asha's share"), planner)
        runner.runInline(t2.id)
        runner.approve(store.approvals(t2.id).single().id, true)
        runner.runInline(t2.id)
        runner.handOff(t2.id, "pay")
        runner.payResult(t2.id, "pay", "unknown")
        assertEquals("went:pay", runner.openQuestions(t2.id).single().id)
        // a payment never re-runs blindly after a restart either
        runner.answer(t2.id, "went:pay", Runner.NO_TRY)
        runner.runInline(t2.id)                                             // asks for approval again
        assertEquals("waiting_approval", stateOf(t2.id, "pay"))
        runner.approve(store.approvals(t2.id).last().id, true)
        runner.runInline(t2.id); runner.handOff(t2.id, "pay")
        runner.resumeAll()
        assertEquals("went:pay", runner.openQuestions(t2.id).single().id)
    }

    @Test fun declinedApprovalSkipsWhatFollows() {
        bill()
        val t = runner.create(Goal("Pay the electricity bill to tatapower.bill@hdfcbank", cardId = 7), planner)
        runner.answer(t.id, "how", Recipes.UPI_ID)
        runner.runInline(t.id)
        runner.approve(store.approvals(t.id).single().id, false)
        runner.runInline(t.id)
        assertEquals("skipped", stateOf(t.id, "pay")); assertEquals("skipped", stateOf(t.id, "paid"))
        assertNull(cards.card(7)!!.paidAt)
    }

    @Test fun tripFromTreeWritesPlanAndCalendar() {
        tree = TreeInfo("t1", "Goa in March", "a week in south Goa", JSONObject().put("pattern", JSONArray().put(JSONObject().put("text", "Most saves are quiet south Goa beaches."))),
            listOf(DotInfo("Agonda beach huts", "quiet huts", "https://example.com/agonda", "save"), DotInfo("Palolem kayaking", "kayak at dawn", null, "save")))
        cards.all += CardInfo(9, "passport", "Passport", "Passport", null, null, null, "2027-03-12", "confirmed", null)
        val t = runner.create(Goal("Plan the Goa trip from my tree, 10-14 March", treeId = "t1"), planner)
        assertEquals("plan_outing", t.recipe)
        assertEquals("Goa", t.blanks["place"]); assertEquals("2027-03-10", t.blanks["from"]); assertEquals("2027-03-14", t.blanks["to"])
        runner.runInline(t.id)
        assertEquals(listOf("people"), runner.openQuestions(t.id).map { it.id })   // suggested 1, taken after ten minutes
        now += Questions.GRACE + 1
        runner.runInline(t.id)
        val doc = store.step(t.id, "plan")!!.args.getString("doc")
        assertTrue(doc, doc.contains("# Plan: Goa") && doc.contains("4 nights") && doc.contains("Agonda beach huts"))
        assertTrue(doc, doc.contains("expires 12 Mar 2027, before you're back"))
        val cal = store.step(t.id, "cal")!!
        assertEquals("your_turn", cal.state)
        assertEquals("2027-03-10", cal.args.getJSONObject("action").getString("startDate"))
        assertTrue(sched.at.containsKey("${t.id}/book") && sched.at.containsKey("${t.id}/pack"))
        runner.yourTurnDone(t.id, "cal", true)
        assertEquals("done", store.task(t.id)!!.state)
    }

    @Test fun changingAnAnswerRedoesReversibleSteps() {
        val t = runner.create(Goal("Plan a trip to Pune next weekend"), planner)
        runner.answer(t.id, "people", "2")
        runner.runInline(t.id)
        val first = store.step(t.id, "plan")!!.args.getString("doc")
        assertNull(runner.change(t.id, "people", "3"))
        runner.runInline(t.id)
        val second = store.step(t.id, "plan")!!.args.getString("doc")
        assertFalse(first.contains("3 people")); assertTrue(second, second.contains("3 people"))
    }

    @Test fun askFirstNeedsAGoAhead() {
        val t = runner.create(Goal("Find out about solar panels for a flat"), planner, autonomy = Runner.ASK_FIRST)
        assertEquals("research", t.recipe)
        runner.runInline(t.id)
        assertTrue(store.steps(t.id).all { it.state == "planned" })
        assertEquals("Waiting for your go-ahead", store.task(t.id)!!.nextLine)
        runner.approve(store.approvals(t.id).single().id, true)
        runner.runInline(t.id)
        assertEquals("done", stateOf(t.id, "notes"))
        val look = store.step(t.id, "look")!!.args.getJSONObject("action")
        assertTrue(look.getString("url").startsWith("https://html.duckduckgo.com/html/?q=Solar+panels"))
    }

    @Test fun unknownGoalBecomesAChecklistAndDeleteDestroysTheKey() {
        val t = runner.create(Goal("Sort out the garage"), planner)
        assertEquals("checklist", t.recipe)
        runner.runInline(t.id)
        assertTrue(store.step(t.id, "list")!!.args.getString("doc").contains("Sort out the garage"))
        runner.log(t.id, "list", "page", "example.com", "opened", "a test page")
        runner.delete(t.id)
        assertNull(store.task(t.id))
        assertEquals(1, log.entries(t.id).size)                            // the record of what was done stays
        assertTrue(sched.at.keys.none { it.startsWith(t.id) })
    }

    @Test fun memoryAnswersOnlyWhenTheLineSaysSo() {
        val lines = listOf(1L to "I live in Pune with two flatmates", 2L to "I prefer morning workouts")
        val said = Model { _, _, _ -> """{"known":true,"line":1,"answer":"3","sure":true}""" }
        assertNull(Questions.fromMemory(said, Recipes.PLAN_OUTING.blank("people")!!, lines, today))   // "3" is not in the line
        val ok = Model { _, _, _ -> """{"known":true,"line":2,"answer":"07:00","sure":true}""" }
        assertNull(Questions.fromMemory(ok, Recipes.ROUTINE.blank("time")!!, lines, today))
        val good = Model { _, _, _ -> """{"known":true,"line":2,"answer":"Mon","sure":true}""" }
        assertNotNull(Questions.fromMemory(good, Recipes.ROUTINE.blank("days")!!, lines, today))
        assertNull(Questions.fromMemory(good, Recipes.PAY_BILL.blank("due")!!, lines, today))          // never a date
    }

    @Test fun modelPicksOnlyAmongCandidatesAndGroundsBlanks() {
        val m = Model { _, _, _ -> """{"recipe":"send_message","blanks":{"to":"Meera","about":"happy birthday and see you Sunday","biller":"Invented Corp"}}""" }
        val p = Planner(m, cards, { null }).plan(Goal("wish Meera happy birthday and say see you Sunday"), today)
        assertEquals("send_message", p.recipe.id)
        assertEquals("Meera", p.blanks["to"]?.v)
        assertNull(p.blanks["biller"])
    }
}

class TaskTextTest {
    private val today = LocalDate.of(2026, 12, 13)   // a Sunday

    @Test fun dates() {
        assertEquals(listOf(today.plusDays(1)), TaskText.datesIn("call the dentist tomorrow", today))
        assertEquals(listOf(LocalDate.of(2027, 3, 10), LocalDate.of(2027, 3, 14)), TaskText.datesIn("Goa 10-14 March", today))
        assertEquals(listOf(LocalDate.of(2026, 12, 18)), TaskText.datesIn("by next friday", today))
        assertEquals(listOf(LocalDate.of(2027, 1, 5)), TaskText.datesIn("due on 5th Jan", today))
        assertEquals(listOf(LocalDate.of(2026, 12, 19)), TaskText.datesIn("this weekend", today))
        assertEquals(listOf(LocalDate.of(2026, 12, 27)), TaskText.datesIn("in 2 weeks", today))
        assertTrue(TaskText.datesIn("pay the bill", today).isEmpty())
    }

    @Test fun moneyIdsAndMasks() {
        assertEquals(1240.5, TaskText.amountIn("pay ₹1,240.50 now")!!, 0.0)
        assertEquals(300.0, TaskText.amountIn("send 300 rupees")!!, 0.0)
        assertEquals("1,25,000", TaskText.rupees(125000.0))
        assertTrue(TaskText.isVpa("name.k@okhdfcbank")); assertFalse(TaskText.isVpa("name@gmail.com")); assertFalse(TaskText.isVpa("hello"))
        assertEquals("card •••• 1111", TaskText.mask("card 4111 1111 1111 1111"))
        assertEquals("ref 1234567890", TaskText.mask("ref 1234567890"))
        assertEquals("•••••••••4F", "•" + TaskText.mask("ABCDE1234F"))
        assertEquals(null, TaskText.url("http://insecure.example.com")); assertEquals("https://example.com", TaskText.url("example.com"))
        assertTrue(TaskText.sameSite("pay.example.com", "www.example.com")); assertFalse(TaskText.sameSite("example.com.evil.net", "example.com"))
    }

    @Test fun timeExpressions() {
        val now = ZonedDateTime.of(2026, 12, 13, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
        val b = mapOf("due" to "2026-12-20", "time" to "18:30", "days" to "Mon,Wed")
        assertEquals(LocalDate.of(2026, 12, 18), TaskText.at("due-2d@09:00", b, now)!!.toLocalDate())
        assertEquals(18, TaskText.at("due@{time}", b, now)!!.hour)
        assertEquals(LocalDate.of(2026, 12, 14), TaskText.at("next:days@{time}", b, now)!!.toLocalDate())
        assertNull(TaskText.at("expiry-2d@09:00", b, now))
        assertEquals("07:00", TaskText.time("7 am")); assertEquals("19:30", TaskText.time("7:30 pm"))
    }
}
