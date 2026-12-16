package app.era.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.security.KeyPairGenerator
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher

class SealerTest {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun opener() = Cipher.getInstance(Sealer.RSA).apply { init(Cipher.DECRYPT_MODE, pair.private, Sealer.OAEP) }

    @Test fun roundTrip() {
        val value = "ABCDE1234F".toByteArray()          // made-up PAN-shaped value
        val sealed = Sealer.seal(value, pair.public)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("ABCDE1234F"))
        assertArrayEquals(value, Sealer.open(sealed, opener()))
    }

    @Test fun everySealIsDifferent() {
        val v = "same".toByteArray()
        assertFalse(Sealer.seal(v, pair.public).contentEquals(Sealer.seal(v, pair.public)))
    }

    @Test(expected = AEADBadTagException::class) fun tamperingIsDetected() {
        val sealed = Sealer.seal("1234 5678 9012".toByteArray(), pair.public)
        sealed[sealed.size - 1] = (sealed[sealed.size - 1] + 1).toByte()
        Sealer.open(sealed, opener())
    }
}
