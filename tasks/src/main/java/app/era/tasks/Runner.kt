package app.era.tasks

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The task runner (laptop runner.py, without the cloud). One pass over a task settles its questions, starts every step that
 * may start and works out its state and "what happens next" line. Executors run outside the runner's lock (the app runs them
 * on a worker; tests call them inline) and their outcomes come back through [apply].
 *
 * Approvals: a `pay` step always asks, with a payment safety check and a biometric check in the app. Drafts are sent by the
 * person, and the in-app browser asks at the final button itself, so neither is gated here. "Ask first" needs one go-ahead.
 */
class Runner(
    val store: TaskStore, val log: OutsideLog, private val executors: Map<String, Executor>,
    private val cards: CardSource?, private val scheduler: Scheduler?,
    private val clock: () -> Long = System::currentTimeMillis, private val zone: ZoneId = ZoneId.systemDefault(),
    private val payLimit: () -> Double? = { null },
    private val model: Model? = null, private val memory: (String) -> List<Pair<Long, String>> = { emptyList() },
) {
    companion object {
        const val ASK_FIRST = "ask_first"; const val BALANCED = "balanced"; const val HANDS_OFF = "hands_off"
        val LEVELS = listOf(ASK_FIRST, BALANCED, HANDS_OFF)
        val ENDED = setOf("done", "failed", "cancelled")
        val STEP_OVER = setOf("done", "skipped", "failed")
        const val MAX_TRIES = 3
        val BACKOFF = listOf(20_000L, 120_000L)
        const val APPROVAL_TTL = 30 * 60_000L
        const val TRY = "Try again"; const val MYSELF = "I'll do it myself"; const val LEAVE = "Leave it out"
        const val YES = "Yes, it went through"; const val NO_TRY = "No, try again"
        const val START = "_start"
    }

    private val lock = Any()
    private fun today() = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
    fun recipe(t: Task) = Recipes.byId(t.recipe) ?: Recipes.CHECKLIST
    fun title(t: Task, s: Step) = TaskText.fill(s.title, t.blanks, recipe(t), t.goal, today())

    // -- making a task -----------------------------------------------------------------------------------------------

    /** Plans the goal (model calls happen here, before any lock), tries memory for every question, and stores the task. */
    fun create(goal: Goal, planner: Planner, autonomy: String = BALANCED, limit: Double? = null): Task {
        val plan = planner.plan(goal, today())
        val blanks = plan.blanks.toMutableMap()
        val questions = mutableListOf<Question>()
        val lines by lazy { memory(goal.text) }
        for (b in plan.recipe.blanks) {
            if (b.internal || blanks.containsKey(b.key) || !b.required) continue
            val found = Questions.fromMemory(model, b, lines, today())
            if (found != null) { blanks[b.key] = found; continue }
            questions += Question("", b.key, b.type, b.ask, b.options, b.default, b.critical, null, null, null)
        }
        val t = synchronized(lock) {
            store.create(goal.text, plan.copy(blanks = blanks), autonomy.takeIf { it in LEVELS } ?: BALANCED, limit, questions.take(Recipes.MAX_QUESTIONS))
        }
        refresh(t.id)
        return store.task(t.id)!!
    }

    // -- one pass ----------------------------------------------------------------------------------------------------

    private fun needed(b: Blank, blanks: Map<String, String>) = b.askIf == null || blanks[b.askIf.first] == b.askIf.second
    private fun settled(r: Recipe, k: String, blanks: Map<String, String>): Boolean {
        val b = r.blank(k) ?: return true
        return blanks.containsKey(k) || !b.required || b.internal || !needed(b, blanks)
    }

    /** Open questions the person should see now: situational ones, and blank questions some step still waits on. */
    fun openQuestions(id: String): List<Question> {
        val t = store.task(id) ?: return emptyList()
        val r = recipe(t); val blanks = t.blanks; val steps = store.steps(id)
        return store.questions(id).filter { q ->
            q.open && (q.situational || (r.blank(q.id)?.let { b -> needed(b, blanks) && !blanks.containsKey(q.id) } == true &&
                steps.any { !it.over && q.id in it.needs }))
        }
    }

    fun tick(id: String): List<Start> = synchronized(lock) {
        val t0 = store.task(id) ?: return emptyList()
        if (!t0.active || t0.state == "paused") return emptyList()
        val now = clock(); val r = recipe(t0)
        if (t0.autonomy == ASK_FIRST && !t0.counters.optBoolean("go")) {
            if (store.approvals(id).none { it.step == START && it.state == "pending" }) store.addApproval(id, START, startCard(t0), Long.MAX_VALUE / 4)
            refreshIn(id); return emptyList()
        }
        settle(id, now)
        val starts = mutableListOf<Start>()
        for (s0 in store.steps(id)) {
            val cur = store.steps(id).associateBy { it.id }
            val s = cur.getValue(s0.id)
            if (s.state == "waiting_approval") {
                val a = store.approvals(id).lastOrNull { it.step == s.id }
                if (a == null || (a.state == "pending" && now > a.expires)) { a?.let { store.setApproval(it.id, "expired") }; store.updateStep(s, "planned") } else continue
            }
            if (store.step(id, s.id)!!.state != "planned") continue
            if (s.after.any { cur[it]?.over == false }) continue
            val dropped = s.follows.firstOrNull { cur[it]?.state in setOf("skipped", "failed") }
            if (dropped != null) { store.updateStep(s, "skipped", note("Left out with “${title(t0, cur.getValue(dropped))}”")); continue }
            if (s.follows.any { cur[it]?.state != "done" }) continue
            val t = store.task(id)!!; val blanks = t.blanks
            if (s.needs.any { !settled(r, it, blanks) }) continue
            if ((s.nextAt ?: 0) > now) continue
            if (s.kind == "pay" && blanks["how"] != Recipes.IN_APP && store.approvals(id).none { it.step == s.id && it.state == "approved" }) {
                gatePay(t, s); continue
            }
            store.updateStep(s, "running")
            starts += Start(t, s.copy(state = "running"), r, blanks, store.steps(id).filter { it.id != s.id }, now)
        }
        refreshIn(id)
        starts
    }

    fun tickAll(): List<Start> = store.active().flatMap { tick(it.id) }

    private fun settle(id: String, now: Long) {
        val t = store.task(id) ?: return
        for (q in openQuestions(id)) {
            if (q.askedAt == null) { store.asked(id, q.id, now); continue }
            if (!q.mustWait && now >= q.askedAt + Questions.grace(t.autonomy)) {
                store.answer(id, q.id, q.suggested, "default")
                if (!q.situational) store.setBlank(id, q.id, q.suggested, "default")
            }
        }
        // hands off: an optional question takes its default at once
        if (t.autonomy == HANDS_OFF) for (q in openQuestions(id)) if (!q.mustWait) {
            store.answer(id, q.id, q.suggested, "default"); if (!q.situational) store.setBlank(id, q.id, q.suggested, "default")
        }
    }

    private fun gatePay(t: Task, s: Step) {
        val b = t.blanks
        val amount = TaskText.money(b["amount"]); val payee = b["payee"]
        val name = b["biller"] ?: b["to"] ?: ""
        val issuer = t.cardId?.let { cards?.card(it)?.issuer }
        val safety = PaymentSafety.check(amount, payee, name, issuer, t.goal, log.paid(), t.limit ?: payLimit())
        if (safety.blocks.isNotEmpty()) { askAboutFailure(s, safety.blocks.joinToString(". ") + ".", allowTry = false); return }
        val card = JSONObject().put("head", "Pay ₹${TaskText.rupees(amount!!)} to $name").put("pays", true)
            .put("amount", Planner.fmt(amount)).put("payee", payee).put("name", name)
            .put("lines", JSONArray(listOfNotNull("To: $name ($payee)", "Amount: ₹${TaskText.rupees(amount)}",
                b["note"]?.takeIf { it.isNotBlank() }?.let { "Note: $it" },
                "You'll pick your UPI app and enter your PIN there. ERA never sees it.")))
            .put("warnings", JSONArray(safety.warnings))
        store.addApproval(t.id, s.id, card, APPROVAL_TTL)
        store.updateStep(s, "waiting_approval", note("Waiting for your approval"))
    }

    private fun startCard(t: Task): JSONObject {
        val steps = store.steps(t.id)
        val kinds = steps.groupingBy { it.kind }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }
        return JSONObject().put("head", "Start this plan?").put("lines", JSONArray(listOf(
            "${steps.size} steps ($kinds)", "${store.questions(t.id).count { it.open }} questions",
            "Nothing starts and nothing is logged before you say yes.")))
    }

    private fun note(text: String, extra: JSONObject? = null) = (extra ?: JSONObject()).put("note", text).put("at", clock())

    // -- outcomes ----------------------------------------------------------------------------------------------------

    fun apply(start: Start, o: Outcome) = apply(start.task.id, start.step.id, o)

    fun apply(task: String, stepId: String, o: Outcome): Unit = synchronized(lock) {
        val s = store.step(task, stepId) ?: return
        if (s.state != "running") return   // cancelled, paused or reset while it ran
        when (o) {
            is Outcome.Done -> {
                o.blanks.forEach { (k, v) -> store.setBlank(task, k, v, "step") }
                val args = s.args; o.data?.let { d -> d.keys().forEach { args.put(it, d.get(it)) } }
                store.updateStep(s, "done", note(o.note), args); store.bump(task, "self")
            }
            is Outcome.Skip -> store.updateStep(s, "skipped", note(o.note))
            is Outcome.YourTurn -> store.updateStep(s, "your_turn", note(o.note), s.args.put("action", o.action))
            is Outcome.Ask -> {
                val args = s.args; o.data?.let { d -> d.keys().forEach { args.put(it, d.get(it)) } }
                store.addQuestion(task, o.q.copy(task = task, askedAt = clock()))
                store.updateStep(s, "waiting_input", note(o.q.text), args)
            }
            is Outcome.Retry -> {
                val tries = s.tries + 1
                if (tries >= MAX_TRIES) askAboutFailure(s.copy(tries = tries), o.note)
                else store.updateStep(s, "planned", note("${o.note}. Trying again shortly"), tries = tries, nextAt = clock() + BACKOFF[tries - 1])
            }
            is Outcome.Failed -> askAboutFailure(s, o.note)
        }
        refreshIn(task)
    }

    /** A step that failed for good: what happened, and what now? "Try again" is not offered a third time. */
    private fun askAboutFailure(s: Step, what: String, allowTry: Boolean = true) {
        val t = store.task(s.task) ?: return
        val agains = s.result.optInt("agains")
        val opts = if (allowTry && agains < 2) listOf(TRY, MYSELF, LEAVE) else listOf(MYSELF, LEAVE)
        store.addQuestion(s.task, Question(s.task, "fail:${s.id}", "choice", "${title(t, s)}: $what What now?", opts, null, true, null, null, clock()))
        store.updateStep(s, "waiting_input", note(what, JSONObject().put("agains", agains)), tries = s.tries)
    }

    // -- the person --------------------------------------------------------------------------------------------------

    /** Records an answer. Null when it was taken; otherwise what was wrong with it, in plain words. */
    fun answer(task: String, qid: String, raw: String?): String? = synchronized(lock) {
        val q = store.question(task, qid) ?: return "That question is gone"
        val t = store.task(task) ?: return "That task is gone"
        val v = Questions.normalise(q.type, raw, q.options, today()) ?: return when (q.type) {
            "date" -> "Give a date, like 15 March"; "amount", "number" -> "Give a number"; "vpa" -> "A UPI ID looks like name@bank"
            "phone" -> "Give a 10-digit mobile number"; "url" -> "Give a website starting with https://"; "time" -> "Give a time, like 10:30 or 7 pm"
            else -> "Pick one of the options"
        }
        store.answer(task, qid, v, "you"); store.bump(task, "asked")
        if (q.situational) situational(t, q, v)
        else {
            val old = t.blanks[qid]
            store.setBlank(task, qid, v, "you")
            if (old != null && old != v) redo(task, setOf(qid))
        }
        refreshIn(task); null
    }

    /** Changes a blank the person can see (an answer found in memory, a suggestion taken). */
    fun change(task: String, key: String, raw: String?): String? = synchronized(lock) {
        val t = store.task(task) ?: return "That task is gone"
        val b = recipe(t).blank(key) ?: return "Not a detail of this task"
        val v = Questions.normalise(b.type, raw, b.options, today()) ?: return "That doesn't look right for “${b.ask}”"
        val old = t.blanks[key]
        store.setBlank(task, key, v, "you")
        store.question(task, key)?.takeIf { it.open }?.let { store.answer(task, key, v, "you") }
        if (old != v) redo(task, setOf(key))
        refreshIn(task); null
    }

    /** Steps done on an old answer run again, if they can; a payment waiting for approval is asked afresh. */
    private fun redo(task: String, keys: Set<String>) {
        val steps = store.steps(task)
        val reset = mutableSetOf<String>()
        fun can(s: Step) = s.effect in setOf("none", "reversible") || s.state in setOf("your_turn", "waiting_approval", "waiting_input", "planned")
        steps.filter { s -> s.needs.any { it in keys } && s.state != "planned" && can(s) && !(s.effect in setOf("commit", "pay") && s.state == "done") }
            .forEach { reset += it.id }
        var grew = true
        while (grew) { grew = false
            steps.filter { it.id !in reset && (it.after + it.follows).any { d -> d in reset } && it.state != "planned" && can(it) && !(it.effect in setOf("commit", "pay") && it.state == "done") }
                .forEach { reset += it.id; grew = true }
        }
        for (s in steps.filter { it.id in reset }) {
            store.approvals(task).filter { it.step == s.id && it.state in setOf("pending", "approved") }.forEach { store.setApproval(it.id, "expired") }
            store.questions(task).filter { it.id.endsWith(":${s.id}") && it.open }.forEach { store.answer(task, it.id, "", "replaced") }
            store.updateStep(s, "planned", note("Running again with your new answer"), tries = 0, nextAt = null)
        }
    }

    private fun situational(t: Task, q: Question, v: String) {
        val s = store.step(t.id, q.step) ?: return
        when (q.id.substringBefore(':')) {
            "fail" -> when (v) {
                TRY -> store.updateStep(s, "planned", note("Trying again", JSONObject().put("agains", s.result.optInt("agains") + 1)), tries = 0, nextAt = null)
                MYSELF -> store.updateStep(s, "your_turn", note("Over to you. Tell ERA when it's done"), s.args.put("action", JSONObject().put("type", "self")))
                else -> store.updateStep(s, "skipped", note("Left out"))
            }
            "went" -> when (v) {
                YES -> {
                    if (s.kind == "pay") log(t.id, s.id, "upi", s.args.optJSONObject("action")?.optString("pa") ?: "UPI", "paid",
                        "you said it went through", amount = s.args.optJSONObject("action")?.optString("am"))
                    usedApprovals(t.id, s.id); store.updateStep(s, "done", note("You said it went through"))
                }
                NO_TRY -> { usedApprovals(t.id, s.id); store.updateStep(s, "planned", note("Trying again"), s.args.apply { remove("handedOff") }, tries = 0, nextAt = null) }
                else -> { usedApprovals(t.id, s.id); store.updateStep(s, "skipped", note("Left out")) }
            }
            "pick" -> {
                val choices = s.args.optJSONArray("choices") ?: JSONArray()
                val c = (0 until choices.length()).map { choices.getJSONObject(it) }.firstOrNull { it.optString("title").take(80) == v }
                c?.optString("url")?.let(TaskText::url)?.let { store.setBlank(t.id, "pick_url", it, "you") }
                store.updateStep(s, "done", note("You picked “$v”"))
            }
        }
    }

    private fun usedApprovals(task: String, step: String) =
        store.approvals(task).filter { it.step == step && it.state == "approved" }.forEach { store.setApproval(it.id, "used") }

    /** Yes or no on an approval card. The app asks for a biometric check before it calls this with yes. */
    fun approve(id: Long, yes: Boolean): Boolean = synchronized(lock) {
        val a = store.approval(id) ?: return false
        if (a.state != "pending") return false
        val s = store.step(a.task, a.step)
        if (clock() > a.expires) { store.setApproval(id, "expired"); s?.let { store.updateStep(it, "planned") }; refreshIn(a.task); return false }
        store.setApproval(id, if (yes) "approved" else "declined"); store.bump(a.task, "approvals")
        if (a.step == START) {
            val t = store.task(a.task)!!
            if (yes) { t.counters.put("go", true); store.saveTask(t) } else { store.saveTask(t, "cancelled", "You didn't start it"); scheduler?.cancel(a.task) }
        } else if (s != null) {
            if (yes) store.updateStep(s, "planned", note("Approved")) else store.updateStep(s, "skipped", note("You said no"))
        }
        refreshIn(a.task); true
    }

    /** The person did their part of a step (opened the calendar, sent the draft, finished in the browser), or left it. */
    fun yourTurnDone(task: String, stepId: String, done: Boolean, what: String? = null) = synchronized(lock) {
        val s = store.step(task, stepId) ?: return
        if (s.state != "your_turn") return
        val type = s.args.optJSONObject("action")?.optString("type")
        if (done && type == "self_pay") log(task, stepId, "upi", s.args.optJSONObject("action")?.optString("name") ?: "UPI", "you_paid",
            "₹${s.args.optJSONObject("action")?.optString("am") ?: s.args.optJSONObject("action")?.optString("amount")} to ${s.args.optJSONObject("action")?.optString("name")}")
        store.updateStep(s, if (done) "done" else "skipped", note(what ?: if (done) "Done" else "Left out"))
        refreshIn(task)
    }

    /** Called just before the UPI app opens: the outside log says a payment was handed off, waiting for its result. */
    fun handOff(task: String, stepId: String): JSONObject? = synchronized(lock) {
        val s = store.step(task, stepId) ?: return null
        val a = s.args.optJSONObject("action") ?: return null
        if (s.state != "your_turn" || a.optString("type") != "upi") return null
        if (store.approvals(task).none { it.step == stepId && it.state == "approved" }) return null
        store.updateStep(s, args = s.args.put("handedOff", clock()))
        log(task, stepId, "upi", a.optString("pa"), "handed_off", a.optString("pn"), "waiting", amount = a.optString("am"))
        a
    }

    /** What the UPI app said. Only "success" marks the payment done; a missing answer asks the person. */
    fun payResult(task: String, stepId: String, status: String, ref: String? = null) = synchronized(lock) {
        val s = store.step(task, stepId) ?: return
        val a = s.args.optJSONObject("action") ?: return
        val t = store.task(task) ?: return
        val detail = ref?.let { mapOf("UPI reference" to it) }.orEmpty()
        when (status) {
            "success" -> {
                log(task, stepId, "upi", a.optString("pa"), "paid", a.optString("pn"), "done", amount = a.optString("am"), detail = detail)
                usedApprovals(task, stepId)
                store.updateStep(s, "done", note("Paid ₹${TaskText.money(a.optString("am"))?.let(TaskText::rupees)} to ${a.optString("pn")}" + (ref?.let { ". UPI ref $it" } ?: "")))
                store.bump(task, "self")
            }
            "failure", "cancelled" -> {
                log(task, stepId, "upi", a.optString("pa"), "paid", a.optString("pn"), if (status == "failure") "failed" else "undone", amount = a.optString("am"), detail = detail)
                usedApprovals(task, stepId)
                askAboutFailure(s, if (status == "failure") "Your UPI app said the payment didn't go through." else "The payment was cancelled in your UPI app.")
            }
            else -> {
                store.addQuestion(task, Question(task, "went:$stepId", "choice",
                    "Did the payment of ₹${a.optString("am")} to ${a.optString("pn")} go through? Check your UPI app's history.", listOf(YES, NO_TRY, LEAVE), null, true, null, null, clock()))
                store.updateStep(s, "waiting_input", note("Your UPI app didn't say whether it went through"))
            }
        }
        refreshIn(t.id)
    }

    /** Writes an outside-log entry for this task and counts it. */
    fun log(task: String?, step: String?, kind: String, target: String, action: String, what: String, outcome: String = "done",
            amount: String? = null, detail: Map<String, String> = emptyMap()): Long {
        val t = task?.let { store.task(it) }
        val id = log.record(task, kind, target, action, what, outcome, t?.goal, step, amount, detail)
        if (t != null && action != "handed_off") store.bump(t.id, "outside")
        return id
    }

    // -- the task as a whole -------------------------------------------------------------------------------------------

    fun pause(task: String) = synchronized(lock) { store.task(task)?.takeIf { it.active }?.let { store.saveTask(it, "paused", "Paused") } }
    fun resume(task: String) = synchronized(lock) { store.task(task)?.takeIf { it.state == "paused" }?.let { store.saveTask(it, "running"); refreshIn(task) } }
    fun cancel(task: String) = synchronized(lock) {
        val t = store.task(task) ?: return
        scheduler?.cancel(task)
        store.steps(task).filter { !it.over }.forEach { store.updateStep(it, "skipped", note("The task was cancelled")) }
        store.saveTask(t, "cancelled", "Cancelled. What was done stays done")
    }
    fun skip(task: String, stepId: String) = synchronized(lock) {
        store.step(task, stepId)?.takeIf { !it.over }?.let { s ->
            store.approvals(task).filter { it.step == stepId && it.state == "pending" }.forEach { store.setApproval(it.id, "expired") }
            store.questions(task).filter { it.step == stepId && it.open }.forEach { store.answer(task, it.id, "", "replaced") }
            store.updateStep(s, "skipped", note("You left it out"))
        }
        refreshIn(task)
    }
    fun again(task: String, stepId: String) = synchronized(lock) {
        val s = store.step(task, stepId) ?: return
        if (s.effect in setOf("commit", "pay") && s.state == "done") return
        store.updateStep(s, "planned", note("Running again"), tries = 0, nextAt = null)
        store.task(task)?.takeIf { it.state in ENDED && it.state != "cancelled" }?.let { store.saveTask(it, "running") }
        refreshIn(task)
    }
    fun setLevel(task: String, level: String, limit: Double?) = synchronized(lock) {
        val t = store.task(task) ?: return
        store.saveTask(t.copy(autonomy = level.takeIf { it in LEVELS } ?: BALANCED, limit = limit)); refreshIn(task)
    }
    fun delete(task: String) = synchronized(lock) { scheduler?.cancel(task); store.delete(task) }

    /** After a restart nothing is running. A step that was in the middle of something that can't be undone is never run again blindly. */
    fun resumeAll() = synchronized(lock) {
        for (t in store.active()) {
            for (s in store.steps(t.id)) {
                val handed = s.args.has("handedOff") && s.args.optJSONObject("action")?.optString("type") == "upi"
                if ((s.state == "running" && s.effect in setOf("commit", "pay")) || (s.state == "your_turn" && handed)) {
                    store.addQuestion(t.id, Question(t.id, "went:${s.id}", "choice", "${title(t, s)}: ERA was stopped while this was under way. Did it go through?",
                        listOf(YES, NO_TRY, LEAVE), null, true, null, null, clock()))
                    store.updateStep(s, "waiting_input", note("Interrupted by a restart"))
                } else if (s.state == "running") store.updateStep(s, "planned")
            }
            refreshIn(t.id)
        }
    }

    /** The next moment a pass has something to do (a default answer, a retry, an approval running out). */
    fun nextDue(): Long? = store.active().filter { it.state != "paused" }.flatMap { t ->
        openQuestions(t.id).filter { !it.mustWait && it.askedAt != null }.map { it.askedAt!! + Questions.grace(t.autonomy) } +
            store.steps(t.id).filter { it.state == "planned" && it.nextAt != null }.map { it.nextAt!! } +
            store.approvals(t.id).filter { it.state == "pending" && it.step != START }.map { it.expires }
    }.minOrNull()

    fun refresh(task: String) = synchronized(lock) { refreshIn(task) }

    private fun refreshIn(task: String) {
        val t = store.task(task) ?: return
        if (t.state in ENDED || t.state == "paused") return
        val steps = store.steps(task)
        val open = openQuestions(task)
        val pending = store.approvals(task).filter { it.state == "pending" }
        val (state, line) = when {
            steps.all { it.over } -> (if (steps.any { it.state == "done" }) "done" else "failed") to
                (if (steps.any { it.state == "done" }) "Done" else "Nothing could be done")
            pending.isNotEmpty() -> "waiting" to (if (pending.any { it.step == START }) "Waiting for your go-ahead" else "Waiting for your approval")
            open.any { it.mustWait } -> "waiting" to "Waiting for your answer"
            steps.any { it.state == "your_turn" } -> "waiting" to "Your turn: ${title(t, steps.first { it.state == "your_turn" })}"
            open.isNotEmpty() -> "running" to open.first { !it.mustWait }.let { q ->
                val at = (q.askedAt ?: clock()) + Questions.grace(t.autonomy)
                val local = Instant.ofEpochMilli(at).atZone(zone)
                "Going with what I suggested at %d:%02d unless you choose".format(local.hour, local.minute)
            }
            steps.any { it.state == "running" } -> "running" to "Working on it"
            steps.any { it.state == "planned" && (it.nextAt ?: 0) > clock() } -> "running" to "Trying again shortly"
            else -> "running" to "Working on it"
        }
        if (state != t.state || line != t.nextLine) store.saveTask(t, state, line)
    }

    /** Runs every startable step inline until nothing more starts: for tests and for quick steps on the phone. */
    fun runInline(task: String, maxPasses: Int = 10) {
        repeat(maxPasses) {
            val starts = tick(task)
            if (starts.isEmpty()) return
            starts.forEach { st -> apply(st, runCatching { executors[st.step.tool]?.run(st) ?: Outcome.Failed("ERA can't do this kind of step") }
                .getOrElse { Outcome.Retry(it.message ?: "Something went wrong") }) }
        }
    }

    fun executor(tool: String) = executors[tool]
}
