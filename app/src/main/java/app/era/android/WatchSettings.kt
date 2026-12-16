package app.era.android

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import app.era.consent.Purpose
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** You → Tap to scan (R10.1–R10.3): the switch in Android's settings, and the apps the bubble shows in. */
@Composable
fun ScanSettings() {
    val ctx = LocalContext.current
    val app = ctx.era
    var tick by remember { mutableIntStateOf(0) }
    if (!app.consent.granted(Purpose.SCAN)) {
        Text("Off. Turn on “Tap to scan” in the consent centre above to get the ERA bubble.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val on = remember(tick) { ScanService.enabled(ctx) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (on) "The ERA bubble shows in the apps below. Tap it while a reel or post is on screen; tap again to stop early."
                 else "One more step: switch on “ERA scan” in Android's accessibility settings. ERA can't do this for you.",
                style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                    Text(if (on) "Accessibility settings" else "Open accessibility settings")
                }
                TextButton(onClick = { tick++ }) { Text("Check again") }
            }
            Text("Show the bubble in", style = MaterialTheme.typography.titleSmall)
            var chosen by remember { mutableStateOf(ScanService.apps(ctx)) }
            ScanText.DEFAULT_APPS.keys.forEach { pkg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(pkg in chosen, { want ->
                        chosen = if (want) chosen + pkg else chosen - pkg
                        ScanService.setApps(ctx, chosen)
                    })
                    Text(ScanText.appName(ScanText.appOf(pkg)))
                }
            }
            Text("Banking, payment and password apps can't be added. Screens an app marks as secure are never captured.",
                style = MaterialTheme.typography.bodySmall)
            Text(if (app.consent.granted(Purpose.SCAN_SOUND)) "Long-press the bubble to scan with the reel's sound (Android asks each time)."
                 else "Turn on “Scan sound” in the consent centre to long-press the bubble and include what is said.", style = MaterialTheme.typography.bodySmall)
            val reels = remember(tick) {
                val day = java.time.LocalDate.now().toEpochDay()
                fun v(key: String) = runCatching { (EraSql(app.db).one("SELECT SUM(value) AS v FROM health WHERE key = ? AND day >= ?", key, day - 1)?.get("v") as Number?)?.toInt() }.getOrNull() ?: 0
                ScanText.reelLine(v("reel.read"), v("reel.expired") + v("reel.no_model"))
            }
            Text(reels, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** You → Files and photos (R10.5): folders you picked, photo access, and how far reading has got. */
@Composable
fun FilesSettings() {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val files = app.consent.granted(Purpose.FILES)
    val photos = app.consent.granted(Purpose.PHOTOS)
    if (!files && !photos) {
        Text("Off. Turn on “Files” or “Photos” in the consent centre above so Ask can find them.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch { withContext(Dispatchers.IO) { PhoneFiles.addFolder(app, uri) }; tick++ }
    }
    val askPhotos = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++; PhoneFiles.soon(app) }
    val state by produceState(Triple(emptyList<String>(), emptyMap<String, Map<String, Int>>(), emptyList<Pair<String, String>>()), tick) {
        value = withContext(Dispatchers.IO) { val i = PhoneFiles.index(app); Triple(PhoneFiles.folders(app), i.counts(), i.sensitiveFiles()) }
    }
    val (folders, counts, sensitive) = state
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (photos) {
                val access = remember(tick) { PhoneFiles.photoAccess(ctx) }
                Text("Photos: " + when (access) { "all" -> "all photos"; "some" -> "only the photos you allowed"; else -> "not allowed yet" },
                    style = MaterialTheme.typography.titleSmall)
                OutlinedButton(onClick = { askPhotos.launch(PhoneFiles.PHOTO_PERMISSIONS) }) { Text(if (access == "none") "Allow photos" else "Change which photos") }
            }
            if (files) {
                Text("Folders", style = MaterialTheme.typography.titleSmall)
                if (folders.isEmpty()) Text("None yet. Pick a folder such as Documents or Download.", style = MaterialTheme.typography.bodySmall)
                folders.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(PhoneFiles.label(f), Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { PhoneFiles.removeFolder(app, f) }; tick++ } }) { Text("Remove") }
                    }
                }
                OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Add a folder") }
            }
            counts.forEach { (kind, by) ->
                val total = by.values.sum(); val done = (by["done"] ?: 0) + (by["sensitive"] ?: 0)
                Text("${if (kind == "photo") "Photos" else "Documents"}: $done of $total read" +
                    (by["sensitive"]?.let { " · $it kept out (ID or bank numbers)" } ?: "") + (by["failed"]?.let { " · $it couldn't be read" } ?: ""),
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("ERA reads up to ${PhoneFiles.PER_NIGHT} files a night while the phone charges. The files stay where they are.",
                style = MaterialTheme.typography.bodySmall)
            if (sensitive.isNotEmpty()) {
                Text("Kept out of search because they hold an ID or bank number. Add them to the Wallet to keep them sealed:",
                    style = MaterialTheme.typography.bodySmall)
                sensitive.take(5).forEach { (uri, name) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), maxLines = 1)
                        TextButton(onClick = {
                            ctx.startActivity(Intent(ctx, WalletShareActivity::class.java).setAction(Intent.ACTION_SEND)
                                .setType(ctx.contentResolver.getType(android.net.Uri.parse(uri)) ?: "image/*")
                                .putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }) { Text("Add to Wallet") }
                    }
                }
            }
        }
    }
}
