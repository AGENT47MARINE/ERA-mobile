package app.era.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import app.era.store.BackupCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** You → Backup (PLAN.md R7.3): set the passphrase, back up to Download/ERA for scripts/backup.ps1, restore. */
@Composable
fun BackupSection() {
    val ctx = LocalContext.current
    val app = ctx.era
    var version by remember { mutableIntStateOf(0) }
    val busy by Backup.progress.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }    // "set" | "backup" | "change" | "new"
    val info by produceState<app.era.wallet.BackupKeys.Info?>(null, version, busy) { value = withContext(Dispatchers.IO) { app.backupKeys.current() } }
    val pending by produceState(emptyList<Long>(), version, busy) { value = withContext(Dispatchers.IO) { app.backupKeys.pending() } }
    val history by produceState(emptyList<String>(), version, busy) { value = withContext(Dispatchers.IO) { Backup.history(app) } }

    fun run(work: suspend () -> String) {
        message = null
        app.scope.launch { val m = runCatching { withContext(Dispatchers.IO) { work() } }.getOrElse { it.message ?: it.javaClass.simpleName }
            withContext(Dispatchers.Main) { message = m; version++ } }
    }

    Text("Backup", style = MaterialTheme.typography.titleLarge)
    Text("A backup is one encrypted file in Download/ERA. Copy it to your laptop with scripts/backup.ps1 over USB. " +
        "Only your backup passphrase opens it: ERA can't recover a forgotten one. Models are left out (push them again).",
        style = MaterialTheme.typography.bodySmall)
    busy?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    message?.let { Text(it) }

    val i = info
    if (i == null) {
        Button(enabled = busy == null, onClick = { dialog = "set" }) { Text("Set a backup passphrase") }
    } else {
        Text("Backup key set ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(i.created))}.", style = MaterialTheme.typography.bodySmall)
        if (pending.isNotEmpty()) {
            Text("${pending.size} card number${if (pending.size == 1) "" else "s"} from before the backup key can't go into a backup yet. " +
                "Add them once: one fingerprint each.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = busy == null, onClick = {
                val act = ctx as FragmentActivity
                val ids = pending.toList(); var done = 0
                fun next() {
                    if (done >= ids.size) { message = "All card numbers can now go into backups."; version++; return }
                    val id = ids[done]
                    Reveal.openFor(act, id, "Add to backups", "${done + 1} of ${ids.size}") { number, err ->
                        if (number == null) { message = err ?: "Stopped at ${done + 1} of ${ids.size}."; version++; return@openFor }
                        app.scope.launch(Dispatchers.IO) {
                            app.backupKeys.reseal(id, number)
                            withContext(Dispatchers.Main) { done++; next() }
                        }
                    }
                }
                next()
            }) { Text("Add them now") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = busy == null, onClick = {
                Reveal.confirm(ctx as FragmentActivity, "Back up ERA?", "The file goes to Download/ERA") { dialog = "backup" }
            }) { Text("Back up now") }
            TextButton(enabled = busy == null, onClick = { dialog = "change" }) { Text("Change passphrase") }
        }
        TextButton(enabled = busy == null, onClick = { dialog = "new" }) { Text("Forgot it? Start a new backup key") }
    }
    RestoreButton(enabled = busy == null) { message = it; version++ }
    history.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }

    when (dialog) {
        "set" -> PassphraseDialog("Set a backup passphrase", "At least 12 characters. Write it down somewhere safe: without it a backup can't be opened.",
            twice = true, onCancel = { dialog = null }) { p ->
            dialog = null; run { Backup.progress.value = "Setting up the backup key…"; try { app.backupKeys.create(p) } finally { p.fill('\u0000'); Backup.progress.value = null }
                "Backup key set. New card numbers now go into backups." }
        }
        "backup" -> PassphraseDialog("Your backup passphrase", null, twice = false, onCancel = { dialog = null }) { p ->
            dialog = null; run { val m = Backup.make(app, p)
                "Saved ${m.name} (%.1f MB) in Download/ERA.".format(m.bytes / 1_048_576.0) +
                    (if (m.withoutNumbers > 0) " ${m.withoutNumbers} card numbers were left out (masked only)." else "") +
                    " On your laptop, run scripts/backup.ps1 to copy it off the phone." }
        }
        "change" -> PassphraseDialog("Change the backup passphrase", "Type the current one, then the new one twice.", twice = true, askOld = true,
            onCancel = { dialog = null }) { p ->
            dialog = null; run { val (old, new) = String(p).split('\u0000', limit = 2).map { it.toCharArray() }; p.fill('\u0000')
                try { app.backupKeys.changePassphrase(old, new) } catch (e: app.era.store.BackupFile.WrongPassphrase) { throw Backup.Failed("That isn't the current passphrase.") }
                finally { old.fill('\u0000'); new.fill('\u0000') }
                "Passphrase changed. Older backup files still open with the passphrase they were made with." }
        }
        "new" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text("Start a new backup key?") },
            text = { Text("Backups you already made still need the old passphrase. After this, card numbers need their one-time fingerprint again before they go into backups.") },
            confirmButton = { TextButton(onClick = { dialog = null; run { app.backupKeys.startOver(); "The old backup key is gone. Set a new passphrase." } }) { Text("Start over") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } })
    }
}

