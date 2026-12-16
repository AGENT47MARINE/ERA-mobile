package app.era.android

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab as TopTab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.era.brain.Card as FeedCard
import app.era.brain.Feedback
import app.era.brain.Interests
import app.era.brain.Ranker
import app.era.brain.State
import app.era.brain.TasteMap
import app.era.brain.Taxonomy
import app.era.consent.Purpose
import app.era.tasks.Goal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * For You (PLAN.md §12): the ranked feed, with Keep · Not for me · More like this · Open and a "because" line on every
 * card, and a Saves tab listing your saves by kind, with search.
 */
@Composable
fun ForYouScreen() {
    var top by remember { mutableIntStateOf(0) }
    TabRow(selectedTabIndex = top) {
        TopTab(selected = top == 0, onClick = { top = 0 }, text = { Text("For you") })
        TopTab(selected = top == 1, onClick = { top = 1 }, text = { Text("Saves") })
    }
    if (top == 0) Feed() else SavesList()
}

@Composable
private fun Feed() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val saves = app.consent.granted(Purpose.SAVES)
    val feed = app.consent.granted(Purpose.FEED)
    val cards by produceState<List<FeedCard>?>(null, version) {
        value = withContext(Dispatchers.IO) { runCatching { BrainEngine.brain(app).forYou() }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(refreshing) {          // watch a refresh you asked for, then show what came in
        if (!refreshing) return@LaunchedEffect
        delay(1500)
        while (withContext(Dispatchers.IO) { BrainEngine.refreshing(ctx) }) delay(1500)
        refreshing = false; version++
    }

    SuggestionCard()
    AgentCards()
    if (!saves && !feed) {
        Text("For You is built from what you share to ERA and from public news stories. Both are off.")
        Text("Turn on Saves or Feed in You → Consent centre.", style = MaterialTheme.typography.bodySmall)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(when {
            !feed -> "Feed is off: only your own saves come back here. Turn on Feed in You → Consent centre for public stories."
            else -> "Public stories from a fixed list, ranked on this phone."
        }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        if (feed) TextButton(enabled = !refreshing, onClick = { BrainEngine.refreshNow(ctx); refreshing = true }) { Text(if (refreshing) "Fetching…" else "Refresh") }
    }
    if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
    val list = cards
    when {
        list == null -> Text("Ranking…", style = MaterialTheme.typography.bodySmall)
        list.isEmpty() -> Text(if (feed) "Nothing yet. Tap Refresh to fetch today's stories, or share a few things to ERA." else "Share a few things to ERA; they come back here at spaced intervals.")
        else -> list.forEachIndexed { i, c ->
            FeedCardView(c, hot = i == 0, onAct = { action ->
                scope.launch {
                    withContext(Dispatchers.IO) { BrainEngine.brain(app).act(c, action) }
                    BrainEngine.changed(app); version++
                }
            }, onChanged = { scope.launch { BrainEngine.changed(app); version++ } })
        }
    }
}

@Composable
private fun FeedCardView(c: FeedCard, hot: Boolean = false, onAct: (String) -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var topic by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), hot = hot) {     // the top card is the one that matters most (DESIGN-SYSTEM.md)
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Tag(when (c.kind) { "story" -> c.source; "resurface" -> "Your save"; "radar" -> "Wallet · coming up"; "intent" -> "Trees"; else -> "Your week" })
            Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
            if (c.body.isNotBlank()) Text(c.body, style = MaterialTheme.typography.bodySmall, maxLines = 4)
            if (c.because.isNotEmpty()) Text("Because: " + c.because.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(enabled = c.category != null) { topic = !topic })
            if (topic) c.category?.let { cat ->
                val name = Taxonomy.name(cat)
                Row {
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).interests.setWeight(cat, 1.5) }; topic = false; onChanged() } }) { Text("More about $name") }
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).interests.setMuted(cat, true) }; topic = false; onChanged() } }) { Text("Mute $name") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (c.kind) {
                    "story", "resurface" -> {
                        TextButton(onClick = { onAct(Feedback.KEEP) }) { Text("Keep") }
                        TextButton(onClick = { onAct(Feedback.NOT_FOR_ME) }) { Text("Not for me") }
                        TextButton(onClick = { onAct(Feedback.MORE) }) { Text("More like this") }
                        if (c.url != null) TextButton(onClick = {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url))) }
                            onAct(Feedback.OPEN)
                        }) { Text("Open") }
                    }
                    "radar" -> {
                        OutlinedButton(onClick = {
                            val what = c.title.substringBefore(" expires").substringBefore(" is due").replaceFirstChar { it.lowercase() }
                            Nav.task(Goal("Compare and renew my $what before it runs out", cardId = c.ref))
                        }) { Text("Compare and renew") }
                        TextButton(onClick = { onAct(Feedback.DISMISS) }) { Text("Not now") }
                    }
                    "intent" -> {
                        OutlinedButton(onClick = {
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { runCatching { BrainEngine.brain(app).makeTree(c) }.getOrNull() }
                                if (id != null) { TreeWork.readSoon(ctx); Nav.tab = Tab.TREES }
                            }
                        }) { Text("Make it a tree") }
                        TextButton(onClick = { onAct(Feedback.DISMISS) }) { Text("Not now") }
                    }
                    else -> TextButton(onClick = { onAct(Feedback.DISMISS) }) { Text("Hide") }
                }
            }
        }
    }
}

