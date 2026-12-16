package app.era.tasks

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** What a step's executor hands back to the runner (laptop Outcome). Executors never write the task themselves. */
sealed class Outcome {
    data class Done(val note: String, val blanks: Map<String, String> = emptyMap(), val data: JSONObject? = null) : Outcome()
    data class Skip(val note: String) : Outcome()
    /** The step is the person's: the action says what the app should open for them (calendar, draft, browser, UPI app). */
    data class YourTurn(val note: String, val action: JSONObject) : Outcome()
    data class Ask(val q: Question, val data: JSONObject? = null) : Outcome()
    data class Retry(val note: String) : Outcome()
    data class Failed(val note: String) : Outcome()
}

data class Start(val task: Task, val step: Step, val recipe: Recipe, val blanks: Map<String, String>, val earlier: List<Step>, val now: Long) {
    fun fill(t: String?) = TaskText.fill(t.orEmpty(), blanks, recipe, task.goal)
    /** For words that may leave the phone in a search: only public blanks, never a number, date or contact. */
    fun fillPublic(t: String?) = Regex("""\{(\w+)}""").replace(t.orEmpty()) { m ->
        val b = recipe.blank(m.groupValues[1])
        if (b?.public == true) blanks[b.key].orEmpty() else ""
    }.replace(Regex("\\s+"), " ").trim()
    val arg get() = step.args
}

fun interface Executor { fun run(s: Start): Outcome }

/** The executors of every tool a recipe names. Only reminders need the app (WorkManager); the rest build actions or documents. */
class Executors(private val cards: CardSource?, private val docs: Docs, private val scheduler: Scheduler?, private val zone: ZoneId = ZoneId.systemDefault()) {
    fun all(): Map<String, Executor> = mapOf(
        "check.card" to Executor(::checkCard), "check.paid" to Executor(::checkPaid), "decide" to Executor(::decide),
        "write.doc" to Executor(::write), "remind" to Executor(::remind), "calendar" to Executor(::calendar), "contact" to Executor(::contact),
        "draft" to Executor(::draft), "maps" to Executor(::maps), "search" to Executor(::search), "browser" to Executor(::browser), "upi" to Executor(::upi),
    )

    private fun now(s: Start) = ZonedDateTime.ofInstant(Instant.ofEpochMilli(s.now), zone)
    private fun today(s: Start) = now(s).toLocalDate()

    private fun checkCard(s: Start): Outcome {
        val id = s.task.cardId ?: return Outcome.Skip("Nothing from your Wallet was attached")
        val c = cards?.card(id) ?: return Outcome.Skip("The Wallet card is no longer there")
        val set = mutableMapOf<String, String>()
        for (b in s.recipe.blanks) if (s.blanks[b.key] == null) when (b.key) {
            "amount" -> c.amount?.let(TaskText::money)?.let { set["amount"] = Planner.fmt(it) }
            "due", "before" -> (c.due ?: c.expiry)?.let { set[b.key] = it }
            "expiry" -> (c.expiry ?: c.due)?.let { set["expiry"] = it }
            "biller", "insurer", "service" -> set[b.key] = c.issuer ?: c.title
        }
        val bits = listOfNotNull(c.amount?.let { "₹${TaskText.money(it)?.let(TaskText::rupees) ?: it}" },
            c.due?.let { "due ${TaskText.showDate(LocalDate.parse(it), today(s))}" }, c.expiry?.let { "expires ${TaskText.showDate(LocalDate.parse(it), today(s))}" })
        val paid = if (c.paidAt != null && s.recipe.id == "pay_bill") ". Your Wallet already marks it paid" else ""
        val check = if (c.status == "review") ". It's still marked “Check” in your Wallet: confirm the details are right" else ""
        return Outcome.Done("Read “${c.title}”" + (if (bits.isEmpty()) "" else ": ${bits.joinToString(", ")}") + paid + check, set)
    }

    private fun checkPaid(s: Start): Outcome {
        val id = s.task.cardId ?: return Outcome.Skip("No Wallet card to mark")
        val c = cards?.card(id) ?: return Outcome.Skip("The Wallet card is no longer there")
        cards.markPaid(id, s.now)
        return Outcome.Done("Marked “${c.title}” paid in your Wallet")
    }

