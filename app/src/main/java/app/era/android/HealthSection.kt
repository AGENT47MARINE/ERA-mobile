package app.era.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.era.wallet.EraSql
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** You → Health (R9.11): storage, model minutes, wake-ups, processor time, suggestions per kind; battery by USB script. */
@Composable
fun HealthSection() {
    val app = LocalContext.current.era
    val lines = produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { runCatching { lines(app) }.getOrDefault(listOf("Couldn't read the numbers.")) }
    }.value
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun mb(b: Long) = "%.0f MB".format(b / 1_048_576.0)

private fun lines(app: EraApp): List<String> {
    val sql = EraSql(app.db)
    val day = System.currentTimeMillis() / 86_400_000L
    fun sum(k: String, from: Long) = (sql.one("SELECT SUM(value) AS v FROM health WHERE key = ? AND day >= ?", k, from)?.get("v") as Number?)?.toDouble() ?: 0.0
    fun pair(k: String, fmt: (Double) -> String) = "today ${fmt(sum(k, day))} · 7 days ${fmt(sum(k, day - 6))}"
    val since = (day - 6) * 86_400_000L
    val sugg = sql.rows("""SELECT kind, count(*) AS shown, SUM(CASE WHEN state = 'accepted' THEN 1 ELSE 0 END) AS ok FROM suggestions
        WHERE shown >= ? GROUP BY kind ORDER BY shown DESC""", since)
        .joinToString(", ") { "${it["kind"]} ${(it["ok"] as Number?)?.toInt() ?: 0}/${(it["shown"] as Number).toInt()}" }
    return listOf(
        "Storage: database ${mb(Load.dbBytes(app))} · models ${mb(Load.modelBytes(app))}",
        "Model minutes: " + pair("model.minutes") { "%.0f".format(it) },
        "Wake-ups: " + pair("wake.count") { "%.0f".format(it) },
        "Processor: " + pair("cpu.seconds") { "%.0f s".format(it) },
        "Suggestions accepted/shown (7 days): " + sugg.ifBlank { "none yet" },
        "Battery share: Android doesn't let an app read its own. Measure it over USB with scripts/battery.ps1.",
    )
}