/** Saves by kind (place, food, event, product, how-to, idea…), with search, plus stories you kept. */
@Composable
private fun SavesList() {
    val ctx = LocalContext.current
    val app = ctx.era
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var forget by remember { mutableStateOf<Long?>(null) }
    data class Row(val id: Long, val title: String, val ts: Long, val card: JSONObject?, val kind: String, val url: String? = null)
    val rows by produceState(emptyList<Row>(), version) {
        value = withContext(Dispatchers.IO) {
            if (!app.consent.granted(Purpose.SAVES)) emptyList() else
            app.db.db.rawQuery("""SELECT coalesce(i.title, i.url, substr(i.card_text, 1, 120)), s.shared_at, c.json, coalesce(s.kind, ''), s.id, i.url FROM saves s
                JOIN items i ON i.id = s.item_id LEFT JOIN cards c ON c.save_id = s.id ORDER BY s.shared_at DESC LIMIT 500""", null).use { c ->
                buildList { while (c.moveToNext()) {
                    val card = c.getString(2)?.let { runCatching { JSONObject(it) }.getOrNull() }
                    add(Row(c.getLong(4), c.getString(0) ?: "Saved item", c.getLong(1), card, card?.optString("kind")?.takeIf { it.isNotBlank() } ?: c.getString(3).ifBlank { "other" }, c.getString(5)))
                } }
            }
        }
    }
    val kept by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            if (!app.consent.granted(Purpose.FEED)) emptyList() else
            app.db.db.rawQuery("""SELECT f.title, f.url FROM feed_items f JOIN feedback b ON b.target_id = f.id AND b.target_kind = 'feed' AND b.action = 'keep'
                ORDER BY b.ts DESC LIMIT 100""", null).use { c -> buildList { while (c.moveToNext()) add((c.getString(0) ?: "") to (c.getString(1) ?: "")) } }
        }
    }
    if (!app.consent.granted(Purpose.SAVES)) { Text("Saves is off. Turn it on in You → Consent centre, then share a link to ERA."); return }
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search your saves") }, singleLine = true)
    val kinds = rows.map { it.kind }.distinct().sorted()
    if (kinds.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(kind == null, { kind = null }, label = { Text("All") })
        kinds.take(6).forEach { k -> FilterChip(kind == k, { kind = if (kind == k) null else k }, label = { Text(k.replace('_', ' ')) }) }
    }
    val q = query.trim().lowercase()
    val shown = rows.filter { r -> (kind == null || r.kind == kind) &&
        (q.isEmpty() || (r.title + " " + r.card?.optString("title") + " " + r.card?.optString("summary")).lowercase().contains(q)) }
    if (rows.isEmpty()) Text("Share a link or some text to “Save to ERA” from any app.")
    val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    shown.take(100).forEach { r ->
        val card = r.card
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text(card?.optString("title")?.takeIf { it.isNotBlank() } ?: r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                card?.optString("summary")?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3) }
                val state = when (card?.optString("writer")) { null -> "reading…"; "rules" -> "plain card · the model reads it while charging"; else -> "read on this phone" }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${fmt.format(Date(r.ts))} · ${r.kind.replace('_', ' ')} · $state", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    r.url?.takeIf { it.startsWith("https://") }?.let { u -> TextButton(onClick = { EraBrowserActivity.open(ctx, u, r.id) }) { Text("Open in ERA") } }
                    TextButton(onClick = { forget = r.id }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    forget?.let { id ->
        AlertDialog(onDismissRequest = { forget = null }, title = { Text("Delete this save?") },
            text = { Text("The save, its card, what ERA learned from it and its place in any tree are deleted from this phone. This can't be undone.") },
            confirmButton = { TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).forgetSave(id) }; BrainEngine.changed(app); forget = null; version++ }
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { forget = null }) { Text("Keep it") } })
    }
    if (kept.isNotEmpty()) {
        Text("Stories you kept", style = MaterialTheme.typography.titleSmall)
        val ctx = LocalContext.current
        kept.filter { q.isEmpty() || it.first.lowercase().contains(q) }.forEach { (t, u) ->
            Text(t, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clickable { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } })
        }
    }
}

