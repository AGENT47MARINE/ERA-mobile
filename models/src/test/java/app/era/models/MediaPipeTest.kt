package app.era.models

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class MediaPipeTest {
    @Test fun readsWholeStream() = assertArrayEquals(ByteArray(10_000) { it.toByte() }, MediaPipe.readStream(ByteArrayInputStream(ByteArray(10_000) { it.toByte() }), 20_000))
    @Test fun readCapsSize() = assertNull(MediaPipe.readStream(ByteArrayInputStream(ByteArray(5_000)), 4_096))
}
