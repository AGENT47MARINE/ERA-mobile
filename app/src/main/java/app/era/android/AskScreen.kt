package app.era.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.era.brain.Ask
import app.era.brain.AskAnswer
import app.era.brain.Source
import app.era.brain.State
import app.era.brain.Understanding
import app.era.tasks.Jobs
import app.era.wallet.EraSql
import app.era.wallet.WalletList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ask (PLAN.md §8, §12): the question bar, recent questions, and answers that show their sources and the steps taken.
 * Answers about your saves and what you saw are found on the phone; a written answer is shown only if its quote is in
 * the source. Wallet answers are built by code; numbers stay masked until Show (biometric) on the card.
 */
@Composable
fun AskScreen(onOpenWallet: () -> Unit = {}) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<AskAnswer?>(null) }
    var open by remember { mutableStateOf<Long?>(null) }
    var steps by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val recent by produceState(emptyList<String>(), version) { value = withContext(Dispatchers.IO) { Recent.list(app) } }
    val pinned by produceState(emptyList<String>(), version) { value = withContext(Dispatchers.IO) { Pins.list(app) } }

    fun ask(text: String = q) {
        if (text.isBlank() || busy) return
        q = text; busy = true; answer = null; steps = false
        scope.launch {
            answer = withContext(Dispatchers.IO) {
                runCatching { BrainEngine.ask(app).ask(text) }.getOrElse { AskAnswer("Something went wrong while looking: ${it.javaClass.simpleName}.", "none", emptyList(), emptyList(), "none") }
            }
            withContext(Dispatchers.IO) { Recent.add(app, text) }
            busy = false; version++
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(q, { q = it }, Modifier.weight(1f), placeholder = { Text("That reel about the Goa café last week") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { ask() }))
        GoButton("Ask", enabled = !busy) { ask() }
    }
    if (!busy && Jobs.looksLikeJob(q)) TextButton(onClick = { Nav.automation(q) }) { Text("Make this an automation") }
    if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Looking through your things on this phone…", style = MaterialTheme.typography.bodySmall) }

    answer?.let { a ->
        Card(Modifier.fillMaxWidth(), hot = true) {     // the answer is what matters most on this screen
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(a.text, style = MaterialTheme.typography.bodyLarge)
                a.quote?.let { Text("“$it”", style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic) }
                Tag(when (a.confidence) { "high" -> "sure"; "medium" -> "not sure · closest"; "low" -> "a weak guess"; "list" -> "a list"; else -> "nothing found" } +
                    if (a.sources.isNotEmpty()) " · ${a.sources.size} source${if (a.sources.size == 1) "" else "s"}" else "")
            }
        }
        if (a.sources.isNotEmpty()) SectionLabel("Sources")
        a.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        a.sources.forEachIndexed { i, s -> SourceCard(i + 1, s, ctx) }
        a.wallet?.cards?.forEach { c ->
            Card(Modifier.fillMaxWidth().clickable { open = c.id }) {
                Column(Modifier.padding(12.dp)) {
                    Text("Source: ${c.title}", style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(c.issuer, c.numberMasked).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        a.walletList?.let { l ->
            @Composable fun Lines(lines: List<WalletList.Line>) = lines.forEach { line ->
                Card(Modifier.fillMaxWidth().clickable { open = line.card.id }) { Text(line.text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
            }
            Lines(l.lines)
            if (l.more > 0) TextButton(onClick = onOpenWallet) { Text("…and ${l.more} more: open the Wallet") }
            if (l.expired.isNotEmpty()) { Text("Already expired", style = MaterialTheme.typography.titleSmall); Lines(l.expired) }
        }
        if (a.steps.isNotEmpty()) {
            TextButton(onClick = { steps = !steps }) { Text(if (steps) "Hide the steps" else "How ERA found this") }
            if (steps) a.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) }
        }
    }

    if (answer == null && !busy) {
        if (pinned.isNotEmpty()) {
            Text("Pinned", style = MaterialTheme.typography.titleSmall)
            pinned.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).clickable { ask(p) }.padding(vertical = 6.dp))
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { Pins.remove(app, p) }; version++ } }) { Text("Unpin") }
                }
            }
        }
        if (recent.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent questions", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { Recent.clear(app) }; version++ } }) { Text("Clear") }
            }
            recent.forEach { r -> Text(r, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().clickable { ask(r) }.padding(vertical = 6.dp)) }
        } else {
            Text("Try:", style = MaterialTheme.typography.titleSmall)
            listOf("What did I save last week?", "The reel I saved about Goa beaches", "When does my car insurance expire?", "What expires this year?")
                .forEach { ex -> Text(ex, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().clickable { ask(ex) }.padding(vertical = 6.dp)) }
        }
        Text("Everything is searched on this phone. Nothing you ask leaves it.", style = MaterialTheme.typography.bodySmall)
    }
    open?.let { CardDetail(it, onClose = { open = null }) }
}

@Composable
private fun SourceCard(n: Int, s: Source, ctx: Context) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tag("$n"); androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 8.dp))
                Text(s.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
            }
            val where = when (s.kind) { "save" -> "Saved"; "story" -> "Kept from For You"; else -> "Seen on ${Understanding.appName(s.app)}" }
            Text(listOfNotNull(where + " " + Ask.whenSaid(s.at, System.currentTimeMillis()), s.handle?.let { "@" + it.removePrefix("@") }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            s.opensIn?.let { label -> TextButton(onClick = { openLink(ctx, s) }) { Text("Open in $label") } }
            if (s.url?.startsWith("https://") == true) TextButton(onClick = { EraBrowserActivity.open(ctx, s.url!!, s.saveId) }) { Text("Open in ERA") }
        }
    }
}

/** An Instagram or YouTube link opens in its app when it's installed, otherwise in the browser. */
private fun openLink(ctx: Context, s: Source) {
    val uri = Uri.parse(s.url ?: return)
    if (uri.scheme == "content") {   // a photo or document on the phone: opened by its own app, with a read grant for this file only
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .setDataAndType(uri, ctx.contentResolver.getType(uri))) }
        return
    }
    val pkg = when (s.app) { "instagram" -> "com.instagram.android"; "youtube" -> "com.google.android.youtube"; else -> null }
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).apply { pkg?.let { setPackage(it) } }) }
    catch (_: ActivityNotFoundException) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) } }
}

/** The last 10 questions, kept in the encrypted database (never logged anywhere else); Clear removes them. */
private object Recent {
    private const val NAME = "ask.recent"
    fun list(app: EraApp): List<String> = State(EraSql(app.db)).get(NAME)?.optJSONArray("q")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    /** The last 10 distinct questions, and when each of the last 40 was asked (so a repeat can be offered as a pin). */
    fun add(app: EraApp, q: String) {
        val st = State(EraSql(app.db))
        val l = (listOf(q.trim()) + list(app).filter { it != q.trim() }).take(10)
        val old = st.get(NAME)?.optJSONArray("log")
        val log = JSONArray(((0 until (old?.length() ?: 0)).map { old!!.getJSONObject(it) } + JSONObject().put("q", q.trim()).put("t", System.currentTimeMillis())).takeLast(40))
        st.put(NAME, JSONObject().put("q", JSONArray(l)).put("log", log))
    }
    fun clear(app: EraApp) = State(EraSql(app.db)).delete(NAME)
}