/** You → interests (sliders, mute) and taste map (rename, hide), and how far the ranker has learned (PLAN.md §12). */
@Composable
fun YourProfile() {
    val app = LocalContext.current.era
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var all by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Pair<String, String>?>(null) }
    if (!app.consent.granted(Purpose.SAVES) && !app.consent.granted(Purpose.FEED)) return
    data class P(val interests: List<Triple<String, Double, Int>>, val prefs: Interests.Prefs, val muted: Set<String>,
                 val tastes: List<TasteMap.Taste>, val feedback: Int, val ranker: JSONObject?)
    val p by produceState<P?>(null, version) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val b = BrainEngine.brain(app)
                val m = b.model()
                P(Taxonomy.ALL.map { Triple(it.id, m.profile.overall[it.id] ?: 0.0, m.profile.trend(it.id)) }.sortedByDescending { it.second },
                    m.profile.prefs, m.profile.muted, m.taste.tastes.filter { it.size >= 2 && it.auto.isNotBlank() }.sortedByDescending { it.share },
                    b.rankerRows().size, b.state.get(State.RANKER))
            }.getOrNull()
        }
    }
    val v = p ?: return
    Text("Your interests", style = MaterialTheme.typography.titleLarge)
    Text("Built on this phone from what you share and your feedback. Slide to see more or less of one; mute takes it off For You.",
        style = MaterialTheme.typography.bodySmall)
    val list = v.interests.filter { all || it.second > 0.05 || it.first in v.muted }.take(if (all) 35 else 12)
    if (list.isEmpty()) Text("Nothing yet: share a few things to ERA, or react to stories in For You.", style = MaterialTheme.typography.bodySmall)
    list.forEach { (id, score, trend) ->
        val muted = id in v.muted
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Taxonomy.name(id) + (if (trend >= 2) "  ↑" else if (trend <= -2) "  ↓" else ""), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = if (muted) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                Text(if (muted) "muted" else "${(score * 100).toInt()}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(48.dp))
                Switch(!muted, { on -> scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).interests.setMuted(id, !on) }; BrainEngine.changed(app); version++ } })
            }
            if (!muted) {
                var w by remember(id, version) { mutableStateOf(v.prefs.w(id).toFloat()) }
                Slider(w, { w = it }, valueRange = 0f..2f, steps = 7, onValueChangeFinished = {
                    scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).interests.setWeight(id, w.toDouble()) }; BrainEngine.changed(app); version++ }
                })
            }
        }
    }
    TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "Show all 35") }

    Text("Your tastes", style = MaterialTheme.typography.titleLarge)
    Text("Groups of what you engage with, named from their own words. Rename one, or hide it: a hidden taste stops shaping anything.",
        style = MaterialTheme.typography.bodySmall)
    if (v.tastes.isEmpty()) Text("Your tastes appear after a few related saves.", style = MaterialTheme.typography.bodySmall)
    v.tastes.take(16).forEach { t ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (t.shown) t.name else "${t.auto} (hidden)", style = MaterialTheme.typography.bodyMedium)
                Text("${t.size} items · ${t.words.take(4).joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { renaming = t.auto to t.name }) { Text("Rename") }
            if (t.shown) TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).hideTaste(t.auto) }; BrainEngine.changed(app); version++ } }) { Text("Hide") }
        }
    }
    val r = v.ranker
    Text(when {
        v.feedback < Ranker.MIN_FEEDBACK -> "Learning from your feedback: ${v.feedback} of ${Ranker.MIN_FEEDBACK} reactions before ERA trains its own ranking."
        r?.optBoolean("promoted") == true -> "Your own ranking is on: it beat the plain ranking on your newest reactions (${"%.2f".format(r.optDouble("auc"))} vs ${"%.2f".format(r.optDouble("base_auc"))})."
        else -> "Your own ranking is trained but stays off until it beats the plain ranking on your newest reactions."
    }, style = MaterialTheme.typography.bodySmall)

    renaming?.let { (auto, current) ->
        var text by remember(auto) { mutableStateOf(current) }
        AlertDialog(onDismissRequest = { renaming = null },
            title = { Text("Name this taste") },
            text = { OutlinedTextField(text, { text = it.take(40) }, singleLine = true, supportingText = { Text("Say what you like, not what you don't.") }) },
            confirmButton = { TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { BrainEngine.brain(app).renameTaste(auto, text) }; BrainEngine.changed(app); renaming = null; version++ }
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
}
