package app.era.android

import androidx.compose.foundation.layout.Arrangement
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.era.consent.Notice
import app.era.consent.Purpose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

enum class Tab(val label: String, val icon: ImageVector) {
    FOR_YOU("For You", EraIcons.Home), ASK("Ask", EraIcons.Ask), WALLET("Wallet", EraIcons.Wallet),
    TREES("Trees", EraIcons.Trees), TASKS("Tasks", EraIcons.Tasks)
}

/** Bottom bar For You · Ask · Wallet · Trees · Tasks; You behind the profile button (PLAN.md §12, R6.12). Look: docs/DESIGN-SYSTEM.md. */
@Composable
fun Home(onSecure: (Boolean) -> Unit, startTab: Tab = Tab.FOR_YOU) {
    var tab by remember { mutableStateOf(startTab) }
    var you by remember { mutableStateOf(false) }
    LaunchedEffect(tab, you) { onSecure(!you && (tab == Tab.WALLET || tab == Tab.ASK || tab == Tab.TASKS)) }   // card details, approval cards
    LaunchedEffect(Nav.tab) { Nav.tab?.let { tab = it; you = false; Nav.tab = null } }
    BackHandler(enabled = you) { you = false }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).statusBarsPadding().then(if (you) Modifier.navigationBarsPadding() else Modifier).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = if (you || tab != Tab.FOR_YOU) Alignment.CenterVertically else Alignment.Top) {
                    if (you) { SquareIcon(EraIcons.Back, "Back") { you = false }; Spacer(Modifier.width(12.dp)) }
                    if (you || tab != Tab.FOR_YOU) Text((if (you) "You" else tab.label).uppercase(), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    else Box(Modifier.weight(1f)) { Greeting(sub = greetingLine()) }
                    if (!you) SquareIcon(EraIcons.User, "You") { you = true }
                }
                if (you) You() else when (tab) {
                    Tab.FOR_YOU -> ForYouScreen()
                    Tab.ASK -> AskScreen(onOpenWallet = { tab = Tab.WALLET })
                    Tab.WALLET -> WalletScreen()
                    Tab.TREES -> TreesScreen()
                    Tab.TASKS -> TasksScreen()
                }
                Spacer(Modifier.height(8.dp))
            }
            if (!you) EraNavBar(Tab.entries, tab, { it.icon }, { it.label }) { tab = it }
        }
    }
}

/** "Good morning" style line under the greeting, by the hour. */
private fun greetingLine(): String = when (java.time.LocalTime.now().hour) {
    in 5..11 -> "good morning · here's what's worth a look"
    in 12..16 -> "good afternoon · here's what's worth a look"
    else -> "good evening · here's what's worth a look"
}

@Composable
private fun You() {
    val app = LocalContext.current.era
    YourProfile()
    AppearanceSection()
    SectionLabel("Consent centre")
    PurposeSwitches(app, Notice.Lang.EN)
    SectionLabel("Tap to scan")
    ScanSettings()
    SectionLabel("Files and photos")
    FilesSettings()
    SectionLabel("Sources")
    SourcesSettings()
    SeenLogSection()
    SectionLabel("Health")
    HealthSection()
    ConsentLog(app)
    YourData()
    BackupSection()
    Checks()
}

/** Light, dark, or the phone's setting (DESIGN-SYSTEM.md · Light and dark). */
@Composable
private fun AppearanceSection() {
    val ctx = LocalContext.current
    SectionLabel("Appearance")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Appearance.SYSTEM to "Phone", Appearance.LIGHT to "Light", Appearance.DARK to "Dark").forEach { (m, label) ->
            if ((Appearance.mode ?: Appearance.SYSTEM) == m) Button(onClick = {}) { Text(label) }
            else OutlinedButton(onClick = { Appearance.set(ctx, m) }) { Text(label) }
        }
    }
}

/** Self-checks M1 needs on the real phone: FTS5 in SQLCipher, the :ml process, models pushed over USB. */
@Composable
private fun Checks() {
    val app = LocalContext.current.era
    val fts by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { app.db.fts5Works() } }
    val ml by produceState("asking…") { value = runCatching { withContext(Dispatchers.IO) { app.ml.get().status() } }.getOrElse { "not reachable: ${it.javaClass.simpleName}" } }
    Text("Checks", style = MaterialTheme.typography.titleMedium)
    Text("Encrypted database: open · full-text search (FTS5): ${when (fts) { null -> "checking"; true -> "works"; false -> "MISSING" }}", style = MaterialTheme.typography.bodySmall)
    Text("ML process: $ml", style = MaterialTheme.typography.bodySmall)
    Text("Models pinned in models.lock.json: ${app.pinned.size}" +
        app.lastInbox.joinToString("") { "\n${it.file}: ${it.outcome}" }, style = MaterialTheme.typography.bodySmall)
    Text("ERA ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Coming(title: String, what: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(what)
}
