package app.era.tasks

import app.era.wallet.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** What a task rests on, from outside the tasks module (the app adapts the Wallet, trees and saves). */
data class CardInfo(val id: Long, val type: String, val label: String, val title: String, val issuer: String?, val amount: String?,
                    val due: String?, val expiry: String?, val status: String, val paidAt: Long?)
interface CardSource {
    fun card(id: Long): CardInfo?
    fun cards(): List<CardInfo>
    fun markPaid(id: Long, at: Long)
}
data class DotInfo(val title: String, val gist: String, val url: String?, val kind: String)
data class TreeInfo(val id: String, val title: String, val purpose: String, val reading: JSONObject?, val dots: List<DotInfo>)
fun interface TreeSource { fun tree(id: String): TreeInfo? }
data class SaveInfo(val title: String, val url: String?, val text: String)
fun interface SaveSource { fun find(words: Set<String>, n: Int): List<SaveInfo> }
/** The text model: a JSON answer for a prompt and schema, or null when no model is there. */
fun interface Model { fun json(prompt: String, schema: JSONObject, maxTokens: Int): String? }
/** Reminders a task asked for; the app keeps them with WorkManager. */
interface Scheduler {
    fun remind(task: String, step: String, at: Long)
    fun cancel(task: String)
}

data class Task(val id: String, val goal: String, val recipe: String, val autonomy: String, val limit: Double?, val state: String,
                val nextLine: String, val ground: JSONObject, val counters: JSONObject, val created: Long, val updated: Long) {
    val blanks: Map<String, String> get() = ground.optJSONObject("blanks")?.let { b -> b.keys().asSequence().associateWith { b.getJSONObject(it).optString("v") } }.orEmpty()
    fun filled(key: String): JSONObject? = ground.optJSONObject("blanks")?.optJSONObject(key)
    val cardId: Long? get() = ground.optLong("card", -1).takeIf { it > 0 }
    val treeId: String? get() = ground.optString("tree").takeIf { it.isNotBlank() }
    val active get() = state !in Runner.ENDED
    fun count(k: String) = counters.optInt(k)
}

data class Step(val task: String, val id: String, val kind: String, val effect: String, val title: String, val after: List<String>,
                val follows: List<String>, val needs: List<String>, val state: String, val tool: String, val args: JSONObject,
                val result: JSONObject, val tries: Int, val nextAt: Long?) {
    val note get() = result.optString("note")
    val over get() = state in Runner.STEP_OVER
}

data class Question(val task: String, val id: String, val type: String, val text: String, val options: List<String>, val suggested: String?,
                    val critical: Boolean, val answer: String?, val answeredBy: String?, val askedAt: Long?) {
    val open get() = answer == null
    val situational get() = id.contains(':')
    val step get() = id.substringAfter(':', "")
    val mustWait get() = critical || suggested == null
}

data class Approval(val id: Long, val task: String, val step: String, val card: JSONObject, val state: String, val expires: Long, val ts: Long)

/** The task tables (SYSTEM-DESIGN.md §2.3). Step arguments and documents are sealed under the task's own key. */
class TaskStore(val sql: Sql, val box: TaskBox, private val clock: () -> Long = System::currentTimeMillis) {
    private val rng = SecureRandom()

    fun newId(): String = "k" + ByteArray(5).also(rng::nextBytes).joinToString("") { "%02x".format(it) }

