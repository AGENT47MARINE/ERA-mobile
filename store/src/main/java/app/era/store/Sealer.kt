package app.era.store

import java.nio.ByteBuffer
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Hybrid sealing for vault values (SYSTEM-DESIGN.md §2.4): every value gets its own AES-256-GCM key, which
 * is wrapped with the vault's RSA public key. Sealing needs no unlock (the overnight reader can store cards);
 * opening needs a Cipher on the private key that a biometric check has unlocked.
 *
 * Format: version(1) | wrappedKeyLength(2) | wrappedKey | iv(12) | ciphertext+tag
 */
object Sealer {
    private const val V1: Byte = 1
    private val rng = SecureRandom()

    // Android Keystore supports OAEP with SHA-256, but only SHA-1 for MGF1 unless set explicitly; use it on both sides
    val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    const val RSA = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"

    fun seal(plain: ByteArray, publicKey: PublicKey): ByteArray {
        val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, aes, GCMParameterSpec(128, iv)); doFinal(plain)
        }
        val wrapped = Cipher.getInstance(RSA).run { init(Cipher.ENCRYPT_MODE, publicKey, OAEP); doFinal(aes.encoded) }
        return ByteBuffer.allocate(1 + 2 + wrapped.size + iv.size + ct.size)
            .put(V1).putShort(wrapped.size.toShort()).put(wrapped).put(iv).put(ct).array()
    }

    /** [unwrap] is a Cipher in DECRYPT_MODE on the vault private key, already unlocked by BiometricPrompt. */
    fun open(sealed: ByteArray, unwrap: Cipher): ByteArray {
        val b = ByteBuffer.wrap(sealed)
        require(b.get() == V1) { "Unknown sealed format" }
        val wrapped = ByteArray(b.short.toInt() and 0xFFFF).also { b.get(it) }
        val iv = ByteArray(12).also { b.get(it) }
        val ct = ByteArray(b.remaining()).also { b.get(it) }
        val key = SecretKeySpec(unwrap.doFinal(wrapped), "AES")
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)); doFinal(ct)
        }
    }
}
