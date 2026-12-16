package app.era.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.era.consent.Notice

/**
 * Setup steps 1–2 (PLAN.md §12): the plain notice in English or Hindi, 18+ confirmation, then a switch per
 * purpose. Every switch starts off; nothing runs before its switch is on. Permissions, imports and models come later.
 */
@Composable
fun Setup(onDone: () -> Unit) {
    val app = LocalContext.current.era
    var lang by remember { mutableStateOf(Notice.Lang.EN) }
    var adult by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf(0) }
    var restored by remember { mutableStateOf<String?>(null) }
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Greeting(if (lang == Notice.Lang.EN) "WELCOME" else "स्वागत", if (step == 0) "TO ERA" else "SETUP",
            sub = if (lang == Notice.Lang.EN) "your personal AI · everything stays on this phone" else "सब कुछ इसी फ़ोन पर रहता है")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = lang == Notice.Lang.EN, onClick = { lang = Notice.Lang.EN }, label = { Text("English") })
            FilterChip(selected = lang == Notice.Lang.HI, onClick = { lang = Notice.Lang.HI }, label = { Text("हिन्दी") })
        }
        if (step == 0) {
            SectionLabel(if (lang == Notice.Lang.EN) "Before you start" else "शुरू करने से पहले")
            Text(Notice.intro.getValue(lang))
            Text(Notice.grievance.getValue(lang), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = adult, onCheckedChange = { adult = it })
                Text(if (lang == Notice.Lang.EN) "I am 18 or older" else "मेरी आयु 18 वर्ष या उससे अधिक है")
            }
            GoButton(if (lang == Notice.Lang.EN) "Continue" else "आगे बढ़ें", Modifier.fillMaxWidth(), enabled = adult) { step = 1 }
            // a new phone: bring everything back from a backup made on the old one (R7.3)
            RestoreButton(enabled = adult, label = if (lang == Notice.Lang.EN) "Restore from a backup" else "बैकअप से वापस लाएँ") { msg ->
                restored = msg
                if (app.setupDone) onDone()
            }
            restored?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        } else {
            SectionLabel(if (lang == Notice.Lang.EN) "What may ERA do?" else "ERA क्या कर सकता है?")
            Text(if (lang == Notice.Lang.EN) "Everything starts off. Turn on only what you want; you can change this any time in You → Consent centre."
                 else "सब कुछ बंद से शुरू होता है। केवल वही चालू करें जो आप चाहते हैं; आप इसे कभी भी You → Consent centre में बदल सकते हैं।")
            PurposeSwitches(app, lang)
            GoButton(if (lang == Notice.Lang.EN) "Finish" else "पूरा करें", Modifier.fillMaxWidth(), onClick = onDone)
        }
    }
}
