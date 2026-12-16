package app.era.store

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The app's Keystore keys (SYSTEM-DESIGN.md §2.4).
 *  - DB key: a random 32-byte SQLCipher passphrase, wrapped by a Keystore AES key that needs no user
 *    authentication, because the database must open in the background (nightly work, accessibility).
 *  - Vault key pair: RSA-OAEP. The public key seals at any time; the private key needs a strong
 *    biometric or the device credential for every use.
 * StrongBox is used when the phone has it.
 */
class Keys(private val context: Context) {
    private val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    private val keyDir = File(context.noBackupFilesDir, "keys").apply { mkdirs() }
    private val hasStrongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    /** The SQLCipher passphrase. Created on first use; the caller should wipe it after opening the DB. */
    fun dbPassphrase(): ByteArray {
        val file = File(keyDir, "db.key")
        val wrapKey = ks.getKey(DB_WRAP, null) as SecretKey? ?: newWrapKey()
        if (file.exists()) {
            val blob = file.readBytes()
            val iv = blob.copyOfRange(0, 12)
            return Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(128, iv)); doFinal(blob, 12, blob.size - 12)
            }
        }
        val pass = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey) }
        val tmp = File(keyDir, "db.key.tmp")
        tmp.writeBytes(c.iv + c.doFinal(pass))
        check(tmp.renameTo(file)) { "Could not store the database key" }
        return pass
    }

    fun vaultPublicKey(): PublicKey = (ks.getCertificate(VAULT) ?: run { newVaultPair(); ks.getCertificate(VAULT) }).publicKey

    /** A Cipher on the vault private key, to hand to BiometricPrompt as a CryptoObject before [Sealer.open]. */
    fun vaultOpenCipher(): Cipher {
        vaultPublicKey()  // make sure the pair exists
        val priv = ks.getKey(VAULT, null) as PrivateKey
        return Cipher.getInstance(Sealer.RSA).apply { init(Cipher.DECRYPT_MODE, priv, Sealer.OAEP) }
    }

    /**
     * Keyed hash for vault card keys (type + number), so the same document read twice makes one card without the
     * number sitting in clear in the key. The HMAC key never leaves the Keystore and needs no unlock.
     */
    fun vaultIndex(data: ByteArray): ByteArray {
        val key = ks.getKey(VAULT_INDEX, null) as SecretKey? ?: strongBoxOrNot { strong ->
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE).apply {
                init(KeyGenParameterSpec.Builder(VAULT_INDEX, KeyProperties.PURPOSE_SIGN).setIsStrongBoxBacked(strong).build())
            }.generateKey()
        }
        return javax.crypto.Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(data)
    }

    /** "Delete everything" and withdrawing the vault purpose: without the keys the data can't be read. */
    fun destroyVaultKey() { for (a in listOf(VAULT, VAULT_INDEX)) if (ks.containsAlias(a)) ks.deleteEntry(a) }

    /**
     * Keystore AES keys that need no unlock: one wraps each task's own key, one seals the outside log's details
     * (SYSTEM-DESIGN.md §2.3). The approval itself is a biometric check in the app, before the runner is told yes.
     */
    fun taskWrapKey(): SecretKey = ks.getKey(TASK_WRAP, null) as SecretKey? ?: newWrapKey(TASK_WRAP)
    fun logKey(): SecretKey = ks.getKey(OUTSIDE_LOG, null) as SecretKey? ?: newWrapKey(OUTSIDE_LOG)
    /** Seals the widgets' snapshot file (widgets never open the database). */
    /**
     * HMAC over each automation job's fixed fields (SYSTEM-DESIGN.md §3.6): a job edited outside the app fails the check and
     * never runs. Losing the key leaves every job unsigned until you sign them again.
     */
    fun jobsMac(data: ByteArray): ByteArray {
        val key = ks.getKey(JOBS, null) as SecretKey? ?: strongBoxOrNot { strong ->
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE).apply {
                init(KeyGenParameterSpec.Builder(JOBS, KeyProperties.PURPOSE_SIGN).setIsStrongBoxBacked(strong).build())
            }.generateKey()
        }
        return javax.crypto.Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(data)
    }

    fun widgetKey(): SecretKey = ks.getKey(WIDGET, null) as SecretKey? ?: newWrapKey(WIDGET)

    /** Wraps each queued reel frame's or sound clip's own key (reel pipeline design §7). No unlock: the night shift reads them. */
    fun mediaWrapKey(): SecretKey = ks.getKey(MEDIA_WRAP, null) as SecretKey? ?: newWrapKey(MEDIA_WRAP)

    private fun newWrapKey(alias: String = DB_WRAP): SecretKey = strongBoxOrNot { strong ->
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setIsStrongBoxBacked(strong)
                .build())
        }.generateKey()
    }

    private fun newVaultPair() = strongBoxOrNot { strong ->
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE).apply {
            initialize(KeyGenParameterSpec.Builder(VAULT, KeyProperties.PURPOSE_DECRYPT or KeyProperties.PURPOSE_ENCRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .setInvalidatedByBiometricEnrollment(false)
                .setIsStrongBoxBacked(strong)
                .build())
        }.generateKeyPair()
    }

    private fun <T> strongBoxOrNot(make: (Boolean) -> T): T =
        if (hasStrongBox) try { make(true) } catch (e: StrongBoxUnavailableException) { make(false) } else make(false)

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DB_WRAP = "era.db.wrap"
        const val VAULT = "era.vault"
        const val VAULT_INDEX = "era.vault.index"
        const val TASK_WRAP = "era.task.wrap"
        const val OUTSIDE_LOG = "era.outside.log"
        const val WIDGET = "era.widget"
        const val JOBS = "era.jobs"
        const val MEDIA_WRAP = "era.media.wrap"
    }
}
