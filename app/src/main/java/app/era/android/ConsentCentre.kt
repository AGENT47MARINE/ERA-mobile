package app.era.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.era.consent.Notice
import app.era.consent.Purpose
import java.text.DateFormat
import java.util.Date

/** One card per purpose: what it collects, why, how long it's kept, and its switch (PLAN.md §8D). */
@Composable
fun PurposeSwitches(app: EraApp, lang: Notice.Lang) {
    var on by remember { mutableStateOf(app.consent.granted()) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmOff by remember { mutableStateOf<Purpose?>(null) }
    // Scan sound needs Android's microphone permission for playback capture (the microphone itself is never recorded)
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { val missing = app.consent.grant(Purpose.SCAN_SOUND); message = if (missing.isEmpty()) null else "Turn on ${missing.joinToString { Notice.item(it, lang).title }} first." }
        else message = "Scan sound stays off: Android's microphone permission is needed to record an app's sound."
        on = app.consent.granted()
    }
    for (group in Purpose.Group.entries) {
        Text((if (group == Purpose.Group.HELPING) (if (lang == Notice.Lang.EN) "Helping you" else "आपकी मदद")
             else (if (lang == Notice.Lang.EN) "Learning from what you do" else "आपकी गतिविधि से सीखना")).uppercase(),
            style = MaterialTheme.typography.labelMedium, color = Era.Pink)
        for (p in Purpose.entries.filter { it.group == group }) {
            val n = Notice.item(p, lang)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(n.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Switch(checked = p in on, onCheckedChange = { want ->
                            if (want && p == Purpose.SCAN_SOUND && app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                askMic.launch(Manifest.permission.RECORD_AUDIO)
                            } else if (want) {
                                val missing = app.consent.grant(p)
                                if (missing.isEmpty() && p == Purpose.AUTOMATIONS) AutomationEngine.schedule(app)
                                if (missing.isEmpty() && p == Purpose.READ_LINKS) PageReader.soon(app)
                                if (missing.isEmpty() && (p == Purpose.FILES || p == Purpose.PHOTOS)) PhoneFiles.soon(app)
                                if (missing.isEmpty() && p == Purpose.SCAN && !ScanService.enabled(app))
                                    message = "One more step: switch on “ERA scan” under You → Tap to scan."
                                if (missing.isNotEmpty() || p != Purpose.SCAN || ScanService.enabled(app)) message = if (missing.isEmpty()) null else "Turn on ${missing.joinToString { Notice.item(it, lang).title }} first."
                                on = app.consent.granted()
                            } else confirmOff = p
                        })
                    }
                    Text(n.collects, style = MaterialTheme.typography.bodySmall)
                    Text("Why: ${n.why}", style = MaterialTheme.typography.bodySmall)
                    Text("Kept: ${n.kept}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    confirmOff?.let { p ->
        val also = Purpose.dependents(p).filter { it in on }
        AlertDialog(
            onDismissRequest = { confirmOff = null },
            title = { Text("Turn off ${Notice.item(p, lang).title}?") },
            text = { Text("This deletes its data from this phone now and can't be undone." +
                (if (also.isEmpty()) "" else " It also turns off: ${also.joinToString { Notice.item(it, lang).title }}, and deletes their data.")) },
            confirmButton = { TextButton(onClick = {
                app.consent.withdraw(p, erase = true) { q -> beforeErase(app, q) }
                runCatching { app.media.sweep() }          // files of erased frames and sound (their keys went with the rows)
                on = app.consent.granted(); confirmOff = null
            }) { Text("Turn off and delete") } },
            dismissButton = { TextButton(onClick = { confirmOff = null }) { Text("Keep it on") } },
        )
    }
}

/** The consent log, newest first, and whether its hash chain is intact. */
@Composable
fun ConsentLog(app: EraApp) {
    val rows = remember { app.consent.log().asReversed() }
    val broken = remember { app.consent.verify() }
    Text("Consent log", style = MaterialTheme.typography.titleMedium)
    Text(if (broken < 0) "Intact: no entry has been changed or removed." else "Changed: entry ${broken + 1} no longer matches its seal.",
        color = if (broken < 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    if (rows.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
    rows.take(50).forEach { r ->
        val title = Purpose.of(r.purpose)?.let { Notice.item(it, Notice.Lang.EN).title } ?: r.purpose
        val verb = mapOf("grant" to "turned on", "withdraw" to "turned off", "erase" to "turned off and deleted")[r.action] ?: r.action
        Text("${fmt.format(Date(r.ts))} · $title $verb · notice v${r.noticeVersion}", style = MaterialTheme.typography.bodySmall)
    }
}

/** What must happen on the phone before a purpose's data is erased: keys destroyed, scheduled work cancelled. */
fun beforeErase(app: EraApp, q: Purpose) {
    if (q == Purpose.VAULT) { app.keys.destroyVaultKey(); Reminders.cancelAll(app) }
    if (q == Purpose.TASKS) TaskEngine.cancelAll(app)
    if (q == Purpose.FEED || q == Purpose.SAVES) BrainEngine.withdrawn(app, q)
    if (q == Purpose.AUTOMATIONS) AutomationEngine.cancelAll(app)
    if (q == Purpose.SCREENSHOTS) Screenshots.clearFolder(app)
    if (q == Purpose.SCAN) { ScanSession.pending = null; ScanService.instance?.disableSelf() }
    if (q == Purpose.FILES) PhoneFiles.folders(app).forEach { f ->
        runCatching { app.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(f), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
}
