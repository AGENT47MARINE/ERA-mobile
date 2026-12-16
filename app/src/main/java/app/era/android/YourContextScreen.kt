package app.era.android

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.unit.dp
import app.era.wallet.ContextLines
import app.era.wallet.ContextPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wallet → Your context (PLAN.md §12): the Context Wallet's lines by family, each editable, lockable and deletable,
 * your keywords, Undo for your last change, and a summary to paste into another AI app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YourContextScreen() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val lines by produceState(emptyList<ContextLines.Line>(), version) { value = withContext(Dispatchers.IO) { app.context.lines() } }
    val last by produceState<String?>(null, version) { value = withContext(Dispatchers.IO) { app.context.lastChange() } }
    var editing by remember { mutableStateOf<ContextLines.Line?>(null) }
    var adding by remember { mutableStateOf<ContextLines.Family?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun act(block: () -> Unit) = scope.launch(Dispatchers.IO) { block(); version++ }

    Text("A short summary of you that Ask, trees and tasks read. Lines you write or edit are yours: ERA never changes them. " +
        "Delete a line and it is never learned again. Numbers from your vault never appear here.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = {
            scope.launch {
                val n = withContext(Dispatchers.IO) { ContextRefresh.run(app) }
                note = if (n == null) "The Context Wallet is off." else "Refreshed from your saves: $n keywords."; version++
            }
        }) { Text("Refresh now") }
        OutlinedButton(onClick = {
            val s = ContextPack.summary(lines)
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("About me", s))
            note = "Copied ${s.length} characters to paste into another AI app. Private lines, commitments and the vault are left out."
        }) { Text("Copy a summary") }
    }
    last?.let { l ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1)
            TextButton(onClick = { act { app.context.undo() } }) { Text("Undo") }
        }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

    for (f in ContextLines.FAMILIES) {
        val ls = lines.filter { it.family == f.key }
        if (ls.isEmpty() && !f.youCanAdd) continue
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (f.youCanAdd) TextButton(onClick = { adding = f }) { Text("Add") }
        }
        if (ls.isEmpty()) Text(if (f.key == "keywords") "Keywords appear once a few of your saves share them." else "Nothing yet.",
            style = MaterialTheme.typography.bodySmall)
        if (f.key == "keywords") FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ls.forEach { l -> AssistChip(onClick = { editing = l }, label = { Text(l.text + (l.textAlt?.let { " · $it" } ?: "") + if (l.locked) " 🔒" else "") }) }
        } else ls.forEach { l ->
            Column(Modifier.fillMaxWidth().clickable { editing = l }.padding(vertical = 4.dp)) {
                Text(l.text, style = MaterialTheme.typography.bodyMedium)
                Text(listOfNotNull(l.textAlt, if (l.yours) "yours" else "learned", "locked".takeIf { l.locked }, "private".takeIf { l.private }).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    adding?.let { f ->
        var text by remember(f) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { adding = null },
            title = { Text("Add to ${f.label}") },
            text = { OutlinedTextField(text, { text = it.take(400) }, placeholder = { Text(f.hint) }) },
            confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { val t = text; act { app.context.add(f.key, t) }; adding = null }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { adding = null }) { Text("Cancel") } })
    }
    editing?.let { l ->
        var text by remember(l.id) { mutableStateOf(l.text) }
        var locked by remember(l.id) { mutableStateOf(l.locked) }
        var private by remember(l.id) { mutableStateOf(l.private) }
        AlertDialog(onDismissRequest = { editing = null },
            title = { Text(ContextLines.family(l.family)?.label ?: l.family) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(text, { text = it.take(400) })
                    if (!l.yours) Text("Learned from: ${l.evidence.size} of your saves. Editing it makes it yours.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(locked, { locked = it }); Text("Locked: learning never changes it") }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(private, { private = it }); Text("Private: leave out of the summary") }
                }
            },
            confirmButton = { TextButton(onClick = {
                val t = text.trim(); val lk = locked; val pr = private
                act {
                    if (t.isNotEmpty() && t != l.text) app.context.edit(l.id, t)
                    if (lk != l.locked && (t == l.text || !lk)) app.context.setLocked(l.id, lk)
                    if (pr != l.private) app.context.setPrivate(l.id, pr)
                }
                editing = null
            }) { Text("Save") } },
            dismissButton = { Row {
                TextButton(onClick = { act { app.context.delete(l.id) }; editing = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { editing = null }) { Text("Cancel") }
            } })
    }
}
