package app.era.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

class MediaCryptoTest {
    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test fun roundTrip() {
        val k = key()
        val s = MediaCrypto.seal("frame-bytes".toByteArray(), k)
        assertArrayEquals("frame-bytes".toByteArray(), MediaCrypto.open(s.cipherText, s.wrappedKey, k))
    }

    @Test fun freshKeyEachTime() {
        val k = key()
        val a = MediaCrypto.seal("same".toByteArray(), k)
        val b = MediaCrypto.seal("same".toByteArray(), k)
        assertFalse(a.wrappedKey.contentEquals(b.wrappedKey))
    }

    @Test(expected = AEADBadTagException::class) fun wrongWrapKeyFails() {
        val s = MediaCrypto.seal("x".toByteArray(), key())
        MediaCrypto.open(s.cipherText, s.wrappedKey, key())
    }
}
