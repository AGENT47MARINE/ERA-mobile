package app.era.android

import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.era.consent.Purpose
import app.era.wallet.MediaQueue
import kotlin.concurrent.thread

/**
 * The scan you just made (R10.1–R10.3): what ERA read, and Save or Discard. Nothing is kept until you tap Save.
 * The clipboard is read once, when this sheet has focus, and only an Instagram, YouTube or web link is taken from it.
 */
class ScanSheetActivity : ComponentActivity() {
    private var scan: ScanSession.Pending? = null
    private var link by mutableStateOf("")
    private var clipChecked = false
    private var dropMedia by mutableStateOf(false)
    private val gate = SheetGate()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = ScanSession.pending
        if (p == null || !era.consent.granted(Purpose.SCAN)) { finish(); return }
        scan = p
        link = p.screen.url.orEmpty()
        val result = ScanText.compose(p.screen, p.ocr, null, p.frames)
        var title by mutableStateOf(result.title)
        setContent {
            EraTheme(this) {
                val c = Era.colors
                Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.fillMaxWidth().background(c.bg).eraBackdrop(c).navigationBarsPadding()) {
                        Box(Modifier.fillMaxWidth().height(3.dp).background(Era.sunset))
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("SCANNED", style = MaterialTheme.typography.headlineSmall)
                            SectionLabel("in ${ScanText.appName(p.screen.app)}")
                            p.note?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            val soundSec = if (p.sound != null) p.soundSeconds.toInt() else 0
                            val media = ScanText.mediaLine(p.keep.size, soundSec)
                            Text("${p.screen.lines.size} lines on screen, ${p.ocr.size} more read from ${p.frames} frame${if (p.frames == 1) "" else "s"}. " +
                                (if (media == null) "The pictures are already gone." else "The other pictures are already gone."), style = MaterialTheme.typography.bodySmall)
                            if (media != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (dropMedia) "Nothing will be kept for tonight" else media, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                Text("Drop", style = MaterialTheme.typography.labelMedium)
                                Switch(checked = dropMedia, onCheckedChange = { dropMedia = it })
                            }
                            OutlinedTextField(title, { title = it.take(120) }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(link, { link = it.trim() }, label = { Text("Link (copy it in the app first, or paste)") }, singleLine = true,
                                modifier = Modifier.fillMaxWidth())
                            Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                                Text((p.screen.lines + p.ocr).take(40).joinToString("\n").ifBlank { "No text was found on this screen." },
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { if (gate.discard()) { ScanSession.pending = null; finish() } }) { Text("Discard") }
                                GoButton("Save") { save(title) }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Leaving without Save drops the scan, frames and sound included (they were only in memory). */
    override fun onDestroy() {
        if (scan != null && gate.leave() && ScanSession.pending === scan) ScanSession.pending = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || clipChecked || link.isNotBlank()) return
        clipChecked = true
        val clip = runCatching { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()
        clip?.let { ScanText.linkIn(it, scan?.screen?.app == "chrome") }?.let { link = it }   // anything else on the clipboard is ignored
    }

    private fun save(title: String) {
        val p = scan ?: return finish()
        val url = link.takeIf { it.isNotBlank() }?.let { ScanText.linkIn(it, true) }
        val r = ScanText.compose(p.screen, p.ocr, url, p.frames)
        val app = era
        if (!gate.save()) return
        val keep = if (dropMedia) emptyList() else p.keep
        val sound = if (dropMedia || !app.consent.granted(Purpose.SCAN_SOUND)) null else p.sound
        thread(name = "era-scan") {
            val msg = runCatching {
                val saveId = SaveIntake.scan(app.db, p.screen.app, title.ifBlank { r.title }, r.text, url)
                keep.forEach { app.media.put(saveId, MediaQueue.FRAME, it) }
                sound?.let { app.media.put(saveId, MediaQueue.SOUND, it, p.soundSeconds) }
                ContextRefresh.soon(app); SaveCardWriter.afterSave(app)
                if (url != null && app.consent.granted(Purpose.READ_LINKS)) PageReader.soon(app)
                "Saved to ERA."
            }.getOrElse { "ERA couldn't save this (${it.javaClass.simpleName})." }
            ScanSession.pending = null
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); finish() }
        }
    }
}
