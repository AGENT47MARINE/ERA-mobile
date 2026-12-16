package app.era.android

import app.era.tasks.Goal
import android.Manifest
import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import app.era.consent.Purpose
import app.era.wallet.CardTypes
import app.era.wallet.CardView
import app.era.wallet.RuleReader
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** The Wallet tab (PLAN.md §12): your documents (the vault) and your context (layer 2). */
@Composable
fun WalletScreen() {
    val app = LocalContext.current.era
    if (!app.consent.granted(Purpose.CONTEXT_WALLET)) { Text("The Context Wallet is off. Turn it on in You → Consent centre."); return }
    var page by remember { mutableIntStateOf(0) }
    TabRow(selectedTabIndex = page) {
        Tab(page == 0, { page = 0 }, text = { Text("Documents") })
        Tab(page == 1, { page = 1 }, text = { Text("Your context") })
    }
    if (page == 1) YourContextScreen() else Documents()
}

/** Coming up, Add, cards by section, and cards you removed. */
@Composable
private fun Documents() {
    val ctx = LocalContext.current
    val app = ctx.era
    if (!app.consent.granted(Purpose.VAULT)) { Text("The vault is off. Turn it on in You → Consent centre to add documents."); return }

    var version by remember { mutableIntStateOf(0) }
    val jobs by VaultIntake.jobs.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var showRemoved by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf<VaultIntake.Job?>(null) }
    val today = LocalDate.now()
    val cards by produceState(emptyList<CardView>(), version, jobs) { value = withContext(Dispatchers.IO) { app.vault.cards(includeRejected = true) } }
    val live = cards.filter { it.status != "rejected" }

    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) return
        VaultIntake.addAll(ctx, uris)
        // the scanner's own PDF sits in the app's cache: once copied for reading, it goes
        uris.filter { it.scheme == "file" }.forEach { u -> File(u.path!!).takeIf { it.canonicalPath.startsWith(ctx.cacheDir.canonicalPath) }?.delete() }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { take(it.take(10)) }
    val scan = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pdf?.uri?.let { take(listOf(it)) }
    }

    Text("Add a document", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            val opts = GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(false).setPageLimit(10)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF).setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
            GmsDocumentScanning.getClient(opts).getStartScanIntent(ctx as Activity)
                .addOnSuccessListener { scan.launch(IntentSenderRequest.Builder(it).build()) }
                .addOnFailureListener { message = "The camera scanner isn't available (it needs Google Play services). Pick a photo or PDF instead." }
        }) { Text("Scan") }
        OutlinedButton(onClick = { pick.launch(arrayOf("application/pdf", "image/*")) }) { Text("Pick a file") }
    }
    Text("Or share a PDF or photo to “Add to ERA Wallet”. ERA reads it on this phone and keeps only the card.", style = MaterialTheme.typography.bodySmall)
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (jobs.isNotEmpty()) {
        jobs.forEach { j ->
            Row(Modifier.fillMaxWidth().clickable(enabled = j.cardId != null) { open = j.cardId }, verticalAlignment = Alignment.CenterVertically) {
                Text(j.name, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                Text(j.state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (j.locked) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { unlocking = j }) { Text("Type password") }
                TextButton(onClick = { VaultIntake.skip(j.id) }) { Text("Skip") }
            }
        }
        if (jobs.none { it.state == "Reading…" }) TextButton(onClick = { VaultIntake.clearFinished() }) { Text("Clear") }
    }

    val soon = live.mapNotNull { c -> c.keyDate()?.second?.let { c to it } }
        .filter { (_, d) -> !d.isBefore(today) && !d.isAfter(today.plusDays(60)) }.sortedBy { it.second }.take(6).map { it.first }
    if (soon.isNotEmpty()) {
        Text("Coming up", style = MaterialTheme.typography.titleMedium)
        soon.forEach { c -> CardRow(c, today) { open = c.id } }
    }

    unlocking?.let { j -> PasswordDialog(j, onDone = { unlocking = null }) }
    if (live.isEmpty() && jobs.isEmpty()) Text("No cards yet. Scan an ID card, an insurance policy or a bill to start.")
    for ((section, label) in CardTypes.SECTIONS) {
        val inSection = live.filter { it.section == section }
        if (inSection.isEmpty()) continue
        Text(label, style = MaterialTheme.typography.titleMedium)
        inSection.forEach { c -> CardRow(c, today) { open = c.id } }
    }
    val removed = cards.filter { it.status == "rejected" }
    if (removed.isNotEmpty()) {
        TextButton(onClick = { showRemoved = !showRemoved }) { Text("Cards you removed (${removed.size})") }
        if (showRemoved) removed.forEach { c -> CardRow(c, today) { open = c.id } }
    }
    Text("How cards are checked: every field must be written in the document, ID numbers must be well formed " +
        "(Aadhaar's check digit, the PAN pattern), and a date of birth is never taken as an issue or expiry date. " +
        "Until the on-phone reading model has passed its tests, every card is marked Check until you confirm it.",
        style = MaterialTheme.typography.bodySmall)

    open?.let { id -> CardDetail(id, onClose = { open = null; version++ }) }
}

