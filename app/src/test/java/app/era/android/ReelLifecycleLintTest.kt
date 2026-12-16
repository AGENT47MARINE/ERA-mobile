package app.era.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Final review #1, #4, #6: lifecycle guarantees that only a phone can exercise, pinned in the source. */
class ReelLifecycleLintTest {
    private fun src(name: String) = File("src/main/java/app/era/android/$name").readText()

    @Test fun scanServiceStopsTheRecorderWhenDestroyed() =
        assertTrue(Regex("""override fun onDestroy\(\)[^\n]*\n?[^\n]*Recorder\.stop\(\)""").containsMatchIn(src("ScanService.kt")) ||
            src("ScanService.kt").substringAfter("override fun onDestroy()").substringBefore("\n    }").contains("Recorder.stop()"))

    @Test fun scanStartsOnlyOnceRecordingHasStarted() {
        assertFalse(src("SoundGrantActivity.kt").contains("startWithSound"))
        val svc = src("SoundCaptureService.kt")
        assertTrue(svc.indexOf("Recorder.start(") in 0 until svc.indexOf("startWithSound("))
    }

    @Test fun recorderStopsItselfAtTheLimit() = assertTrue(src("SoundCaptureService.kt").contains("if (pcm.size() >= max) break"))

    @Test fun recorderReleasesAnOldOne() = assertTrue(src("SoundCaptureService.kt").contains("record?.release()"))

    @Test fun pipesAreClosedAfterEachCall() = assertTrue(src("ReelReader.kt").contains("finally { fds.forEach { runCatching { it.close() } } }"))

    @Test fun attemptIsCountedBeforeTheCall() = assertTrue(src("ReelReader.kt").let { it.indexOf("q.bump(e)") in 0 until it.indexOf("generateMedia(\"asr\"") })

    @Test fun housekeepingRunsBeforeTheBudgetCheck() =
        src("NightShift.kt").let { assertTrue(it.indexOf("media.housekeep(") in 0 until it.indexOf("budget spent")) }

    @Test fun housekeepingIsScheduledOutsideTheNight() = assertTrue(src("MainActivity.kt").contains("MediaHousekeeping.schedule("))

    // Final review #5: a withdrawal or a deleted save mid-night stops the write that was about to happen
    @Test fun consentAndSaveRecheckedBeforeEachWrite() = assertTrue(Regex("stillWanted\\(").findAll(src("ReelReader.kt")).count() >= 3)
}
