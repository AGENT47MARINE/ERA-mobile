package app.era.android

import app.era.tasks.Goal
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.era.consent.Purpose
import app.era.trees.TreeLayout
import app.era.trees.TreeReader
import app.era.trees.TreeShare
import app.era.trees.Trees
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Trees tab (PLAN.md §12): all trees with their status, trees forming on their own, a new tree, opening a shared one;
 * and one tree: its map, the reading with what each sentence rests on, branches, unjoined dots, the add and share panels.
 */
@Composable
fun TreesScreen() {
    val app = LocalContext.current.era
    var open by remember { mutableStateOf<String?>(null) }
    if (!app.consent.granted(Purpose.TREES)) {
        Text("Context trees", style = MaterialTheme.typography.titleMedium)
        Text("Context trees are off. Turn them on in You → Consent centre to join your saves and notes about one aim.")
        return
    }
    val id = open
    if (id == null) TreeList(onOpen = { open = it }) else TreeDetail(id, onBack = { open = null })
}

// -- all trees -----------------------------------------------------------------------------------------------------

@Composable
private fun TreeList(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var sealed by remember { mutableStateOf<ByteArray?>(null) }
    data class TreeRow(val t: Trees.Tree, val dots: Int, val read: JSONObject?, val stale: Boolean, val offers: Int)
    val rows by produceState(emptyList<TreeRow>(), tick) {
        value = withContext(Dispatchers.IO) { app.trees.list().map { TreeRow(it, app.trees.dotCount(it.id), app.trees.reading(it.id), app.trees.stale(it.id), app.trees.offers(it.id).size) } }
    }
    val dismissed = remember(tick) { app.prefs.getStringSet("tree_seeds_dismissed", emptySet())!! }
    val seeds by produceState(emptyList<Trees.Seed>(), tick) { value = withContext(Dispatchers.IO) { runCatching { app.trees.seeds() }.getOrDefault(emptyList()) } }

    fun merge(bytes: ByteArray, pass: CharArray?) = scope.launch {
        val r = withContext(Dispatchers.IO) { runCatching { val s = TreeShare(app.trees); s.merge(s.unseal(bytes, pass)) } }
        pass?.fill(' ')
        r.onSuccess { onOpen(it.getString("tree")); TreeWork.readSoon(ctx) }.onFailure { error = it.message ?: "That file couldn't be opened." }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)!!.use { s -> s.readNBytes(TreeShare.MAX_FILE + 1) } }.getOrNull()
            }
            when {
                bytes == null -> error = "That file couldn't be read."
                bytes.size > TreeShare.MAX_FILE -> error = "That file is too big to be a tree."
                TreeShare(app.trees).isSealed(bytes) -> sealed = bytes
                else -> merge(bytes, null)
            }
        }
    }

    Text("Your trees", style = MaterialTheme.typography.titleMedium)
    Text("A tree joins saves, notes and lines about you that belong to one aim, and says what they add up to.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { creating = true }) { Text("New tree") }
        OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Open a shared tree") }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (rows.isEmpty()) Text("No trees yet. Start one with an aim, like “a week in Goa in March” or “learning guitar”.")
    val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
    rows.forEach { r ->
        Card(Modifier.fillMaxWidth().clickable { onOpen(r.t.id) }) {
            Column(Modifier.padding(12.dp)) {
                Text(r.read?.optString("title")?.takeIf { it.isNotBlank() && !r.stale } ?: r.t.title, style = MaterialTheme.typography.titleSmall)
                if (r.t.purpose.isNotBlank()) Text(r.t.purpose, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                val status = when {
                    r.dots < 2 -> "add a second dot to start joining"
                    r.read == null || r.stale -> "changed since its last reading"
                    r.read.optString("by") == "counts" -> "plain reading · written one while charging"
                    else -> "read ${fmt.format(Date(r.read.optLong("ts")))}"
                }
                Text("${r.dots} dots · $status" + (if (r.offers > 0) " · ${r.offers} saves may belong here" else "") +
                    (if (r.t.grow) " · grows on its own" else ""), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    val shown = seeds.filter { it.key !in dismissed }
    if (shown.isNotEmpty()) {
        Text("Forming on their own", style = MaterialTheme.typography.titleMedium)
        shown.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("You're collecting: ${s.name}", style = MaterialTheme.typography.titleSmall)
                    Text("${s.saveIds.size} saves, ${s.recent} in the last two weeks", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            scope.launch {
                                val tid = withContext(Dispatchers.IO) {
                                    val t = app.trees.create(s.name, "", origin = "seed")
                                    s.saveIds.forEach { app.trees.addSave(t.id, it) }
                                    t.id
                                }
                                TreeWork.readSoon(ctx); onOpen(tid)
                            }
                        }) { Text("Start a tree") }
                        TextButton(onClick = {
                            app.prefs.edit().putStringSet("tree_seeds_dismissed", dismissed + s.key).apply(); tick++
                        }) { Text("Not now") }
                    }
                }
            }
        }
    }
    if (creating) TreeDialog("New tree", "", "", onCancel = { creating = false }) { title, aim ->
        creating = false
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.trees.create(title, aim).id } }
                .onSuccess(onOpen).onFailure { error = it.message }
        }
    }
    sealed?.let { bytes ->
        PassDialog("This tree is sealed", "Type the passphrase it was shared with.", onCancel = { sealed = null }) { pass -> sealed = null; merge(bytes, pass) }
    }
}