@Composable
private fun CardRow(c: CardView, today: LocalDate, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                StatusTag(c.status)
            }
            listOfNotNull(c.issuer, c.holder).takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall) }
            c.numberMasked?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
            CardView.face(c, today)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

@Composable
private fun StatusTag(status: String) {
    val (label, color) = when (status) {
        "review" -> "Check" to MaterialTheme.colorScheme.tertiary
        "accepted" -> "Confirmed" to MaterialTheme.colorScheme.primary
        "rejected" -> "Removed" to MaterialTheme.colorScheme.error
        else -> return
    }
    Text(label, color = color, style = MaterialTheme.typography.labelMedium)
}

private val FIELD_LABELS = linkedMapOf("holder" to "Holder", "issuer" to "Issued by", "number" to "Number", "issue_date" to "Issued",
    "expiry_date" to "Expires", "due_date" to "Due", "amount" to "Amount")

/** One card: each field with the words it was read from, Show (fingerprint, 30 s), Right / Wrong / Undo, Remind me, Delete. */
@Composable
fun CardDetail(id: Long, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.era
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val card by produceState<CardView?>(null, version) { value = withContext(Dispatchers.IO) { app.vault.card(id) } }
    var shown by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val reminderSet by produceState(false, version) { value = withContext(Dispatchers.IO) { Reminders.isSet(ctx, id) } }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) card?.let { c -> Reminders.set(ctx, c)?.let { note = "I'll remind you on ${CardView.show(it.toString())}."; version++ } }
        else note = "Reminders need notifications. Allow them in Android settings → Apps → ERA."
    }
    LaunchedEffect(shown) { if (shown != null) { delay(30_000); shown = null } }   // a full number stays 30 seconds

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val c = card ?: return@Surface
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(CardTypes.label(c.type), style = MaterialTheme.typography.bodySmall)
                    StatusTag(c.status)
                }
                if (c.status == "review") Text(
                    if (c.filler == RuleReader.NAME) "Read by ERA's rules, without a model. Check each field against your document, then mark it Right or Wrong."
                    else "Some fields were read with low confidence. Check them, then mark the card Right or Wrong.",
                    style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                for ((f, label) in FIELD_LABELS) {
                    val value = when (f) {
                        "holder" -> c.holder; "issuer" -> c.issuer; "number" -> shown ?: c.numberMasked; "amount" -> c.amount
                        "issue_date" -> CardView.show(c.issueDate); "expiry_date" -> CardView.show(c.expiryDate); else -> CardView.show(c.dueDate)
                    } ?: continue
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            if (f in c.check && c.status == "review") Text("Check", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(value, style = MaterialTheme.typography.bodyLarge, fontFamily = if (f == "number") FontFamily.Monospace else null)
                        c.evidence[f]?.let { Text("Read from: “$it”", style = MaterialTheme.typography.bodySmall) }
                        if (f == "number") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (shown == null) TextButton(onClick = {
                                Reveal.number(ctx as FragmentActivity, c.id, c.title) { v, err -> shown = v; note = err }
                            }) { Text("Show") } else Text("Hidden again in 30 seconds", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (c.sources.isNotEmpty()) Text("From: ${c.sources.joinToString()}", style = MaterialTheme.typography.bodySmall)
                c.placeholder?.let { Text("Tasks and models see this number only as $it.", style = MaterialTheme.typography.bodySmall) }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (c.status != "accepted") Button(onClick = { scope.launch(Dispatchers.IO) { app.vault.label(c.id, "accepted"); version++ } }) { Text("Right") }
                    if (c.status != "rejected") OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { app.vault.label(c.id, "rejected"); Reminders.cancel(ctx, c.id); version++ } }) { Text("Wrong, remove it") }
                    if (c.status == "accepted" || c.status == "rejected") TextButton(onClick = { scope.launch(Dispatchers.IO) { app.vault.undo(c.id); version++ } }) {
                        Text(if (c.status == "rejected") "Put back" else "Undo")
                    }
                }
                if (c.keyDate() != null && c.status != "rejected") {
                    if (reminderSet) AssistChip(onClick = { Reminders.cancel(ctx, c.id); version++; note = "Reminder removed." }, label = { Text("Reminder set · remove") })
                    else OutlinedButton(onClick = {
                        if (Reminders.canNotify(ctx)) Reminders.set(ctx, c)?.let { note = "I'll remind you on ${CardView.show(it.toString())}."; version++ }
                        else notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text("Remind me 30 days before") }
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (c.keyDate() != null) OutlinedButton(onClick = {
                    val verb = if (c.type in setOf("subscription", "loan")) "Pay" else "Renew"
                    Nav.task(Goal("$verb ${c.title.replaceFirstChar { it.lowercase() }} before it's due", cardId = c.id)); onClose()
                }) { Text(if (c.type in setOf("subscription", "loan")) "Make a task to pay it" else "Make a task to renew it") }
                TextButton(onClick = { confirmDelete = true }) { Text("Delete this card", color = MaterialTheme.colorScheme.error) }
            }
            if (confirmDelete) AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("Delete ${c.title}?") },
                text = { Text("The card and its sealed number are deleted from this phone. This can't be undone. Your original document is not touched.") },
                confirmButton = { TextButton(onClick = { app.vault.delete(c.id); Reminders.cancel(ctx, c.id); confirmDelete = false; onClose() }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep it") } })
        }
    }
}


/** The password of a locked PDF (R7.1): used once to open this file, never stored or shown again. */
@Composable
private fun PasswordDialog(job: VaultIntake.Job, onDone: () -> Unit) {
    val ctx = LocalContext.current
    var pw by remember(job.id) { mutableStateOf("") }
    var show by remember(job.id) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { pw = ""; onDone() },
        title = { Text("This PDF is locked") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${job.name}: type its password. ERA uses it only to read this file, then forgets it.", style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.OutlinedTextField(pw, { pw = it.take(128) }, singleLine = true, label = { Text("Password") },
                    visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None
                        else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(show, { show = it }); Text("Show password", style = MaterialTheme.typography.bodySmall)
                }
                Text(VaultIntake.PASSWORD_HINT, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = pw.isNotEmpty(), onClick = {
            VaultIntake.unlock(ctx, job.id, pw.toCharArray()); pw = ""; onDone()
        }) { Text("Open") } },
        dismissButton = { TextButton(onClick = { pw = ""; onDone() }) { Text("Cancel") } })
}