    fun create(goal: String, plan: Plan, autonomy: String, limit: Double?, questions: List<Question>): Task = sql.tx {
        val id = newId(); val now = clock()
        val blanks = JSONObject()
        plan.blanks.forEach { (k, f) -> blanks.put(k, JSONObject().put("v", f.v).put("by", f.by).apply { f.line?.let { put("line", it) } }) }
        val ground = JSONObject().put("blanks", blanks).put("why", plan.why)
        plan.goal.cardId?.let { ground.put("card", it) }
        plan.goal.treeId?.let { ground.put("tree", it) }
        val counters = JSONObject().put("self", 0).put("memory", plan.blanks.values.count { it.by == "context" }).put("asked", 0).put("approvals", 0).put("outside", 0)
        sql.exec("INSERT INTO tasks (id, goal, recipe, autonomy, spend_limit, state, next_line, ground, counters, key_wrapped, created, updated) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            id, goal.take(600), plan.recipe.id, autonomy, limit?.toString(), "running", "Working on it", ground.toString(), counters.toString(), box.newKey(id), now, now)
        plan.recipe.steps.forEach { s ->
            val after = JSONArray(s.after + s.follows.map { "!$it" })
            sql.exec("INSERT INTO task_steps (task, id, kind, effect, title, after, needs, state, tool, args_sealed, result, tries, next_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,0,NULL)",
                id, s.id, s.kind, Recipes.EFFECT.getValue(s.kind), s.title, after.toString(), JSONArray(s.needs).toString(), "planned", s.tool,
                box.seal(id, "step:${s.id}", JSONObject(s.args as Map<*, *>).toString()), "{}")
        }
        questions.forEach { addQuestion(id, it) }
        task(id)!!
    }

    private fun taskOf(r: Map<String, Any?>) = Task(r["id"] as String, r["goal"] as String, r["recipe"] as String, r["autonomy"] as String,
        (r["spend_limit"] as String?)?.toDoubleOrNull(), r["state"] as String, r["next_line"] as String? ?: "",
        JSONObject(r["ground"] as String? ?: "{}"), JSONObject(r["counters"] as String? ?: "{}"), (r["created"] as Number).toLong(), (r["updated"] as Number).toLong())

    fun task(id: String): Task? = sql.one("SELECT * FROM tasks WHERE id = ?", id)?.let(::taskOf)
    fun tasks(): List<Task> = sql.rows("SELECT * FROM tasks ORDER BY updated DESC").map(::taskOf)
    fun active(): List<Task> = sql.rows("SELECT * FROM tasks WHERE state NOT IN ('done','failed','cancelled') ORDER BY created").map(::taskOf)

    fun saveTask(t: Task, state: String = t.state, nextLine: String = t.nextLine) = sql.exec(
        "UPDATE tasks SET state = ?, next_line = ?, ground = ?, counters = ?, autonomy = ?, spend_limit = ?, updated = ? WHERE id = ?",
        state, nextLine, t.ground.toString(), t.counters.toString(), t.autonomy, t.limit?.toString(), clock(), t.id)

    fun setBlank(task: String, key: String, v: String?, by: String, line: String? = null) {
        val t = task(task) ?: return
        val b = t.ground.optJSONObject("blanks") ?: JSONObject().also { t.ground.put("blanks", it) }
        if (v == null) b.remove(key) else b.put(key, JSONObject().put("v", v).put("by", by).apply { line?.let { put("line", it) } })
        saveTask(t)
    }

    fun bump(task: String, counter: String, by: Int = 1) {
        val t = task(task) ?: return
        t.counters.put(counter, t.counters.optInt(counter) + by); saveTask(t)
    }

    private fun stepOf(r: Map<String, Any?>): Step {
        val task = r["task"] as String; val id = r["id"] as String
        val after = JSONArray(r["after"] as String? ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } }
        val args = box.open(task, "step:$id", r["args_sealed"] as ByteArray?)?.let { JSONObject(it) } ?: JSONObject()
        return Step(task, id, r["kind"] as String, r["effect"] as String, r["title"] as String, after.filter { !it.startsWith("!") },
            after.filter { it.startsWith("!") }.map { it.drop(1) }, JSONArray(r["needs"] as String? ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } },
            r["state"] as String, r["tool"] as String, args, JSONObject(r["result"] as String? ?: "{}"), (r["tries"] as Number?)?.toInt() ?: 0, (r["next_at"] as Number?)?.toLong())
    }

    fun steps(task: String): List<Step> = sql.rows("SELECT * FROM task_steps WHERE task = ? ORDER BY rowid", task).map(::stepOf)
    fun step(task: String, id: String): Step? = sql.one("SELECT * FROM task_steps WHERE task = ? AND id = ?", task, id)?.let(::stepOf)

    fun updateStep(s: Step, state: String = s.state, result: JSONObject = s.result, args: JSONObject? = null, tries: Int = s.tries, nextAt: Long? = s.nextAt) {
        if (args != null) sql.exec("UPDATE task_steps SET args_sealed = ? WHERE task = ? AND id = ?", box.seal(s.task, "step:${s.id}", args.toString()), s.task, s.id)
        sql.exec("UPDATE task_steps SET state = ?, result = ?, tries = ?, next_at = ? WHERE task = ? AND id = ?", state, result.toString(), tries, nextAt, s.task, s.id)
    }

    private fun questionOf(r: Map<String, Any?>) = Question(r["task"] as String, r["id"] as String, r["type"] as String, r["text"] as String,
        JSONArray(r["options"] as String? ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } }, r["suggested"] as String?,
        (r["critical"] as Number?)?.toInt() == 1, r["answer"] as String?, r["answered_by"] as String?, (r["asked_at"] as Number?)?.toLong())

    fun questions(task: String): List<Question> = sql.rows("SELECT * FROM task_questions WHERE task = ? ORDER BY rowid", task).map(::questionOf)
    fun question(task: String, id: String): Question? = sql.one("SELECT * FROM task_questions WHERE task = ? AND id = ?", task, id)?.let(::questionOf)

    /** A new round of the same question replaces the open one. */
    fun addQuestion(task: String, q: Question) {
        sql.exec("DELETE FROM task_questions WHERE task = ? AND id = ?", task, q.id)
        sql.exec("INSERT INTO task_questions (task, id, type, text, options, suggested, critical, answer, answered_by, asked_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
            task, q.id, q.type, q.text, JSONArray(q.options).toString(), q.suggested, if (q.critical) 1 else 0, q.answer, q.answeredBy, q.askedAt)
    }

    fun answer(task: String, id: String, answer: String?, by: String?) =
        sql.exec("UPDATE task_questions SET answer = ?, answered_by = ? WHERE task = ? AND id = ?", answer, by, task, id)
    fun asked(task: String, id: String, at: Long) = sql.exec("UPDATE task_questions SET asked_at = ? WHERE task = ? AND id = ? AND asked_at IS NULL", at, task, id)

    private fun approvalOf(r: Map<String, Any?>) = Approval((r["id"] as Number).toLong(), r["task"] as String, r["step"] as String,
        JSONObject(r["card"] as String? ?: "{}"), r["state"] as String, (r["expires"] as Number).toLong(), (r["ts"] as Number).toLong())

    fun approvals(task: String): List<Approval> = sql.rows("SELECT * FROM task_approvals WHERE task = ? ORDER BY id", task).map(::approvalOf)
    fun approval(id: Long): Approval? = sql.one("SELECT * FROM task_approvals WHERE id = ?", id)?.let(::approvalOf)
    fun addApproval(task: String, step: String, card: JSONObject, ttl: Long): Long {
        sql.exec("UPDATE task_approvals SET state = 'expired' WHERE task = ? AND step = ? AND state = 'pending'", task, step)
        val now = clock()
        sql.exec("INSERT INTO task_approvals (task, step, card, state, expires, ts) VALUES (?,?,?,?,?,?)", task, step, card.toString(), "pending", now + ttl, now)
        return sql.lastId()
    }
    fun setApproval(id: Long, state: String) = sql.exec("UPDATE task_approvals SET state = ? WHERE id = ?", state, id)

    /** The key goes first, then the rows. The outside log keeps its entries: they are the record of what was done. */
    fun delete(task: String) = sql.tx {
        box.destroy(task)
        listOf("task_approvals", "task_questions", "task_steps").forEach { sql.exec("DELETE FROM $it WHERE task = ?", task) }
        sql.exec("DELETE FROM tasks WHERE id = ?", task)
    }
}