// -- one tree ------------------------------------------------------------------------------------------------------

private class View(val tree: Trees.Tree, val dots: List<Trees.Dot>, val links: List<Trees.Link>, val threads: List<JSONObject>,
                   val reading: JSONObject, val stale: Boolean, val offers: List<Trees.Save>, val layout: TreeLayout.Map)

private fun load(app: EraApp, tid: String): View? {
    val t = app.trees.get(tid) ?: return null
    val dots = app.trees.dots(tid)
    val stored = app.trees.reading(tid)
    val stale = stored == null || app.trees.stale(tid)
    val (reading, links) = if (!stale) stored!! to app.trees.links(tid) else TreeReader(app.trees, null).preview(tid)
    val threadsJson = reading.optJSONArray("threads")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    val threads = threadsJson.map { j ->
        Trees.Thread(j.optInt("n"), 0, j.optJSONArray("dots")?.let { a -> (0 until a.length()).map { a.optLong(it) } }.orEmpty(),
            j.optString("name"), emptyList(), null, null, j.optInt("recent"), j.optString("pace"))
    }.filter { th -> th.dots.all { id -> dots.any { it.id == id } } }
    val placed = threads.flatMap { it.dots }.toSet()
    val all = threads + dots.filter { it.id !in placed }.mapIndexed { k, d -> Trees.Thread(threads.size + k + 1, 0, listOf(d.id), d.title, emptyList(), null, null, 0, "single") }
    return View(t, dots, links, threadsJson, reading, stale, app.trees.offers(tid).mapNotNull { app.trees.save(it) }, TreeLayout.layout(dots, all))
}

