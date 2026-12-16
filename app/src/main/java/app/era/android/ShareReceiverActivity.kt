package app.era.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import app.era.consent.Purpose
import kotlin.concurrent.thread

/** Receives "Share → Save to ERA". Saves only when setup is done and the Saves purpose is switched on. */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val subject = intent?.getStringExtra(Intent.EXTRA_SUBJECT)
        if (text == null) { finish(); return }
        val app = era
        if (!app.setupDone) { toast("Open ERA once to finish setup first."); finish(); return }
        thread(name = "era-share") {
            val msg = runCatching {
                if (!app.consent.granted(Purpose.SAVES)) "Saves is switched off. Turn it on in ERA → You → Consent centre."
                else { SaveIntake.save(app.db, text, subject); ContextRefresh.soon(app); SaveCardWriter.afterSave(app)
                    if (app.consent.granted(Purpose.READ_LINKS) && SaveIntake.canonicalUrl(text) != null) PageReader.soon(app)
                    "Saved to ERA. A card is ready now; the model reads it properly next time the phone charges." }
            }.getOrElse { "ERA couldn't save this (${it.javaClass.simpleName})." }
            runOnUiThread { toast(msg); finish() }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
