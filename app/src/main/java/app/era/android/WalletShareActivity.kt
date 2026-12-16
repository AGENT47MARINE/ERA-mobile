package app.era.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.IntentCompat
import app.era.consent.Purpose
import kotlin.concurrent.thread

/** "Share → Add to ERA Wallet" for PDFs and photos (DigiLocker PDFs come in this way, R6.4). */
class WalletShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        val app = era
        if (uris.isEmpty()) { finish(); return }
        if (!app.setupDone) { toast("Open ERA once to finish setup first."); finish(); return }
        thread(name = "era-wallet-share") {
            val msg = runCatching {
                if (!app.consent.granted(Purpose.VAULT)) "The vault is switched off. Turn it on in ERA → You → Consent centre."
                else { VaultIntake.addAll(this, uris.take(10)); "ERA is reading ${if (uris.size == 1) "it" else "${minOf(uris.size, 10)} documents"}. The card appears in Wallet." }
            }.getOrElse { "ERA couldn't take this (${it.javaClass.simpleName})." }
            runOnUiThread { toast(msg); finish() }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
