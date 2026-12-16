package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Reel pipeline design §7: ERA holds the microphone permission for playback capture, and never records the microphone. */
class MicLintTest {
    private val forbidden = listOf("AudioSource.MIC", "AudioSource.VOICE_", "AudioSource.CAMCORDER", "AudioSource.DEFAULT", "MediaRecorder(", "setAudioSource(")

    @Test fun noMicrophoneSourceAnywhere() {
        val src = File("src/main/java")
        assertTrue("run from the app module", src.isDirectory)
        val bad = src.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readLines().withIndex().filter { (_, l) -> forbidden.any { it in l } && !l.trimStart().startsWith("//") && !l.trimStart().startsWith("*") }
                .map { (i, l) -> "${f.name}:${i + 1}: ${l.trim()}" } }.toList()
        assertEquals("Microphone audio sources:\n" + bad.joinToString("\n"), emptyList<String>(), bad)
    }

    @Test fun soundComesFromPlaybackCapture() {
        val f = File("src/main/java/app/era/android/SoundCaptureService.kt")
        assertTrue("SoundCaptureService.kt exists", f.isFile)
        assertTrue(f.readText().contains("AudioPlaybackCaptureConfiguration"))
    }
}
