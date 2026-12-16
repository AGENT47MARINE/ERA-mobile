package app.era.android

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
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
import app.era.brain.State
import app.era.brain.Taxonomy
import org.json.JSONArray
import org.json.JSONObject
import app.era.tasks.AgentAction
import app.era.tasks.AgentCard
import app.era.tasks.Agents
import app.era.tasks.AutoJob
import app.era.tasks.Goal
import app.era.tasks.Jobs
import app.era.tasks.Parsed
import app.era.tasks.Suggestion
import app.era.tasks.SuggestionQueue
import app.era.tasks.saveFacts
import app.era.wallet.CardView
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Tasks → Automations (PLAN.md §8E): a job from your words, shown in plain words before you save it; saving, signing again
 * and switching a job back on need your fingerprint or PIN. Each job shows when it runs next and what it did.
 */
@Composable
fun AutomationsScreen() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    if (!AutomationEngine.on(app)) {
        Text("Automations are off.", style = MaterialTheme.typography.titleMedium)
        Text("Turn on Automations in You → Consent centre to set up jobs in your own words (\"every weekday at 9, brief me\", " +
            "\"when I save a recipe, put it in my Dinner ideas collection\") and to get the morning brief, digests and follow-ups.")
        return
    }
    var version by remember { mutableIntStateOf(0) }
    var words by remember { mutableStateOf(Nav.automationDraft.orEmpty()) }
    var draft by remember { mutableStateOf<Parsed?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<AutoJob?>(null) }
    val jobs by produceState(emptyList<AutoJob>(), version) { value = withContext(Dispatchers.IO) { AutomationEngine.engine(app).store.all() } }
    val agentsOn by produceState(emptySet<String>(), version) { value = withContext(Dispatchers.IO) { AutomationEngine.agentsOn(app) } }
    val fmt = remember { SimpleDateFormat("EEE d MMM, HH:mm", Locale.ENGLISH) }

    fun read() {
        if (words.isBlank()) return
        busy = true; message = null
        scope.launch {
            draft = withContext(Dispatchers.IO) { Jobs.parse(words, System.currentTimeMillis(), ZoneId.systemDefault()) }   // rules only while you wait (R9.5)
            busy = false
        }
    }
    LaunchedEffect(Unit) { if (Nav.automationDraft != null) { Nav.automationDraft = null; read() } }

    /** Your fingerprint or PIN, then [work] off the main thread. */
    fun confirmed(title: String, work: () -> String) {
        val act = ctx as? FragmentActivity ?: return
        Reveal.confirm(act, title, "Jobs run without asking each time, so ERA checks it's you") {
            scope.launch { message = withContext(Dispatchers.IO) { runCatching(work).getOrElse { "That failed: ${it.javaClass.simpleName}" } }; version++ }
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        val d = draft as? Parsed.Job ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val label = DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').substringAfterLast('/').ifBlank { "Picked folder" }
        draft = d.copy(job = d.job.copy(trigger = d.job.trigger.copy(folder = uri.toString(), folderLabel = d.job.trigger.folderLabel ?: label)))
    }

    Text("New automation", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(words, { words = it.take(400); draft = null }, Modifier.fillMaxWidth(), label = { Text("In your own words") }, minLines = 2,
        placeholder = { Text("Every weekday at 9, brief me") })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = ::read, enabled = !busy && words.isNotBlank()) { Text(if (busy) "Reading…" else "Read it") }
    }
    when (val d = draft) {
        is Parsed.No -> Text(d.why, color = MaterialTheme.colorScheme.error)
        is Parsed.Job -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(d.job.name, style = MaterialTheme.typography.titleSmall)
                Text(Jobs.describe(d.job), style = MaterialTheme.typography.bodyMedium)
                d.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text("Read by ${d.by}. Your words are kept beside the job.", style = MaterialTheme.typography.bodySmall)
                if (d.job.flags.privateData) Text("This job reads your other data (Wallet dates, saves) to write its card.", style = MaterialTheme.typography.bodySmall)
                val needsFolder = d.job.trigger.type == "file" && d.job.trigger.folder == null
                if (d.job.trigger.type == "file") OutlinedButton(onClick = { pickFolder.launch(null) }) {
                    Text(if (needsFolder) "Pick the folder" else "Folder: ${d.job.trigger.folderLabel} (change)")
                }
                if (d.job.trigger.type == "file") Text("ERA only reads file names in that folder, never what's inside them.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !needsFolder, onClick = {
                        confirmed("Save this automation") {
                            val e = AutomationEngine.engine(app)
                            e.store.save(d.job.copy(created = System.currentTimeMillis()), System.currentTimeMillis())
                            AutomationEngine.tick(app); "Saved and signed on this phone."
                        }
                        draft = null; words = ""
                    }) { Text("Save") }
                    TextButton(onClick = { draft = null }) { Text("Not this") }
                }
            }
        }
        null -> {}
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

    Text("Your automations", style = MaterialTheme.typography.titleMedium)
    if (jobs.isEmpty()) Text("None yet. Try \"every Sunday at 6 pm, send me the weekly digest\" or \"when my insurance is due within 30 days, remind me 7 days before\".",
        style = MaterialTheme.typography.bodySmall)
    jobs.forEach { j ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(j.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Switch(checked = j.enabled, enabled = j.signed, onCheckedChange = { want ->
                        if (want) confirmed("Switch this automation back on") { AutomationEngine.engine(app).store.setEnabled(j.id, true, System.currentTimeMillis()); AutomationEngine.tick(app); "Switched on." }
                        else scope.launch { withContext(Dispatchers.IO) { AutomationEngine.engine(app).store.setEnabled(j.id, false, System.currentTimeMillis()) }; version++ }
                    })
                }
                Text(Jobs.describe(j), style = MaterialTheme.typography.bodySmall)
                Text("“${j.request}”", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!j.signed) Text("Not signed on this phone: it was changed outside ERA, or the phone's key was reset. It won't run until you review and sign it.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (j.enabled && j.signed) j.nextAt?.let { Text("Next: ${fmt.format(Date(it))}", style = MaterialTheme.typography.bodySmall) }
                j.lastResult?.let { Text("Last: $it", style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!j.signed) TextButton(onClick = { confirmed("Sign this automation again") { AutomationEngine.engine(app).store.save(j, System.currentTimeMillis()); "Signed again." } }) { Text("Review and sign") }
                    else TextButton(onClick = {
                        scope.launch {
                            message = withContext(Dispatchers.IO) {
                                val e = AutomationEngine.engine(app)
                                e.runNow(j.id, System.currentTimeMillis()) {
                                    EraSql(app.db).one("SELECT id FROM saves ORDER BY shared_at DESC LIMIT 1")?.let { r ->
                                        saveFacts(EraSql(app.db), (r["id"] as Number).toLong()) { t -> Taxonomy.match(t, 3).map { it.first } }
                                    }
                                }
                            }; version++
                        }
                    }) { Text("Run now") }
                    TextButton(onClick = {
                        scope.launch {
                            history = withContext(Dispatchers.IO) {
                                AutomationEngine.engine(app).store.fires(j.id, 15).joinToString("\n") { "${fmt.format(Date(it.ts))}: ${it.outcome}" }.ifBlank { "It hasn't run yet." }
                            }
                        }
                    }) { Text("History") }
                    TextButton(onClick = { confirmDelete = j }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    Text("Helpers", style = MaterialTheme.typography.titleMedium)
    Text("They write cards on For You. None of them pays, books, sends a message or deletes anything.", style = MaterialTheme.typography.bodySmall)
    listOf("brief" to "Morning brief · 07:15", "followup" to "Save follow-ups · right after a save", "wallet" to "Wallet watch · 08:00",
        "digest" to "Evening digest · 19:30", "weekly" to "Weekly digest · Sundays 18:00", "learning" to "Learning queue · Saturdays 10:00").forEach { (a, label) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = a in agentsOn, onCheckedChange = { on -> scope.launch { withContext(Dispatchers.IO) { AutomationEngine.setAgent(app, a, on) }; version++ } })
        }
    }
    Text("Updates ERA notices on its own wait for 9:00, 13:00 and 19:00, at most three a day. Jobs you made and reminders arrive at once.",
        style = MaterialTheme.typography.bodySmall)

    Text("Routines", style = MaterialTheme.typography.titleMedium)
    if (!AutomationEngine.routinesOn(app)) Text("Off. Turn on Routines in You → Consent centre and ERA will notice what you do again and again (recipes saved every week, " +
        "a bill you pay each month) and offer, one suggestion at a time, to take it over.", style = MaterialTheme.typography.bodySmall)
    else {
        Text("ERA looks for repeats at night while charging and shows one suggestion at a time on For You, at most five new ones a day. " +
            "A kind you decline three times in a row goes quiet for a month.", style = MaterialTheme.typography.bodySmall)
        val kinds by produceState(emptyList<SuggestionQueue.Kind>(), version) { value = withContext(Dispatchers.IO) { AutomationEngine.suggestions(app).kinds() } }
        kinds.forEach { k ->
            Text("${if (k.kind == "routine_task") "Repeated tasks" else "Things you save"}: shown ${k.shown}, taken ${k.accepted}, declined ${k.declined}" +
                (if (k.quietUntil > System.currentTimeMillis()) " · quiet until ${fmt.format(Date(k.quietUntil))}" else ""), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = { scope.launch { message = withContext(Dispatchers.IO) { AutomationEngine.mine(app).let { n -> if (n == 0) "Nothing new that repeats yet." else "$n new suggestion${if (n == 1) "" else "s"}: see For You." } }; version++ } }) { Text("Look for repeats now") }
    }

    history?.let { h -> AlertDialog(onDismissRequest = { history = null }, title = { Text("What it did") }, text = { Text(h) },
        confirmButton = { TextButton(onClick = { history = null }) { Text("Close") } }) }
    confirmDelete?.let { j ->
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("Delete “${j.name}”?") },
            text = { Text("The job and its history are deleted. Reminders it already set still go out.") },
            confirmButton = { TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { AutomationEngine.engine(app).store.delete(j.id) }; confirmDelete = null; version++ }
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep it") } })
    }
}

/**
 * The one suggestion ERA is making now (PLAN.md §8F, R9.10): what it noticed, why, and what saying yes would set up.
 * Yes makes a job through the same path as a typed one: shown in plain words, then your fingerprint.
 */
@Composable
fun SuggestionCard() {
    val ctx = LocalContext.current
    val app = ctx.era
    if (!AutomationEngine.routinesOn(app)) return
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var openCard by remember { mutableStateOf<Long?>(null) }
    val s by produceState<Suggestion?>(null, version) {
        value = withContext(Dispatchers.IO) { runCatching { AutomationEngine.suggestions(app).top(System.currentTimeMillis()) }.getOrNull() }
    }
    val card by produceState<AgentCard?>(null, s) {
        value = s?.cardKey?.let { k -> withContext(Dispatchers.IO) { AutomationEngine.engine(app).agents.get(k, System.currentTimeMillis()) } }
    }
    fun answer(sug: Suggestion, yes: Boolean, also: () -> Unit = {}) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val q = AutomationEngine.suggestions(app); val now = System.currentTimeMillis()
                if (yes) q.accepted(sug.id, null, now) else q.declined(sug.id, now)
                also()
            }
            version++; BrainEngine.changed(app)
        }
    }
    s?.let { sug ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("ERA noticed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(sug.title, style = MaterialTheme.typography.titleSmall)
                Text(sug.why, style = MaterialTheme.typography.bodySmall)
                sug.job?.let { Text("If you say yes: ${Jobs.describe(it).replaceFirstChar { c -> c.lowercase() }}", style = MaterialTheme.typography.bodySmall) }
                card?.let { c -> c.lines.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    card?.let { c -> c.actions.forEach { a ->
                        Button(onClick = { agentAction(ctx, app, scope, c, a, { openCard = it }, { note = it }); answer(sug, true) }) { Text(a.label, maxLines = 1) }
                    } }
                    sug.pin?.let { q -> Button(onClick = { answer(sug, true) { Pins.add(app, q) }; note = "Pinned. It's at the top of Ask." }) { Text("Pin it") } }
                    if (sug.job != null) Button(onClick = {
                        val act = ctx as? FragmentActivity ?: return@Button
                        Reveal.confirm(act, "Set this up", "It will run without asking each time, so ERA checks it's you") {
                            scope.launch {
                                note = withContext(Dispatchers.IO) {
                                    val now = System.currentTimeMillis()
                                    val id = sug.job?.let { AutomationEngine.engine(app).store.save(it.copy(created = now), now).id }
                                    AutomationEngine.suggestions(app).accepted(sug.id, id, now); AutomationEngine.tick(app)
                                    "Done. It's under Tasks → Automations, where you can switch it off."
                                }; version++
                            }
                        }
                    }) { Text("Do this for me") }
                    TextButton(onClick = { answer(sug, false) { sug.cardKey?.let { AutomationEngine.engine(app).agents.dismiss(it) } } }) { Text("Not now") }
                }
            }
        }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    openCard?.let { CardDetail(it, onClose = { openCard = null }) }
}