/** Picks a backup file, shows when it was made, asks for its passphrase and restores it. Used in You and in setup. */
@Composable
fun RestoreButton(enabled: Boolean = true, label: String = "Restore from a backup", onResult: (String) -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    var file by remember { mutableStateOf<Pair<Uri, Backup.About>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        app.scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { Backup.about(app, uri) } }
            withContext(Dispatchers.Main) { r.onSuccess { file = uri to it }.onFailure { onResult(it.message ?: "Couldn't open that file.") } }
        }
    }
    OutlinedButton(enabled = enabled, onClick = { pick.launch(arrayOf("application/octet-stream", "*/*")) }) { Text(label) }
    file?.let { (uri, about) ->
        val made = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(about.created))
        PassphraseDialog("Restore the backup from $made?", "This replaces everything in ERA on this phone. Type the passphrase this backup was made with.",
            twice = false, onCancel = { file = null }) { p ->
            file = null
            app.scope.launch {
                val m = runCatching { withContext(Dispatchers.IO) { Backup.restore(app, uri, p) } }.fold({ r ->
                    "Restored ${r.rows} rows and ${r.numbers} card numbers." +
                        (if (r.numbersMissing > 0) " ${r.numbersMissing} numbers weren't in the backup: those cards show masked numbers only." else "") +
                        (if (r.reminders > 0) " ${r.reminders} reminders set again." else "") +
                        " Check your choices in the Consent centre."
                }, { it.message ?: it.javaClass.simpleName })
                withContext(Dispatchers.Main) { onResult(m) }
            }
        }
    }
}

/** Two fields when [twice] (new passphrase), plus the current one when [askOld]; the result is old\u0000new for a change. */
@Composable
private fun PassphraseDialog(title: String, note: String?, twice: Boolean, askOld: Boolean = false, onCancel: () -> Unit, onOk: (CharArray) -> Unit) {
    var old by remember { mutableStateOf("") }
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val weak = if (twice) BackupCrypto.weakness(a.toCharArray()) else null
    val ok = a.isNotEmpty() && (!twice || (weak == null && a == b)) && (!askOld || old.isNotEmpty())
    fun clear() { old = ""; a = ""; b = "" }
    @Composable fun Field(v: String, label: String, set: (String) -> Unit) = OutlinedTextField(v, { set(it.take(256)) }, singleLine = true, label = { Text(label) },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
    AlertDialog(onDismissRequest = { clear(); onCancel() }, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (askOld) Field(old, "Current passphrase") { old = it }
                Field(a, if (twice) "New passphrase" else "Passphrase") { a = it }
                if (twice) {
                    Field(b, "Type it again") { b = it }
                    val why = when { a.isEmpty() -> null; weak != null -> weak; b.isNotEmpty() && a != b -> "The two don't match."; else -> null }
                    why?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(show, { show = it }); Text("Show", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = {
            val out = if (askOld) (old + '\u0000' + a).toCharArray() else a.toCharArray(); clear(); onOk(out)
        }) { Text("OK") } },
        dismissButton = { TextButton(onClick = { clear(); onCancel() }) { Text("Cancel") } })
}