@Composable
private fun TreeDetail(tid: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val view by produceState<View?>(null, tick) { value = withContext(Dispatchers.IO) { load(app, tid) } }
    var selected by remember { mutableStateOf<Long?>(null) }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    fun change(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { block() }; TreeWork.readSoon(ctx); tick++ }

    TextButton(onClick = onBack) { Text("← All trees") }
    val v = view ?: run { Text("Opening…"); return }
    val rd = v.reading
    Text(rd.optString("title").ifBlank { v.tree.title }, style = MaterialTheme.typography.headlineSmall)
    if (rd.optString("title").isNotBlank() && rd.optString("title") != v.tree.title) Text(v.tree.title, style = MaterialTheme.typography.bodyMedium)
    Text(if (v.tree.purpose.isBlank()) "No aim written yet." else "Aim: ${v.tree.purpose}", style = MaterialTheme.typography.bodySmall)
    if (v.tree.origin.startsWith("shared by")) Text("Opened from a file ${v.tree.origin}.", style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { editing = true }) { Text("Edit aim") }
        Switch(checked = v.tree.grow, onCheckedChange = { on -> change { app.trees.update(tid, settings = mapOf("grow" to on)) } })
        Text("Grow on its own", style = MaterialTheme.typography.bodySmall)
    }
    if (v.tree.grow) Text("New saves that clearly belong here join by themselves; others are offered below.", style = MaterialTheme.typography.bodySmall)
    val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    Text(when {
        v.dots.size < 2 -> "Add at least two dots to join them."
        v.stale || rd.optString("by") == "counts" -> "Plain reading from the counts. The written reading comes the next time your phone charges (it needs the text model pushed over USB)."
        else -> "Read ${fmt.format(Date(rd.optLong("ts")))} on this phone."
    }, style = MaterialTheme.typography.bodySmall)

    if (v.dots.isNotEmpty()) TreeMap(v, selected) { selected = it }
    selected?.let { sid -> v.dots.firstOrNull { it.id == sid } }?.let { d -> DotCard(d, onRemove = { selected = null; change { app.trees.removeDot(tid, d.id) } }) }

    Reading(rd, v.dots) { selected = it }
    Branches(v)

    if (v.offers.isNotEmpty()) {
        Text("May belong here", style = MaterialTheme.typography.titleMedium)
        v.offers.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(s.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                    Row { TextButton(onClick = { change { app.trees.addSave(tid, s.id) } }) { Text("Add") }
                        TextButton(onClick = { change { app.trees.dropOffer(tid, s.id) } }) { Text("Not this one") } }
                }
            }
        }
    }
    Shared(v.tree)

    HorizontalDivider()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { adding = !adding; sharing = false }) { Text(if (adding) "Close" else "Add dots") }
        OutlinedButton(onClick = { sharing = !sharing; adding = false }, enabled = v.dots.isNotEmpty()) { Text("Share") }
    }
    if (adding) AddPanel(v) { tick++; TreeWork.readSoon(ctx) }
    if (sharing) SharePanel(v)
    if (v.dots.isNotEmpty()) OutlinedButton(onClick = {
        Nav.task(Goal("Plan ${v.tree.title.replaceFirstChar { it.lowercase() }} from my tree", treeId = v.tree.id))
    }) { Text("Make a task from this tree") }
    TextButton(onClick = { deleting = true }) { Text("Delete this tree", color = MaterialTheme.colorScheme.error) }

    if (editing) TreeDialog("Edit tree", v.tree.title, v.tree.purpose, onCancel = { editing = false }) { title, aim ->
        editing = false; change { app.trees.update(tid, title = title, purpose = aim) }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false },
        title = { Text("Delete “${v.tree.title}”?") },
        text = { Text("The tree, its ${v.dots.size} dots and its readings are deleted from this phone. Your saves stay.") },
        confirmButton = { TextButton(onClick = { deleting = false; scope.launch { withContext(Dispatchers.IO) { app.trees.delete(tid) }; onBack() } }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } })
}

