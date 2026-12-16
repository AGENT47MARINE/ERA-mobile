package app.era.store

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec

class BackupTest {
    private val fast = BackupCrypto.Kdf(memoryKiB = 1024, iterations = 1)      // the phone uses 64 MiB, 3 passes
    private val pass = "correct horse battery".toCharArray()

    private fun make(entries: Map<String, ByteArray>, kdf: BackupCrypto.Kdf = fast): Pair<ByteArray, BackupCrypto.Wrapped> {
        val pk = BackupCrypto.deriveKey(pass, kdf)
        val w = BackupCrypto.newKeyPair(pk, kdf)
        val priv = BackupCrypto.unwrapPrivate(w, pk)
        val fileKdf = kdf.copy(salt = BackupCrypto.randomBytes(16))
        val header = BackupFile.Header("""{"magic":"ERAB","format":1,"schema":2,"kdf":"${fileKdf.encode()}","key_id":"${w.keyId}"}""")
        val out = ByteArrayOutputStream()
        BackupFile.Writer(out, header, BackupCrypto.deriveKey(pass, fileKdf), priv.encoded).apply {
            entries.forEach { (n, b) -> entry(n, b) }; finish()
        }
        return out.toByteArray() to w
    }

    private fun read(file: ByteArray, p: CharArray = pass): Map<String, ByteArray> {
        val input = ByteArrayInputStream(file)
        val h = BackupFile.readHeader(input)
        val kdf = BackupCrypto.Kdf.decode(org.json.JSONObject(h.json).getString("kdf"))
        val o = BackupFile.open(input, h, BackupCrypto.deriveKey(p, kdf))
        val got = LinkedHashMap<String, ByteArray>()
        BackupFile.readBody(o) { name, _, data -> got[name] = data.readBytes() }
        return got
    }

    @Test fun roundTripAcrossManyChunks() {
        val big = ByteArray(BackupFile.CHUNK * 2 + 123) { (it % 251).toByte() }
        val (file, _) = make(linkedMapOf("db" to big, "reminders.json" to "[3,7]".toByteArray()))
        val got = read(file)
        assertArrayEquals(big, got["db"]); assertEquals("[3,7]", String(got.getValue("reminders.json")))
    }

    @Test fun wrongPassphraseIsRefusedBeforeTheBody() {
        val (file, _) = make(mapOf("db" to ByteArray(10)))
        try { read(file, "wrong horse battery".toCharArray()); fail() } catch (e: BackupFile.WrongPassphrase) {}
    }

    @Test fun anyChangedByteOrMissingEndFails() {
        val (file, _) = make(mapOf("db" to ByteArray(BackupFile.CHUNK + 5000) { 7 }))
        val headerEnd = 8 + ByteArrayInputStream(file).let { BackupFile.readHeader(it).bytes.size }
        for (at in listOf(20, headerEnd + 30, file.size / 2, file.size - 3)) {
            val bad = file.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            try { read(bad); fail("byte $at") } catch (e: Exception) {
                assertTrue("byte $at: $e", e is BackupFile.Damaged || e is BackupFile.WrongPassphrase || e is IllegalArgumentException || e is org.json.JSONException)
            }
        }
        try { read(file.copyOf(file.size - 40)); fail("truncated") } catch (e: BackupFile.Damaged) {}
        // a whole last chunk cut off: the file still ends on a chunk boundary, but "last" was never seen
        val firstChunkEnd = run {
            val i = ByteArrayInputStream(file); val h = BackupFile.readHeader(i)
            val d = java.io.DataInputStream(i); val k = d.readInt(); d.skipBytes(k); val c = d.readInt()
            8 + h.bytes.size + 4 + k + 4 + c
        }
        try { read(file.copyOf(firstChunkEnd)); fail("cut at a chunk boundary") } catch (e: BackupFile.Damaged) {}
    }

    @Test fun vaultValuesOpenWithTheBackupKeyFromAnotherPhone() {
        val pk = BackupCrypto.deriveKey(pass, fast)
        val w = BackupCrypto.newKeyPair(pk, fast)
        val sealed = Sealer.seal("1862 5276 0189 5559".toByteArray(), BackupCrypto.publicKey(w.publicKey))
        // "another phone": only the wrapped private key and the passphrase
        val priv = BackupCrypto.unwrapPrivate(w.keyId, w.privateWrapped, BackupCrypto.deriveKey(pass, fast))
        assertEquals("1862 5276 0189 5559", String(Sealer.open(sealed, BackupCrypto.opener(priv))))
        try { BackupCrypto.unwrapPrivate(w, BackupCrypto.deriveKey("not it at all!".toCharArray(), fast)); fail() } catch (e: javax.crypto.AEADBadTagException) {}
        // the private key inside a backup file is the same key
        val (file, w2) = make(mapOf("x" to ByteArray(1)))
        val i = ByteArrayInputStream(file); val h = BackupFile.readHeader(i)
        val o = BackupFile.open(i, h, BackupCrypto.deriveKey(pass, BackupCrypto.Kdf.decode(org.json.JSONObject(h.json).getString("kdf"))))
        val fromFile = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(o.privatePkcs8))
        val s2 = Sealer.seal("x".toByteArray(), BackupCrypto.publicKey(w2.publicKey))
        assertEquals("x", String(Sealer.open(s2, BackupCrypto.opener(fromFile))))
    }

    @Test fun kdfSettingsRoundTripAndAreBounded() {
        val k = BackupCrypto.Kdf()
        assertEquals(k.encode(), BackupCrypto.Kdf.decode(k.encode()).encode())
        try { BackupCrypto.Kdf.decode("argon2id;m=99999999;t=3;p=1;s=${BackupCrypto.b64(ByteArray(16))}"); fail() } catch (e: IllegalArgumentException) {}
        assertNotNull(BackupCrypto.deriveKey("x".toCharArray(), fast))
    }

    @Test fun passphraseRule() {
        assertNotNull(BackupCrypto.weakness("short".toCharArray()))
        assertNotNull(BackupCrypto.weakness("password1234".toCharArray()))
        assertNotNull(BackupCrypto.weakness("aaaaaaaaaaaaaaa".toCharArray()))
        assertNull(BackupCrypto.weakness("mango lassi at 7 sharp".toCharArray()))
    }
}