/** Questions pinned to the top of Ask (offered when you keep asking the same thing). Kept in the encrypted database. */
object Pins {
    private const val NAME = "ask.pinned"
    fun list(app: EraApp): List<String> = State(EraSql(app.db)).get(NAME)?.optJSONArray("q")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    fun add(app: EraApp, q: String) = State(EraSql(app.db)).put(NAME, JSONObject().put("q", JSONArray((listOf(q) + list(app).filter { it != q }).take(8))))
    fun remove(app: EraApp, q: String) = State(EraSql(app.db)).put(NAME, JSONObject().put("q", JSONArray(list(app).filter { it != q })))
}

/** The helpers' cards at the top of For You, with their offers (never actions that can't be undone). */
@Composable
fun AgentCards() {
    val ctx = LocalContext.current
    val app = ctx.era
    if (!AutomationEngine.on(app)) return
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var openCard by remember { mutableStateOf<Long?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val cards by produceState(emptyList<AgentCard>(), version) {
        value = withContext(Dispatchers.IO) { runCatching { AutomationEngine.engine(app).agents.active(System.currentTimeMillis()) }.getOrDefault(emptyList())
            .filter { it.agent != "followup" || !AutomationEngine.routinesOn(app) } }      // follow-ups come one at a time through the suggestion card
    }
    cards.forEach { c ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(Agents.title(c.agent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(c.title, style = MaterialTheme.typography.titleSmall)
                c.lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    c.actions.forEach { a ->
                        TextButton(onClick = {
                            agentAction(ctx, app, scope, c, a, { openCard = it }, { note = it })
                        }) { Text(a.label, maxLines = 1) }
                    }
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { AutomationEngine.engine(app).agents.dismiss(c.key) }; version++ } }) { Text("Dismiss") }
                }
            }
        }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    openCard?.let { CardDetail(it, onClose = { openCard = null }) }
}