@Composable
private fun TreeMap(v: View, selected: Long?, onSelect: (Long?) -> Unit) {
    val m = v.layout
    val bark = Color(0xFF7A5C3C); val leaf = Color(0xFF2E7D50); val note = Color(0xFFC47828); val line = Color(0xFF5C6BC0)
    val shared = Color(0xFF8D8D8D); val ink = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().aspectRatio(m.w / m.h).pointerInput(m) {
        detectTapGestures { tap ->
            val s = size.width / m.w
            val hit = m.pos.minByOrNull { (_, p) -> (p.x * s - tap.x).let { it * it } + (p.y * s - tap.y).let { it * it } }
            onSelect(hit?.takeIf { (_, p) -> Offset(p.x * s - tap.x, p.y * s - tap.y).getDistance() < 28.dp.toPx() }?.key)
        }
    }) {
        val s = size.width / m.w
        fun o(p: TreeLayout.P) = Offset(p.x * s, p.y * s)
        drawLine(bark.copy(alpha = 0.4f), Offset(0f, (m.root.y + 14) * s), Offset(size.width, (m.root.y + 14) * s), 2f)
        drawLine(bark, o(m.root), o(m.fork), 9f * s + 2f, StrokeCap.Round)
        for (b in m.branches) {
            val p = Path().apply { moveTo(b.from.x * s, b.from.y * s); quadraticTo(b.ctrl.x * s, b.ctrl.y * s, b.to.x * s, b.to.y * s) }
            drawPath(p, bark, style = Stroke(width = (3f + b.size) * s + 1f, cap = StrokeCap.Round))
        }
        m.stems.forEach { (id, st) -> m.pos[id]?.let { drawLine(bark, o(st), o(it), 2.5f * s + 0.5f) } }
        for (ln in v.links) {
            val a = m.pos[ln.a] ?: continue; val b = m.pos[ln.b] ?: continue
            drawLine(leaf.copy(alpha = (0.15 + 0.5 * ln.strength).toFloat()), o(a), o(b), 1.5f + 3f * ln.strength.toFloat())
        }
        for (d in v.dots) {
            val p = m.pos[d.id] ?: continue
            val c = when { d.kind == "note" -> note; d.kind == "line" -> line; d.by !in setOf("you", "grew") -> shared; else -> leaf }
            drawCircle(c, radius = 11f * s + 6f, center = o(p))
            if (d.id == selected) drawCircle(ink, radius = 15f * s + 8f, center = o(p), style = Stroke(3f))
        }
        drawCircle(ink, radius = 14f * s + 6f, center = o(m.root))
    }
    Text("Green: saves · orange: your notes · blue: lines about you · grey: from someone else. Tap a dot.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DotCard(d: Trees.Dot, onRemove: () -> Unit) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val kind = when (d.kind) { "note" -> "Your note"; "line" -> "A line about you"; "story" -> "From ${d.by}"; else -> "Save · ${d.meta.optString("platform")}" }
            Text(kind + if (d.by == "grew") " · joined by itself" else "", style = MaterialTheme.typography.labelSmall)
            Text(d.title, style = MaterialTheme.typography.titleSmall)
            if (d.gist.isNotBlank() && d.gist != d.title) Text(d.gist, style = MaterialTheme.typography.bodySmall)
            if (d.quote.isNotBlank()) Text("“${d.quote}”", style = MaterialTheme.typography.bodySmall)
            Row {
                d.url?.let { u -> TextButton(onClick = {
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("Open") } }
                TextButton(onClick = onRemove) { Text("Remove from tree") }
            }
        }
    }
}

