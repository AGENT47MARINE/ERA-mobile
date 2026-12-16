package app.era.store

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sealing for the reel media queue (reel pipeline design §7): every frame or sound clip gets its own AES-256-GCM key,
 * which is itself sealed with AES-GCM under a Keystore key that needs no unlock, so the night shift can read it.
 * Deleting the wrapped key destroys the item. Both blobs are iv(12) | ciphertext+tag.
 */
object MediaCrypto {
    class Sealed(val cipherText: ByteArray, val wrappedKey: ByteArray)

    private val rng = SecureRandom()

    fun seal(plain: ByteArray, wrapKey: SecretKey): Sealed {
        val item = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return Sealed(gcm(Cipher.ENCRYPT_MODE, item, plain), gcm(Cipher.ENCRYPT_MODE, wrapKey, item.encoded))
    }

    fun open(cipherText: ByteArray, wrapped: ByteArray, wrapKey: SecretKey): ByteArray {
        val item = SecretKeySpec(gcm(Cipher.DECRYPT_MODE, wrapKey, wrapped), "AES")
        return gcm(Cipher.DECRYPT_MODE, item, cipherText)
    }

    private fun gcm(mode: Int, key: SecretKey, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        return if (mode == Cipher.ENCRYPT_MODE) {
            // a Keystore key (no readable bytes) must pick its own IV; any other key gets a random one from us
            if (key.encoded == null) c.init(mode, key) else c.init(mode, key, GCMParameterSpec(128, ByteArray(12).also { rng.nextBytes(it) }))
            c.iv + c.doFinal(data)
        } else {
            c.init(mode, key, GCMParameterSpec(128, data, 0, 12))
            c.doFinal(data, 12, data.size - 12)
        }
    }
}