/** What a helper card's button does. Offers only: opening, a reminder, a calendar entry, a map, starting a task you then approve. */
private fun agentAction(ctx: android.content.Context, app: EraApp, scope: kotlinx.coroutines.CoroutineScope, c: AgentCard, a: AgentAction,
                        onOpenCard: (Long?) -> Unit, onNote: (String) -> Unit) {
    when (a.kind) {
        "open_card" -> onOpenCard(a.ref.toLongOrNull())
        "task_card" -> a.ref.toLongOrNull()?.let { id -> scope.launch {
            val card = withContext(Dispatchers.IO) { app.vault.card(id) } ?: return@launch
            val verb = if (card.dueDate != null) "Pay" else "Renew"
            Nav.task(Goal("$verb ${card.title.replaceFirstChar { it.lowercase() }} before it's due", cardId = id))
        } }
        "geo" -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.ref)))) }
        "open_save" -> scope.launch {
            val url = withContext(Dispatchers.IO) { EraSql(app.db).one("SELECT i.url FROM saves s JOIN items i ON i.id = s.item_id WHERE s.id = ?", a.ref.toLongOrNull() ?: -1)?.get("url") as String? }
            if (url != null) runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } else onNote("Find it in Saves.")
        }
        "remind_save" -> scope.launch {
            val (id, day) = a.ref.split(':').let { it[0].toLong() to java.time.LocalDate.parse(it[1]) }
            onNote(withContext(Dispatchers.IO) {
                val at = day.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().coerceAtLeast(System.currentTimeMillis() + 60_000)
                AutomationEngine.engine(app).queue.remind("Follow-up", c.title, at, "save:$id", System.currentTimeMillis())
                AutomationEngine.tick(app); "I'll remind you on ${CardView.show(day.toString())} at 9:00."
            })
        }
        "calendar" -> a.ref.split('|', limit = 2).let { p ->
            val start = java.time.LocalDate.parse(p[0]).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            runCatching { ctx.startActivity(Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI)
                .putExtra(android.provider.CalendarContract.Events.TITLE, p.getOrElse(1) { "From ERA" })
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(android.provider.CalendarContract.EXTRA_EVENT_ALL_DAY, true)) }
        }
        "open_wallet" -> Nav.tab = Tab.WALLET
        "open_tasks" -> Nav.tab = Tab.TASKS
        "open_ask" -> Nav.tab = Tab.ASK
    }
}
