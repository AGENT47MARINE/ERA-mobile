package app.era.android

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Show a full vault number: BiometricPrompt unlocks the vault private key for exactly one use (a CryptoObject),
 * which opens that one number (SYSTEM-DESIGN.md §2.4). The caller shows it for 30 seconds; it is never stored or logged.
 */
object Reveal {
    fun number(activity: FragmentActivity, cardId: Long, title: String, onResult: (String?, String?) -> Unit) {
        val app = activity.era
        val cipher = try { app.keys.vaultOpenCipher() } catch (e: KeyPermanentlyInvalidatedException) {
            onResult(null, "The vault key no longer works (the phone's lock was changed). Add the document again."); return
        } catch (e: Exception) { onResult(null, "The vault key couldn't be used (${e.javaClass.simpleName})."); return }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher ?: return onResult(null, "No unlocked key came back.")
                onResult(runCatching { app.vault.openNumber(cardId, c) }.getOrElse { return onResult(null, "Couldn't open it (${it.javaClass.simpleName}).") }, null)
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) { onResult(null, null) }
        })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle("Show the full number?")
            .setSubtitle(title)
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
            .build(), BiometricPrompt.CryptoObject(cipher))
    }

    /** A fingerprint (or the phone's PIN) to confirm something, with no key attached: before a backup starts. */
    fun confirm(activity: FragmentActivity, title: String, subtitle: String, onOk: () -> Unit) {
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(subtitle)
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build())
    }

    /** Opens one card's number with one fingerprint and gives it to [use] (the backup key's one-time second seal). */
    fun openFor(activity: FragmentActivity, cardId: Long, title: String, subtitle: String, use: (String?, String?) -> Unit) {
        val app = activity.era
        val cipher = try { app.keys.vaultOpenCipher() } catch (e: Exception) { use(null, "The vault key couldn't be used (${e.javaClass.simpleName})."); return }
        BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher ?: return use(null, "No unlocked key came back.")
                use(runCatching { app.vault.openNumber(cardId, c) }.getOrElse { return use(null, "Couldn't open it (${it.javaClass.simpleName}).") }, null)
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) { use(null, null) }
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(subtitle)
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build(), BiometricPrompt.CryptoObject(cipher))
    }
}