    private fun decide(s: Start): Outcome {
        val cands = s.earlier.firstNotNullOfOrNull { it.args.optJSONArray("candidates") } ?: JSONArray()
        val list = (0 until cands.length()).map { cands.getJSONObject(it) }.sortedByDescending { it.optInt("score") + if (it.optBoolean("fits")) 1 else 0 }
        if (list.isEmpty()) return Outcome.Skip("Nothing saved to pick from yet")
        if (list.size == 1 || list[0].optInt("score") >= list[1].optInt("score") + 2) {
            val p = list[0]
            return Outcome.Done("Picked “${p.optString("title")}”, the clear best fit", TaskText.url(p.optString("url"))?.let { mapOf("pick_url" to it) }.orEmpty())
        }
        val top = list.take(4)
        val q = Question(s.task.id, "pick:${s.step.id}", "choice", "These fit. Which one?", top.map { it.optString("title").take(80) }, null, true, null, null, null)
        return Outcome.Ask(q, JSONObject().put("choices", JSONArray(top)))
    }

    private fun write(s: Start): Outcome {
        val d = docs.write(s.arg.optString("kind", "checklist"), s.task, s.recipe, s.blanks, today(s))
        val lines = d.markdown.lines().count { it.isNotBlank() }
        return Outcome.Done("Wrote “${d.title}” ($lines lines)", data = JSONObject().put("doc", d.markdown).put("doc_title", d.title).put("candidates", d.candidates))
    }

    private fun remind(s: Start): Outcome {
        val unless = s.arg.optString("unless")
        if (unless.isNotBlank() && s.earlier.any { it.id == unless && it.state == "done" }) return Outcome.Skip("No need: that's done already")
        val expr = s.arg.optString("at")
        var at = TaskText.at(expr, s.blanks, now(s)) ?: return Outcome.Skip("No date to remind you about")
        if (at.isBefore(now(s))) {
            val base = TaskText.at(expr.replace(Regex("[+-]\\d+d"), ""), s.blanks, now(s))
            if (base == null || base.toLocalDate().isBefore(today(s))) return Outcome.Skip("That date has passed")
            at = now(s).plusMinutes(5)
        }
        val text = s.fill(s.arg.optString("text").ifBlank { s.step.title })
        scheduler?.remind(s.task.id, s.step.id, at.toInstant().toEpochMilli())
        val time = "%d:%02d".format(at.hour, at.minute)
        return Outcome.Done("I'll remind you on ${TaskText.showDate(at.toLocalDate(), today(s))} at $time: “$text”",
            data = JSONObject().put("at", at.toInstant().toEpochMilli()).put("text", text))
    }

    private fun calendar(s: Start): Outcome {
        val a = JSONObject().put("type", "calendar").put("title", s.fill(s.arg.optString("title")).take(120))
        s.arg.optString("where").takeIf { it.isNotBlank() }?.let { w -> s.fill(w).takeIf { s.blanks[w.trim('{', '}')] != null }?.let { a.put("where", it) } }
        if (s.arg.optString("allday") == "1") {
            val from = s.blanks[s.arg.optString("start")] ?: return Outcome.Skip("No date for the calendar")
            val to = s.blanks[s.arg.optString("end")] ?: from
            a.put("allDay", true).put("startDate", from).put("endDate", to)
            return Outcome.YourTurn("Ready to add to your calendar: ${TaskText.showDate(LocalDate.parse(from), today(s))}" +
                if (to != from) " to ${TaskText.showDate(LocalDate.parse(to), today(s))}" else "", a)
        }
        val start = TaskText.at(s.arg.optString("start"), s.blanks, now(s)) ?: return Outcome.Skip("No date for the calendar")
        val begin = start.toInstant().toEpochMilli()
        a.put("allDay", false).put("begin", begin).put("end", begin + (s.arg.optString("minutes").toLongOrNull() ?: 60) * 60_000)
        s.arg.optString("repeat").takeIf { it.isNotBlank() }?.let { r ->
            val days = s.fill(r).split(',').map { it.trim().take(2).uppercase() }.filter { it in setOf("MO", "TU", "WE", "TH", "FR", "SA", "SU") }
            if (days.isNotEmpty()) a.put("rrule", "FREQ=WEEKLY;BYDAY=${days.joinToString(",")}")
        }
        return Outcome.YourTurn("Ready to add to your calendar: ${TaskText.showDate(start.toLocalDate(), today(s))} at %d:%02d".format(start.hour, start.minute), a)
    }

