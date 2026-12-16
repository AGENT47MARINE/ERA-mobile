package app.era.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Final review #3, #5, #6: guarantees in Android-only code, pinned in the source (phone checks are deferred). */
class WatchLintTest {
    private fun src(n: String) = File("src/main/java/app/era/android/$n").readText()

    @Test fun usageCursorMovesWhilePaused() = assertTrue(src("UsageWork.kt").contains("if (!Watch.allowed(app, \"usage\", now) || !hasAccess(app)) { skipTo(app, now); return 0 }"))
    @Test fun usageNoBackfill() = assertFalse(src("UsageWork.kt").contains("FIRST_LOOKBACK"))
    @Test fun screenshotsCursorMovesWhilePaused() = assertTrue(src("Screenshots.kt").contains("if (!Watch.allowed(app, \"ocr\")) { skipTo(app, System.currentTimeMillis()); return 0 }"))
    @Test fun folderGrantReleasedOnWithdrawal() = assertTrue(src("ConsentCentre.kt").contains("if (q == Purpose.SCREENSHOTS) Screenshots.clearFolder(app)"))
    @Test fun messagingMediaIgnored() = assertTrue(src("EraListener.kt").contains("c.packageName in NotificationTopics.MESSAGING"))
    @Test fun conversationsPassedOn() = assertTrue(src("EraListener.kt").contains("conversation = n.shortcutId != null"))
    @Test fun importsOneFileAtATime() = assertFalse(src("Imports.kt").contains("LinkedHashMap"))
}
