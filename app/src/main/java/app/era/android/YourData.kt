package app.era.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.era.consent.Erasure
import app.era.consent.Purpose
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** You → your data (PLAN.md §8D "Rights"): export everything (Markdown and JSON) to a file you pick, or delete everything. */
@Composable
fun YourData() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        message = "Exporting…"
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching { "Exported ${Export.write(ctx, uri)} rows. Vault numbers are masked in the export." }
                    .getOrElse { "The export failed: ${it.javaClass.simpleName}" }
            }
        }
    }
    Text("Your data", style = MaterialTheme.typography.titleLarge)
    Text("Export writes everything ERA keeps about you into one file (Markdown to read, JSON for other tools) wherever you choose. " +
        "Copy it to your laptop over USB. Nothing is sent anywhere.", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { save.launch(Export.fileName()) }) { Text("Export my data") }
    TextButton(onClick = { confirm = true }) { Text("Delete everything", color = MaterialTheme.colorScheme.error) }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

    if (confirm) {
        var typed by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Delete everything?") },
            text = {
                androidx.compose.foundation.layout.Column {
                    Text("Every purpose is turned off and its data deleted from this phone: saves, Wallet cards and their key, trees, tasks, " +
                        "the feed, what ERA learned about you, your questions. This can't be undone. The consent log stays as the record of " +
                        "what you agreed to, and the outside log stays for a year as the record of what ERA did. Backups on your laptop are not touched.")
                    OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("Type DELETE to confirm") })
                }
            },
            confirmButton = { TextButton(enabled = typed.trim() == "DELETE", onClick = {
                confirm = false; message = "Deleting…"
                scope.launch {
                    message = withContext(Dispatchers.IO) { runCatching { deleteEverything(app); "Everything is deleted. Turn purposes back on in the consent centre when you want." }
                        .getOrElse { "Deleting failed part-way: ${it.javaClass.simpleName}. Try again." } }
                }
            }) { Text("Delete everything") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
    }
}

/** Withdraws every purpose (recorded in the consent log), then sweeps whatever any purpose could have left. */
fun deleteEverything(app: EraApp) {
    Purpose.entries.filter { app.consent.granted(it) }.forEach { p -> if (app.consent.granted(p)) app.consent.withdraw(p, erase = true) { q -> beforeErase(app, q) } }
    Purpose.entries.forEach { beforeErase(app, it) }
    val sql = EraSql(app.db)
    sql.tx {
        Purpose.entries.flatMap { Erasure.statements(it) }.forEach { sql.exec(it) }
        listOf("DELETE FROM model_state", "DELETE FROM frame_queue", "DELETE FROM media_queue", "DELETE FROM reel_reads", "DELETE FROM jobs", "DELETE FROM health", "DELETE FROM events", "DELETE FROM feedback",
            "DELETE FROM item_vectors", "DELETE FROM phone_files")
            .forEach { sql.exec(it) }
        sql.exec(Erasure.ORPHAN_ITEMS)
    }
    File(app.cacheDir, "shared").deleteRecursively()
    BrainEngine.brain(app).invalidate()
}
