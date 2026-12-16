package app.era.android

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import app.era.consent.Purpose
import app.era.tasks.Approval
import app.era.tasks.Goal
import app.era.tasks.Question
import app.era.tasks.Questions
import app.era.tasks.Recipe
import app.era.tasks.Recipes
import app.era.tasks.Runner
import app.era.tasks.Step
import app.era.tasks.Task
import app.era.tasks.TaskText
import app.era.wallet.CardView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

/** Hands a goal from another tab (a Wallet card, a tree) to the Tasks tab. */
object Nav {
    var pendingTask by mutableStateOf<Goal?>(null)
    var tab by mutableStateOf<Tab?>(null)
    var openTask by mutableStateOf<String?>(null)
    var automations by mutableStateOf(false)
    var automationDraft by mutableStateOf<String?>(null)
    fun task(goal: Goal) { pendingTask = goal; automations = false; tab = Tab.TASKS }
    fun automation(words: String) { automationDraft = words; automations = true; tab = Tab.TASKS }
}

private val LEVEL_NAMES = linkedMapOf(Runner.ASK_FIRST to "Ask me first", Runner.BALANCED to "Balanced", Runner.HANDS_OFF to "Hands off")
private val LEVEL_NOTES = mapOf(
    Runner.ASK_FIRST to "Nothing starts until you say yes to the whole plan.",
    Runner.BALANCED to "Starts at once; asks before anything that can't be undone.",
    Runner.HANDS_OFF to "Presses final buttons that don't pay by itself. Payments always ask.")

/** Tasks tab (PLAN.md §8C, §12): give ERA a job in one sentence, answer what it asks, approve what can't be undone. */
@Composable
fun TasksScreen() {
    androidx.compose.material3.TabRow(selectedTabIndex = if (Nav.automations) 1 else 0) {
        androidx.compose.material3.Tab(selected = !Nav.automations, onClick = { Nav.automations = false }, text = { Text("Tasks") })
        androidx.compose.material3.Tab(selected = Nav.automations, onClick = { Nav.automations = true }, text = { Text("Automations") })
    }
    if (Nav.automations) AutomationsScreen() else ActionTasks()
}

