package app.era.android

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import app.era.brain.Pauses
import app.era.brain.SeenLog
import app.era.consent.Notice
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The one-line state of a watching source on You → Sources. */
object SourceStatus {
    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    fun line(consented: Boolean, missing: String?, pausedUntil: Long?, zone: ZoneId): String = when {
        !consented -> "Off"
        missing != null -> "Needs ${missing}"
        pausedUntil == Long.MAX_VALUE -> "Paused"
        pausedUntil != null -> "Paused until ${HM.format(Instant.ofEpochMilli(pausedUntil).atZone(zone))}"
        else -> "On"
    }
}

/** You → Sources (PLAN §8F, M4A): each cheap source with its state, the Android access it needs, and a pause switch. */
@Composable
fun SourcesSettings() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val sql = remember { EraSql(app.db) }
    val now = remember(tick) { System.currentTimeMillis() }
    val zone = ZoneId.systemDefault()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { Screenshots.setFolder(app, it); tick++ }
    }
    val pickExport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "export.zip"
        message = "Reading $name…"
        scope.launch {
            val r = runCatching { Imports.fromUri(app, uri, name) }.getOrNull()
            message = when {
                r == null -> "Couldn't read that file."
                r.read == 0 -> "Nothing ERA knows was in it. Pick the Instagram or Takeout .zip, or its saved_posts.json, liked_posts.json or BrowserHistory.json."
                else -> "Imported ${r.stored} of ${r.read} items." + if (r.skippedLarge > 0) " ${r.skippedLarge} file(s) were too large to read." else ""
            }
            tick++
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StepDownNotice(app, tick)
            for ((source, purpose) in Watch.PURPOSE) {
                val consented = app.consent.granted(purpose)
                val missing = when (source) {
                    "media", "notification" -> "notification access".takeIf { !Watch.notificationAccess(ctx) }
                    "usage" -> "usage access".takeIf { !UsageWork.hasAccess(ctx) }
                    "ocr" -> "a folder".takeIf { Screenshots.folder(app) == null }
                    else -> null
                }
                val until = remember(tick) { Pauses.until(sql, source, now) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(Notice.item(purpose, Notice.Lang.EN).title, style = MaterialTheme.typography.titleSmall)
                        Text(SourceStatus.line(consented, missing, until, zone), style = MaterialTheme.typography.bodySmall)
                    }
                    if (consented && source != "import") Switch(checked = until == null, onCheckedChange = { on ->
                        if (on) Pauses.resume(sql, source) else Pauses.pause(sql, source, null); tick++
                    })
                }
                if (consented && missing != null) TextButton(onClick = {
                    when (source) {
                        "media", "notification" -> ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "usage" -> ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        "ocr" -> pickFolder.launch(null)
                    }
                }) { Text(if (source == "ocr") "Pick the screenshots folder" else "Open Android's ${missing}") }
                if (consented && source == "import") TextButton(onClick = { pickExport.launch(arrayOf("application/zip", "application/json", "application/octet-stream")) }) {
                    Text("Import an Instagram or Takeout file")
                }
                if (consented && source == "ocr" && missing == null) TextButton(onClick = { Screenshots.clearFolder(app); tick++ }) { Text("Stop reading this folder") }
            }
            val allUntil = remember(tick) { Pauses.until(sql, Pauses.ALL, now) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (allUntil == null) Button(onClick = { Pauses.pause(sql, Pauses.ALL, System.currentTimeMillis() + 3_600_000); tick++ }) { Text("Pause all for 1 h") }
                else Button(onClick = { Pauses.resume(sql, Pauses.ALL); tick++ }) { Text("Resume watching") }
                TextButton(onClick = { tick++ }) { Text("Check again") }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun StepDownNotice(app: EraApp, tick: Int) {
    val note = remember(tick) { Load.stepDownNote(app) } ?: return
    Text(note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/** You → What ERA saw (PLAN §8F): every record of a day, why it counted, and Delete. Opens after a fingerprint. */
@Composable
fun SeenLogSection() {
    val ctx = LocalContext.current
    val app = ctx.era
    var open by remember { mutableStateOf(false) }
    if (!open) {
        Button(onClick = { (ctx as? FragmentActivity)?.let { Reveal.confirm(it, "Open what ERA saw?", "Your Seen log") { open = true } } }) { Text("What ERA saw") }
        return
    }
    val zone = ZoneId.systemDefault()
    var day by remember { mutableStateOf(LocalDate.now()) }
    var tick by remember { mutableIntStateOf(0) }
    val sql = remember { EraSql(app.db) }
    var rows by remember { mutableStateOf<List<SeenLog.Row>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(day, tick) {
        rows = withContext(Dispatchers.IO) {
            SeenLog.day(sql, day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        }
    }
    val hm = DateTimeFormatter.ofPattern("HH:mm")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { day = day.minusDays(1) }) { Text("‹") }
                Text(if (day == LocalDate.now()) "Today" else day.toString(), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (day < LocalDate.now()) TextButton(onClick = { day = day.plusDays(1) }) { Text("›") }
                TextButton(onClick = { open = false }) { Text("Close") }
            }
            if (rows.isEmpty()) Text("Nothing from the watching sources on this day.", style = MaterialTheme.typography.bodySmall)
            rows.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${hm.format(Instant.ofEpochMilli(r.ts).atZone(zone))} · ${ScanText.appName(ScanText.appOf(r.app)).ifBlank { r.app }}",
                            style = MaterialTheme.typography.labelSmall)
                        Text(r.title ?: r.app, style = MaterialTheme.typography.bodyMedium)
                        Text(r.why, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { SeenLog.forget(sql, r.itemId, r.eventId); tick++ }) { Text("Delete") }
                }
            }
        }
    }
}
