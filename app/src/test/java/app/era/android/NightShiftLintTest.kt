package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PLAN R9.5: nothing you wait for calls the text model except a written Ask answer. No file with a screen
 * (a @Composable) may reach the model directly; Ask's reader is reached through BrainEngine.ask, which is allowed.
 */
class NightShiftLintTest {
    private val forbidden = listOf("generateJson", ".ml.get().generate", "TaskEngine.model(", "TreeWork.model(", "withModel(",
        "night = true", "briefWords(")

    @Test fun screensDoNotCallTheModel() {
        val src = File("src/main/java")
        assertTrue("run from the app module", src.isDirectory)
        val bad = src.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("@Composable") }
            .flatMap { f -> f.readLines().withIndex().filter { (_, l) -> forbidden.any { it in l } && !l.trimStart().startsWith("//") }
                .map { (i, l) -> "${f.name}:${i + 1}: ${l.trim()}" } }
            .toList()
        assertEquals("Screens reaching the text model (move the work into NightShift):\n" + bad.joinToString("\n"), emptyList<String>(), bad)
    }

    @Test fun nextBriefIsTheComingMorning() {
        val z = ZoneId.of("Asia/Kolkata")
        fun at(s: String) = LocalDateTime.parse(s).atZone(z).toInstant().toEpochMilli()
        assertEquals(at("2026-12-15T07:15"), NightShift.nextBrief(at("2026-12-14T23:30"), z))
        assertEquals(at("2026-12-15T07:15"), NightShift.nextBrief(at("2026-12-15T03:00"), z))
        assertEquals(at("2026-12-16T07:15"), NightShift.nextBrief(at("2026-12-15T07:15"), z))
    }
}