@Composable
private fun ActionTasks() {
    val app = LocalContext.current.era
    if (!app.consent.granted(Purpose.TASKS)) {
        Text("Action tasks", style = MaterialTheme.typography.titleMedium)
        Text("Action tasks are off. Turn them on in You → Consent centre to let ERA plan jobs like paying a bill, renewing a policy or planning a trip.")
        return
    }
    LaunchedEffect(Unit) { TaskEngine.kick(app) }
    val id = Nav.openTask
    if (id == null) TaskList(onOpen = { Nav.openTask = it }) else TaskDetail(id, onBack = { Nav.openTask = null })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskList(onOpen: (String) -> Unit) {
    val app = LocalContext.current.era
    val scope = rememberCoroutineScope()
    val pending = Nav.pendingTask
    var goal by remember(pending) { mutableStateOf(pending?.text ?: "") }
    var cardId by remember(pending) { mutableStateOf(pending?.cardId) }
    var treeId by remember(pending) { mutableStateOf(pending?.treeId) }
    var level by remember { mutableStateOf(Runner.BALANCED) }
    var limit by remember { mutableStateOf("") }
    var planning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
    val tasks by produceState(emptyList<Task>(), tick) { value = withContext(Dispatchers.IO) { TaskEngine.runner(app).store.tasks() } }
    val bills by produceState(emptyList<CardView>()) {
        value = withContext(Dispatchers.IO) {
            if (!app.consent.granted(Purpose.VAULT)) emptyList()
            else app.vault.comingUp(LocalDate.now(), days = 45, n = 4).filter { app.vault.paidAt(it.id) == null }
        }
    }
    val attached by produceState<String?>(null, cardId, treeId) {
        value = withContext(Dispatchers.IO) {
            cardId?.let { app.vault.card(it)?.title?.let { t -> "From your Wallet: $t" } } ?: treeId?.let { app.trees.get(it)?.title?.let { t -> "From your tree: $t" } }
        }
    }

    Text("Give ERA a job", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(goal, { goal = it.take(400) }, label = { Text("In one sentence") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
        placeholder = { Text("Pay the electricity bill before it's due") })
    attached?.let { a -> Row(verticalAlignment = Alignment.CenterVertically) {
        Text(a, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { cardId = null; treeId = null }) { Text("Remove") }
    } }
    Text("How much it may do alone", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LEVEL_NAMES.forEach { (k, v) -> FilterChip(selected = level == k, onClick = { level = k }, label = { Text(v) }) }
    }
    Text(LEVEL_NOTES.getValue(level), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(limit, { limit = it.filter { c -> c.isDigit() }.take(7) }, label = { Text("Most it may spend, ₹ (optional)") }, singleLine = true)
    Button(enabled = goal.isNotBlank() && !planning, onClick = {
        planning = true; error = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { TaskEngine.create(app, Goal(goal.trim(), cardId, treeId), level, limit.toDoubleOrNull()) } }
                .onSuccess { Nav.pendingTask = null; goal = ""; onOpen(it) }.onFailure { error = it.message ?: "It couldn't be planned." }
            planning = false
        }
    }) { Text(if (planning) "Planning…" else "Plan it") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (bills.isNotEmpty() && cardId == null) {
        Text("Coming up in your Wallet", style = MaterialTheme.typography.titleSmall)
        bills.forEach { c ->
            val (verb, d) = c.keyDate() ?: return@forEach
            val word = when (c.type) { "subscription", "loan" -> "Pay"; "insurance_policy", "health_insurance", "vehicle" -> "Renew"; else -> "Renew" }
            TextButton(onClick = { goal = "$word ${c.title.replaceFirstChar { it.lowercase() }} before it's due"; cardId = c.id; treeId = null }) {
                Text("$word “${c.title}” ($verb ${CardView.show(d.toString())})")
            }
        }
    }

    HorizontalDivider()
    Text("Your tasks", style = MaterialTheme.typography.titleMedium)
    if (tasks.isEmpty()) Text("None yet. ERA plans the job, does what it can, asks only what changes the plan, and stops for your approval before anything that can't be undone.",
        style = MaterialTheme.typography.bodySmall)
    tasks.forEach { t ->
        Card(Modifier.fillMaxWidth().clickable { onOpen(t.id) }) {
            Column(Modifier.padding(12.dp)) {
                Text(t.goal, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text("${Recipes.byId(t.recipe)?.name ?: "Task"} · ${t.nextLine}", style = MaterialTheme.typography.bodySmall)
                Text(counters(t), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun counters(t: Task) = listOfNotNull(
    t.count("self").takeIf { it > 0 }?.let { "$it done by itself" }, t.count("memory").takeIf { it > 0 }?.let { "$it from what you told ERA" },
    t.count("asked").takeIf { it > 0 }?.let { "$it answered by you" }, t.count("approvals").takeIf { it > 0 }?.let { "$it approved" },
    t.count("outside").takeIf { it > 0 }?.let { "$it outside the app" }).joinToString(" · ").ifBlank { "Just started" }

private class TaskView(val task: Task, val steps: List<Step>, val questions: List<Question>, val approvals: List<Approval>, val log: List<String>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskDetail(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(id) { while (true) { delay(2_000); tick++ } }
    val r = remember { TaskEngine.runner(app) }
    val view by produceState<TaskView?>(null, id, tick) {
        value = withContext(Dispatchers.IO) {
            r.store.task(id)?.let { t ->
                TaskView(t, r.store.steps(id), r.openQuestions(id), r.store.approvals(id).filter { it.state == "pending" },
                    r.log.entries(id).map { e -> "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.ts))} · ${r.log.sentence(e)}" })
            }
        }
    }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf<String?>(null) }
    var paying by remember { mutableStateOf<String?>(null) }   // the step whose UPI app is open
    fun act(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { block() }; TaskEngine.kick(app); tick++ }

    val upi = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val step = paying ?: return@rememberLauncherForActivityResult
        paying = null
        val (status, ref) = TaskActions.upiResult(res.resultCode, res.data)
        act { r.payResult(id, step, status, ref) }
    }
    fun launchUpi(step: String) = scope.launch {
        val a = withContext(Dispatchers.IO) { r.handOff(id, step) }
        if (a == null) { error = "The approval ran out. Approve the payment again."; return@launch }
        paying = step
        runCatching { upi.launch(TaskActions.upiIntent(a)) }.onFailure { paying = null; error = "No UPI app opened."; act { r.payResult(id, step, "unknown") } }
    }

    TextButton(onClick = onBack) { Text("← All tasks") }
    val v = view ?: run { Text("Opening…"); return }
    val t = v.task
    val recipe = r.recipe(t)
    Text(t.goal, style = MaterialTheme.typography.titleLarge)
    Text("${recipe.name} · ${t.ground.optString("why")}", style = MaterialTheme.typography.bodySmall)
    Text(t.nextLine, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    Text(counters(t), style = MaterialTheme.typography.labelSmall)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    // approvals: what will happen, in lines; yes needs a fingerprint
    v.approvals.forEach { a ->
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(a.card.optString("head"), style = MaterialTheme.typography.titleMedium)
                a.card.optJSONArray("lines")?.let { l -> for (i in 0 until l.length()) Text(l.getString(i), style = MaterialTheme.typography.bodyMedium) }
                a.card.optJSONArray("warnings")?.let { w -> for (i in 0 until w.length()) Text("⚠ ${w.getString(i)}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        Reveal.confirm(ctx as FragmentActivity, a.card.optString("head"), "Approve with your fingerprint") {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { r.approve(a.id, true).also { if (it) r.runInline(id, 3) } }
                                if (!ok) { error = "That approval ran out; ERA will ask again."; tick++; return@launch }
                                tick++
                                val s = withContext(Dispatchers.IO) { r.store.step(id, a.step) }
                                if (s?.state == "your_turn" && s.args.optJSONObject("action")?.optString("type") == "upi") launchUpi(s.id)
                            }
                        }
                    }) { Text(if (a.card.optBoolean("pays")) "Approve and pay" else "Yes") }
                    OutlinedButton(onClick = { act { r.approve(a.id, false) } }) { Text("No") }
                }
            }
        }
    }

    v.questions.forEach { q -> QuestionCard(q, t) { answer -> scope.launch {
        error = withContext(Dispatchers.IO) { r.answer(id, q.id, answer) }; TaskEngine.kick(app); tick++ } } }

    // the steps
    Text("Steps", style = MaterialTheme.typography.titleMedium)
    v.steps.forEach { s ->
        val mark = when (s.state) { "done" -> "✓"; "skipped" -> "–"; "failed" -> "✗"; "running" -> "…"; "your_turn" -> "→"; "waiting_input", "waiting_approval" -> "?"; else -> "○" }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("$mark ${r.title(t, s)}", style = MaterialTheme.typography.bodyLarge)
            if (s.note.isNotBlank()) Text(s.note, style = MaterialTheme.typography.bodySmall)
            val a = s.args.optJSONObject("action")
            if (s.state == "your_turn" && a != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (a.optString("type")) {
                    "upi" -> Button(onClick = { launchUpi(s.id) }) { Text("Open my UPI app") }
                    "self_pay" -> { Button(onClick = { act { r.yourTurnDone(id, s.id, true, "You paid it in your UPI app") } }) { Text("I've paid") }
                        OutlinedButton(onClick = { act { r.yourTurnDone(id, s.id, false, "Not paid through ERA") } }) { Text("Not paying") } }
                    "self" -> Button(onClick = { act { r.yourTurnDone(id, s.id, true, "You did it yourself") } }) { Text("Done") }
                    else -> {
                        val label = when (a.optString("type")) { "calendar" -> "Add to calendar"; "draft" -> "Open the draft"; "dial" -> "Call"
                            "maps" -> "Open the map"; "browser" -> if (a.has("search")) "Search, signed out" else "Open in ERA's browser"; else -> "Open" }
                        Button(onClick = {
                            val opened = TaskActions.open(ctx, id, s.id, a)
                            if (opened != null) act { r.log(id, s.id, opened.kind, opened.target, opened.action, opened.what)
                                r.yourTurnDone(id, s.id, true, "Opened in ${opened.target}") }
                            else if (a.optString("type") != "browser") error = "No app on this phone could open it."
                        }) { Text(label) }
                        if (a.optString("type") == "browser") OutlinedButton(onClick = { act { r.yourTurnDone(id, s.id, true, "You did it yourself") } }) { Text("Done it") }
                    }
                }
                TextButton(onClick = { act { r.skip(id, s.id) } }) { Text("Leave it out") }
            }
            if (s.state == "done" && s.args.has("doc")) TextButton(onClick = { reading = if (reading == s.id) null else s.id }) { Text(if (reading == s.id) "Hide" else "Read it") }
            if (reading == s.id) Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(s.args.optString("doc"), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s.args.optString("doc"))
                            .putExtra(Intent.EXTRA_SUBJECT, s.args.optString("doc_title")), "Share"))
                    }) { Text("Share") }
                }
            }
            if (s.state in setOf("failed", "skipped") && !(s.effect in setOf("commit", "pay") && s.state == "done") && t.state != "cancelled")
                TextButton(onClick = { act { r.again(id, s.id) } }) { Text("Try again") }
        }
    }

    Details(t, recipe) { key, value -> scope.launch { error = withContext(Dispatchers.IO) { r.change(id, key, value) }; TaskEngine.kick(app); tick++ } }

    if (v.log.isNotEmpty()) {
        Text("Done outside ERA", style = MaterialTheme.typography.titleMedium)
        v.log.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("This record stays even if you delete the task.", style = MaterialTheme.typography.labelSmall)
    }

    HorizontalDivider()
    Text("How much it may do alone", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LEVEL_NAMES.forEach { (k, n) -> FilterChip(selected = t.autonomy == k, onClick = { act { r.setLevel(id, k, t.limit) } }, label = { Text(n) }) }
    }
    t.limit?.let { Text("Most it may spend: ₹${TaskText.rupees(it)}", style = MaterialTheme.typography.bodySmall) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (t.state == "paused") OutlinedButton(onClick = { act { r.resume(id) } }) { Text("Resume") }
        else if (t.active) OutlinedButton(onClick = { act { r.pause(id) } }) { Text("Pause") }
        if (t.active) OutlinedButton(onClick = { act { r.cancel(id) } }) { Text("Cancel") }
        TextButton(onClick = { deleting = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this task?") },
        text = { Text("Its key is destroyed first, then its steps, answers and documents. What it did outside ERA stays in the record, and reminders it set are cancelled.") },
        confirmButton = { TextButton(onClick = { deleting = false; scope.launch { withContext(Dispatchers.IO) { r.delete(id) }; onBack() } }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionCard(q: Question, t: Task, onAnswer: (String) -> Unit) {
    var text by remember(q.id) { mutableStateOf("") }
    var picked by remember(q.id) { mutableStateOf(q.suggested?.split(',')?.toSet() ?: emptySet()) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(q.text, style = MaterialTheme.typography.titleSmall)
            if (!q.mustWait && q.suggested != null) {
                val at = (q.askedAt ?: System.currentTimeMillis()) + Questions.grace(t.autonomy)
                Text("If you don't choose, ERA goes with “${q.suggested}” at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))}.", style = MaterialTheme.typography.bodySmall)
            }
            when (q.type) {
                "choice" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { q.options.forEach { o -> OutlinedButton(onClick = { onAnswer(o) }) { Text(o) } } }
                "multi" -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { q.options.forEach { o -> FilterChip(selected = o in picked,
                        onClick = { picked = if (o in picked) picked - o else picked + o }, label = { Text(o) }) } }
                    Button(enabled = picked.isNotEmpty(), onClick = { onAnswer(q.options.filter { it in picked }.joinToString(",")) }) { Text("Save") }
                }
                "yesno" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = { onAnswer("yes") }) { Text("Yes") }; OutlinedButton(onClick = { onAnswer("no") }) { Text("No") } }
                else -> {
                    if (q.type == "date") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Today" to "today", "Tomorrow" to "tomorrow", "This weekend" to "this weekend").forEach { (l, v) -> TextButton(onClick = { onAnswer(v) }) { Text(l) } }
                    }
                    val hint = when (q.type) { "date" -> "Like 15 March"; "vpa" -> "name@bank"; "amount", "number" -> "A number"; "time" -> "Like 10:30 or 7 pm"
                        "phone" -> "10-digit mobile"; "url" -> "https://…"; else -> "" }
                    OutlinedTextField(text, { text = it.take(300) }, label = { Text(hint.ifBlank { "Your answer" }) }, singleLine = q.type != "text", modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = text.isNotBlank(), onClick = { onAnswer(text) }) { Text("Answer") }
                        q.suggested?.let { s -> OutlinedButton(onClick = { onAnswer(s) }) { Text("Use “$s”") } }
                    }
                }
            }
        }
    }
}