    private fun contact(s: Start): Outcome {
        val when_ = listOfNotNull(s.blanks["date"]?.let { TaskText.showDate(LocalDate.parse(it), today(s)) }, s.blanks["time"]?.let { "around $it" }).joinToString(" ")
        val text = "Hello, I'd like to book an appointment${if (when_.isNotBlank()) " on $when_" else ""}. Is there a slot?"
        return when (s.blanks["how"]) {
            "WhatsApp" -> Outcome.YourTurn("Ready to open WhatsApp with a message to ${s.fill("{who}")}",
                JSONObject().put("type", "draft").put("app", "WhatsApp").put("phone", s.blanks["wa"] ?: "").put("text", text))
            "Website" -> browserAction(s, s.blanks["site"], null)
            else -> s.blanks["phone"]?.let { Outcome.YourTurn("Ready to call ${s.fill("{who}")}", JSONObject().put("type", "dial").put("phone", it).put("say", text)) }
                ?: Outcome.Failed("There's no phone number to call")
        }
    }

    private fun draft(s: Start): Outcome {
        val w = s.earlier.lastOrNull { it.kind == "write" && it.args.has("doc") } ?: return Outcome.Failed("The message wasn't written")
        val app = s.blanks["app"] ?: "WhatsApp"
        return Outcome.YourTurn("Ready to open the draft in $app; you send it",
            JSONObject().put("type", "draft").put("app", app).put("text", w.args.optString("doc")).put("subject", w.args.optString("doc_title")))
    }

    private fun maps(s: Start): Outcome {
        val q = s.fill(s.arg.optString("q")).takeIf { it.isNotBlank() && s.blanks["place"] != null } ?: return Outcome.Skip("No place to look up")
        return Outcome.YourTurn("Ready to open $q in your maps app", JSONObject().put("type", "maps").put("q", q))
    }

    private fun search(s: Start): Outcome {
        val q = s.fillPublic(s.arg.optString("q")).takeIf { TaskText.keyWords(it).isNotEmpty() } ?: return Outcome.Skip("Nothing to search for")
        return Outcome.YourTurn("Ready to search for “$q” in ERA's browser, signed out", searchAction(q))
    }

    private fun browser(s: Start): Outcome {
        val official = s.arg.optString("official").takeIf { it.isNotBlank() }?.let { s.fill(it).lowercase() }
            ?.let { d -> OFFICIAL.entries.firstOrNull { d.contains(it.key) }?.value }
        return browserAction(s, TaskText.url(s.fill(s.arg.optString("url")).takeIf { s.arg.optString("url").let { u -> u.isNotBlank() && s.blanks[u.trim('{', '}')] != null } }) ?: official,
            s.fillPublic(s.arg.optString("search")).takeIf { TaskText.keyWords(it).isNotEmpty() })
    }

    private fun browserAction(s: Start, url: String?, search: String?): Outcome {
        val u = TaskText.url(url)
        if (u != null) return Outcome.YourTurn("Ready to open ${TaskText.host(u)} in ERA's browser. ERA fills what it knows and stops before any final button",
            JSONObject().put("type", "browser").put("url", u).put("hosts", JSONArray(listOf(TaskText.host(u)))).put("card", s.task.cardId ?: -1))
        if (search != null) return Outcome.YourTurn("ERA doesn't know the site, so it can search for “$search” first, signed out", searchAction(search))
        return Outcome.Failed("There's no website to open")
    }

