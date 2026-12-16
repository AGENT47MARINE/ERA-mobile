package app.era.store

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Keys for backups over USB (PLAN.md R7.3, SYSTEM-DESIGN.md §4.4.1): an Argon2id key from the passphrase you type,
 * and a portable RSA key pair to which every vault value is sealed a second time. The private half is only ever
 * stored encrypted under the passphrase key. Nothing here touches the Android Keystore, by design: a backup must
 * open on another phone.
 */
object BackupCrypto {
    private val rng = SecureRandom()

    /** Argon2id parameters, written into each file's header so a restore uses the same ones. */
    data class Kdf(val memoryKiB: Int = 65_536, val iterations: Int = 3, val parallelism: Int = 1, val salt: ByteArray = randomBytes(16)) {
        fun encode() = "argon2id;m=$memoryKiB;t=$iterations;p=$parallelism;s=${b64(salt)}"
        companion object {
            fun decode(s: String): Kdf {
                val f = s.split(';'); require(f[0] == "argon2id") { "Unknown key derivation" }
                val kv = f.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
                val k = Kdf(kv.getValue("m").toInt(), kv.getValue("t").toInt(), kv.getValue("p").toInt(), unb64(kv.getValue("s")))
                // a tampered header must not make a restore allocate gigabytes or run for hours
                require(k.memoryKiB in 1_024..1_048_576 && k.iterations in 1..20 && k.parallelism in 1..8 && k.salt.size >= 16) { "Bad key derivation settings" }
                return k
            }
        }
    }

    fun randomBytes(n: Int) = ByteArray(n).also { rng.nextBytes(it) }
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

    /** 32-byte key from the passphrase. The caller wipes [passphrase] and the result when done. */
    fun deriveKey(passphrase: CharArray, kdf: Kdf): ByteArray {
        val p = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(kdf.memoryKiB).withIterations(kdf.iterations).withParallelism(kdf.parallelism).withSalt(kdf.salt).build()
        val out = ByteArray(32)
        val pw = String(passphrase).toByteArray(Charsets.UTF_8)
        try { Argon2BytesGenerator().apply { init(p) }.generateBytes(pw, out) } finally { pw.fill(0) }
        return out
    }

    /** AES-256-GCM: nonce(12) | ciphertext+tag. */
    fun encrypt(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = randomBytes(12)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(aad); doFinal(plain)
        }
        return iv + ct
    }

    /** Throws [javax.crypto.AEADBadTagException] when the key is wrong or anything was changed. */
    fun decrypt(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12)); updateAAD(aad); doFinal(sealed, 12, sealed.size - 12)
    }

    // ---- the backup key pair ----

    data class Wrapped(val keyId: String, val publicKey: ByteArray, val privateWrapped: ByteArray, val kdf: Kdf)

    /** A new pair; the private half comes back only wrapped under [passKey] (derived from the passphrase with [kdf]). */
    fun newKeyPair(passKey: ByteArray, kdf: Kdf): Wrapped {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(3072, rng) }.genKeyPair()
        val pub = kp.public.encoded
        val keyId = sha256(pub).copyOf(8).joinToString("") { "%02x".format(it) }
        val pkcs8 = kp.private.encoded
        try { return Wrapped(keyId, pub, encrypt(passKey, pkcs8, "era-backup-key:$keyId".toByteArray()), kdf) } finally { pkcs8.fill(0) }
    }

    /** The private key, or [javax.crypto.AEADBadTagException] for a wrong passphrase. */
    fun unwrapPrivate(w: Wrapped, passKey: ByteArray): PrivateKey = unwrapPrivate(w.keyId, w.privateWrapped, passKey)

    fun unwrapPrivate(keyId: String, privateWrapped: ByteArray, passKey: ByteArray): PrivateKey {
        val pkcs8 = decrypt(passKey, privateWrapped, "era-backup-key:$keyId".toByteArray())
        try { return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) } finally { pkcs8.fill(0) }
    }

    fun rewrap(keyId: String, privateKey: PrivateKey, passKey: ByteArray): ByteArray {
        val pkcs8 = privateKey.encoded
        try { return encrypt(passKey, pkcs8, "era-backup-key:$keyId".toByteArray()) } finally { pkcs8.fill(0) }
    }

    fun publicKey(encoded: ByteArray): PublicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))

    /** A Cipher that opens values sealed with [Sealer] to the backup public key. */
    fun opener(privateKey: PrivateKey): Cipher = Cipher.getInstance(Sealer.RSA).apply { init(Cipher.DECRYPT_MODE, privateKey, Sealer.OAEP) }

    // ---- the passphrase rule ----

    private val COMMON = setOf("password", "passw0rd", "qwerty", "123456", "letmein", "iloveyou", "admin", "welcome", "india",
        "abc123", "monkey", "dragon", "sunshine", "princess", "football", "cricket", "krishna", "ganesh", "sairam", "omsairam",
        "jaishreeram", "bharat", "hindustan", "mumbai", "delhi", "bangalore", "chennai", "kolkata", "pune", "hyderabad")

    /** Null when the passphrase is acceptable, else the reason in plain words. */
    fun weakness(p: CharArray): String? {
        val s = String(p)
        val lower = s.lowercase().replace(Regex("[^a-z]"), "")
        return when {
            s.length < 12 -> "Use at least 12 characters."
            s.toSet().size < 5 -> "Use more different characters."
            Regex("""^(?:0123456789|1234567890|abcdefghijkl)""").containsMatchIn(s.lowercase()) -> "Avoid simple runs like 12345 or abcde."
            COMMON.any { it.length >= 5 && lower.contains(it) && lower.length - it.length < 6 } -> "That's too close to a common password."
            else -> null
        }
    }

    internal fun intBytes(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
}