/** The task's details and where each came from; any can be changed, and work done on the old value runs again. */
@Composable
private fun Details(t: Task, recipe: Recipe, onChange: (String, String) -> Unit) {
    val shown = recipe.blanks.filter { !it.internal && t.blanks[it.key] != null }
    if (shown.isEmpty()) return
    var editing by remember { mutableStateOf<String?>(null) }
    var value by remember { mutableStateOf("") }
    Text("What ERA is going on", style = MaterialTheme.typography.titleMedium)
    shown.forEach { b ->
        val f = t.filled(b.key)
        val from = when (f?.optString("by")) { "card" -> "from your Wallet"; "goal" -> "from your words"; "tree" -> "from your tree"; "model" -> "read from your words"
            "context" -> "from what you told ERA: “${f.optString("line")}”"; "default" -> "suggested"; "you" -> "you said"; "step" -> "found by a step"; else -> "" }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${b.ask.removeSuffix("?").substringBefore(" (")}: ${TaskText.show(b.key, b.type, t.blanks[b.key])}", style = MaterialTheme.typography.bodyMedium)
                if (from.isNotBlank()) Text(from, style = MaterialTheme.typography.labelSmall)
            }
            if (t.active) TextButton(onClick = { editing = b.key; value = t.blanks[b.key].orEmpty() }) { Text("Change") }
        }
    }
    editing?.let { k -> val b = recipe.blank(k)!!
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(b.ask) },
            text = { OutlinedTextField(value, { value = it.take(300) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { editing = null; onChange(k, value) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } })
    }
}