@Composable
private fun Reading(rd: JSONObject, dots: List<Trees.Dot>, onDot: (Long) -> Unit) {
    val byId = dots.associateBy { it.id }
    fun claims(key: String) = rd.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    val memory = rd.optJSONArray("memory")?.let { a -> (0 until a.length()).associate { a.getJSONObject(it).optInt("n") to a.getJSONObject(it).optString("text") } }.orEmpty()
    for ((head, key) in listOf("What they add up to" to "pattern", "Where it's heading" to "trend", "Next steps" to "direction")) {
        val cs = claims(key)
        if (cs.isEmpty()) continue
        Text(head, style = MaterialTheme.typography.titleMedium)
        cs.forEachIndexed { i, c ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text((if (key == "direction") "${i + 1}. " else "") + c.optString("text"), style = MaterialTheme.typography.bodyMedium)
                val on = c.optJSONArray("dots")?.let { a -> (0 until a.length()).mapNotNull { byId[a.optLong(it)] } }.orEmpty()
                val mem = c.optJSONArray("memory")?.let { a -> (0 until a.length()).mapNotNull { memory[a.optInt(it)] } }.orEmpty()
                if (on.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Rests on:", style = MaterialTheme.typography.labelSmall)
                    on.forEach { d -> Text(d.title.take(28), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onDot(d.id) }) }
                }
                if (mem.isNotEmpty()) Text("And what you told ERA: " + mem.joinToString("; ") { it.take(60) }, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    rd.optJSONArray("open")?.takeIf { it.length() > 0 }?.let { a ->
        Text("Still open", style = MaterialTheme.typography.titleMedium)
        for (i in 0 until a.length()) Text("• " + a.optString(i), style = MaterialTheme.typography.bodyMedium)
    }
    val dropped = rd.optInt("dropped")
    if (dropped > 0) Text("$dropped sentences were set aside because they didn't rest on your dots.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Branches(v: View) {
    val says = v.reading.optJSONObject("thread_says") ?: JSONObject()
    val big = v.threads.filter { (it.optJSONArray("dots")?.length() ?: 0) >= 2 }
    val loose = v.threads.count { (it.optJSONArray("dots")?.length() ?: 0) == 1 } + v.dots.count { d -> v.threads.none { t -> t.optJSONArray("dots")?.let { a -> (0 until a.length()).any { a.optLong(it) == d.id } } == true } }
    if (big.isEmpty() && loose == 0) return
    Text("Branches", style = MaterialTheme.typography.titleMedium)
    big.forEach { t ->
        val pace = Trees.PACES[t.optString("pace")].orEmpty()
        Text("${t.optString("name")} — ${t.optJSONArray("dots")!!.length()} dots" + (if (pace.isNotBlank()) " · $pace" else ""), style = MaterialTheme.typography.bodyMedium)
        says.optString(t.optInt("n").toString()).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    if (loose > 0) Text("Not joined yet: $loose ${if (loose == 1) "dot" else "dots"} (on the ground beside you on the map). They are still read with the rest.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Shared(t: Trees.Tree) {
    val shared = t.settings.optJSONArray("shared")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
    shared.forEach { s ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("${s.optString("by")}'s reading" + (s.optString("title").takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()), style = MaterialTheme.typography.titleSmall)
                s.optJSONArray("pattern")?.let { a -> for (i in 0 until a.length()) Text(a.getJSONObject(i).optString("text"), style = MaterialTheme.typography.bodySmall) }
                s.optJSONArray("direction")?.let { a -> for (i in 0 until a.length()) Text("${i + 1}. " + a.getJSONObject(i).optString("text"), style = MaterialTheme.typography.bodySmall) }
                Text("Their words, kept as they sent them.", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun AddPanel(v: View, onChanged: () -> Unit) {
    val app = LocalContext.current.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    val tid = v.tree.id
    val suggestions by produceState(emptyList<Trees.Suggestion>(), tick) {
        value = withContext(Dispatchers.IO) { runCatching { app.trees.suggest(tid, v.tree.purpose) }.getOrDefault(emptyList()) }
    }
    val found by produceState(emptyList<Trees.Save>(), query, tick) {
        value = if (query.trim().length < 3) emptyList() else withContext(Dispatchers.IO) {
            val q = query.trim().lowercase(); val inside = v.dots.mapNotNull { it.ref }.toSet()
            app.trees.saves(limit = 3000).filter { it.id.toString() !in inside && ("${it.title} ${it.summary} ${it.text}").lowercase().contains(q) }.take(12)
        }
    }
    val lines by produceState(emptyList<app.era.wallet.ContextLines.Line>(), tick) {
        value = if (!app.consent.granted(Purpose.CONTEXT_WALLET)) emptyList() else withContext(Dispatchers.IO) {
            val inside = v.dots.filter { it.kind == "line" }.mapNotNull { it.ref }.toSet()
            app.context.lines().filter { it.id.toString() !in inside && it.family != "keywords" }.take(40)
        }
    }
    fun add(block: () -> Long?) = scope.launch {
        val id = withContext(Dispatchers.IO) { runCatching(block).getOrNull() }
        msg = if (id == null) "Already in the tree, or the tree is full (${Trees.MAX_DOTS} dots)." else null
        tick++; onChanged()
    }
    msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Text("Suggested from your saves", style = MaterialTheme.typography.titleSmall)
    if (suggestions.isEmpty()) Text(if (v.dots.isEmpty() && v.tree.purpose.isBlank()) "Write an aim, or add a first dot, and ERA suggests saves that belong."
        else "Nothing in your saves stands out as belonging here yet.", style = MaterialTheme.typography.bodySmall)
    suggestions.forEach { s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.save.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                Text(s.why, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
            TextButton(onClick = { add { app.trees.addSave(tid, s.save.id) } }) { Text("Add") }
        }
    }
    OutlinedTextField(query, { query = it }, label = { Text("Search your saves") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    found.forEach { s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            TextButton(onClick = { add { app.trees.addSave(tid, s.id) } }) { Text("Add") }
        }
    }
    OutlinedTextField(note, { note = it }, label = { Text("Write a note") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Button(onClick = { val n = note; note = ""; add { app.trees.addNote(tid, n) } }, enabled = note.isNotBlank()) { Text("Add note") }
    if (lines.isNotEmpty()) {
        Text("From your Context Wallet", style = MaterialTheme.typography.titleSmall)
        lines.forEach { l ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(l.text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                TextButton(onClick = { add { app.trees.addLine(tid, l.id, l.family, l.text) } }) { Text("Add") }
            }
        }
    }
}

@Composable
private fun SharePanel(v: View) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var notes by remember { mutableStateOf(true) }
    var private by remember { mutableStateOf(false) }
    var you by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val inc = TreeShare.Include(notes, private, you)
    val bundle by produceState<JSONObject?>(null, inc) { value = withContext(Dispatchers.IO) { runCatching { TreeShare(app.trees).bundle(v.tree.id, inc) }.getOrNull() } }
    Text("Share", style = MaterialTheme.typography.titleSmall)
    Text("ERA makes the text, picture or file here and hands it to the app you pick. Nothing is sent by ERA.", style = MaterialTheme.typography.bodySmall)
    @Composable fun sw(label: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(on, set); Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
    sw("Include your notes", notes) { notes = it }
    sw("Include what's only yours (lines about you, saves without a link), as a name and a gist", private) { private = it }
    sw("Include sentences that draw on what ERA knows about you", you) { you = it }
    val b = bundle ?: run { Text("Preparing…"); return }
    val left = b.getJSONObject("left_out")
    val held = left.optInt("dots"); val sentences = left.optInt("sentences_private") + left.optInt("sentences_you")
    Text(if (held + sentences == 0) "Everything in this tree goes." else "Stays behind: $held ${if (held == 1) "dot" else "dots"}, $sentences ${if (sentences == 1) "sentence" else "sentences"}.",
        style = MaterialTheme.typography.bodyMedium)
    val share = TreeShare(app.trees)
    val title = v.tree.title
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { TreeShareOut.text(ctx, share.asText(b), title) }) { Text("Text") }
        OutlinedButton(onClick = { TreeShareOut.text(ctx, share.asText(b, markdown = true), title) }) { Text("Markdown") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = { scope.launch {
            busy = true
            val png = withContext(Dispatchers.Default) { TreeShareOut.picture(b) }
            TreeShareOut.file(ctx, png, TreeShareOut.fileName(title, ".png"), "image/png", title); busy = false
        } }) { Text("Picture") }
        OutlinedButton(enabled = !busy, onClick = { asking = true }) { Text("File for ERA") }
    }
    if (asking) PassDialog("Seal the file?", "With a passphrase, only someone who has it can open the file. Leave it empty to share it unsealed.",
        allowEmpty = true, onCancel = { asking = false }) { pass ->
        asking = false
        scope.launch {
            busy = true
            val bytes = withContext(Dispatchers.Default) { share.seal(b, pass.takeIf { it.isNotEmpty() }) }
            pass.fill(' ')
            TreeShareOut.file(ctx, bytes, TreeShareOut.fileName(title, ".actiontree"), "application/octet-stream", title); busy = false
        }
    }
}

// -- dialogs -------------------------------------------------------------------------------------------------------

@Composable
private fun TreeDialog(head: String, title0: String, aim0: String, onCancel: () -> Unit, onOk: (String, String) -> Unit) {
    var title by remember { mutableStateOf(title0) }
    var aim by remember { mutableStateOf(aim0) }
    AlertDialog(onDismissRequest = onCancel, title = { Text(head) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(80) }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(aim, { aim = it.take(600) }, label = { Text("Aim, in your words") }, minLines = 2)
                Text("For example: “a week in south Goa in March, on a small budget”.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onOk(title.trim(), aim.trim()) }, enabled = title.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } })
}

@Composable
private fun PassDialog(head: String, note: String, allowEmpty: Boolean = false, onCancel: () -> Unit, onOk: (CharArray) -> Unit) {
    var pass by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onCancel, title = { Text(head) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(note, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(pass, { pass = it }, label = { Text("Passphrase") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(onClick = { val p = pass.toCharArray(); pass = ""; onOk(p) }, enabled = allowEmpty || pass.isNotEmpty()) {
            Text(if (allowEmpty && pass.isEmpty()) "Share unsealed" else "OK") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } })
}
