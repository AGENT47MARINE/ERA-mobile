package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WavTest {
    @Test fun headerAndLength() {
        val wav = Wav.encode(ShortArray(16_000))
        assertEquals(32_044, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1.0, Wav.seconds(wav), 1e-9)
    }

    @Test fun silenceDetected() {
        assertTrue(Wav.silent(ShortArray(100)))
        assertFalse(Wav.silent(ShortArray(100).also { it[50] = 1000 }))
    }
}