    private fun searchAction(q: String) = JSONObject().put("type", "browser").put("search", q)
        .put("url", "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(q, "UTF-8")).put("hosts", JSONArray()).put("anyHost", true)

    private fun upi(s: Start): Outcome {
        val amount = TaskText.money(s.blanks["amount"]) ?: return Outcome.Failed("There's no amount")
        val name = (s.blanks["biller"] ?: s.blanks["to"] ?: "").take(50)
        if (s.blanks["how"] == Recipes.IN_APP) return Outcome.YourTurn("Pay ₹${TaskText.rupees(amount)} to $name in your UPI app's bill payments, then tell ERA",
            JSONObject().put("type", "self_pay").put("amount", Planner.fmt(amount)).put("name", name))
        val pa = s.blanks["payee"]?.takeIf(TaskText::isVpa) ?: return Outcome.Failed("There's no valid UPI ID")
        val note = (s.blanks["note"]?.takeIf { it.isNotBlank() } ?: if (s.recipe.id == "pay_bill") "$name bill" else "From ERA task").take(50)
        val ref = "ERA" + s.task.id.drop(1).take(10) + s.step.id.take(4) + (s.step.tries + s.step.result.optInt("agains"))
        return Outcome.YourTurn("Approved. Open your UPI app to pay ₹${TaskText.rupees(amount)} to $name; you enter your PIN there",
            JSONObject().put("type", "upi").put("pa", pa).put("pn", name).put("am", "%.2f".format(amount)).put("tn", note).put("tr", ref))
    }

    companion object {
        /** Official sites for renewing documents in India, used when the person gives none. */
        val OFFICIAL = linkedMapOf("passport" to "https://www.passportindia.gov.in", "driving" to "https://sarathi.parivahan.gov.in",
            "aadhaar" to "https://myaadhaar.uidai.gov.in", "pan" to "https://www.incometax.gov.in", "voter" to "https://voters.eci.gov.in")
    }
}

/** The payment safety check before every UPI handoff (PLAN.md §8C, §11). Blocks stop the payment; warnings go on the card. */
object PaymentSafety {
    data class Result(val blocks: List<String>, val warnings: List<String>)
    const val UPI_MAX = 100_000.0

    fun check(amount: Double?, payee: String?, name: String, issuer: String?, goal: String, paid: List<Pair<String, Double>>, limit: Double?): Result {
        val blocks = mutableListOf<String>(); val warns = mutableListOf<String>()
        if (payee == null || !TaskText.isVpa(payee)) blocks += "That UPI ID doesn't look right"
        if (amount == null || amount <= 0) blocks += "There's no amount to pay"
        if (amount != null && amount > UPI_MAX) blocks += "₹${TaskText.rupees(amount)} is more than ERA hands to a UPI app (₹1,00,000)"
        if (amount != null && limit != null && amount > limit) blocks += "₹${TaskText.rupees(amount)} is more than this task may spend (₹${TaskText.rupees(limit)})"
        if (payee != null && amount != null) {
            val before = paid.filter { it.first.equals(payee, true) }
            if (before.isEmpty()) warns += "First payment to $payee"
            else if (amount > 2 * before.maxOf { it.second }) warns += "More than twice what you've paid $payee before (at most ₹${TaskText.rupees(before.maxOf { it.second })})"
            if (paid.size >= 3) {
                val median = paid.map { it.second }.sorted()[paid.size / 2]
                if (amount > 3 * median) warns += "Much more than you usually pay (usually about ₹${TaskText.rupees(median)})"
            }
        }
        if (issuer != null && payee != null) {
            val iw = TaskText.keyWords(issuer).filter { it !in setOf("ltd", "limited", "pvt", "private", "company", "corporation", "board", "india") }
            val pw = (TaskText.words(payee.replace('@', ' ').replace('.', ' ')) + TaskText.words(name)).toSet()
            if (iw.isNotEmpty() && iw.none { w -> pw.any { it.contains(w.take(4)) || w.contains(it.take(4)) && it.length >= 4 } })
                warns += "The UPI ID doesn't mention “$issuer”: check it's really theirs"
        }
        TaskText.URGENT.find(goal)?.let { warns += "Your goal has words scammers use (“${it.value}”). Check the request is real" }
        return Result(blocks, warns)
    }
}
