package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotsTest {
    @Test fun imagesInThePickedFolderCount() {
        assertTrue(Screenshots.isShot("Screenshot_20261217_101500_Instagram.jpg", "image/jpeg"))
        assertTrue(Screenshots.isShot("IMG_0042.png", "image/png"))
        assertFalse(Screenshots.isShot("notes.pdf", "application/pdf"))
        assertFalse(Screenshots.isShot(".trashed-1734000000-Screenshot.png", "image/png"))
        assertFalse(Screenshots.isShot(".pending-1734000000-Screenshot.png", "image/png"))
    }

    @Test fun tooLittleTextDropped() = assertNull(Screenshots.clean("12:30\n5G\n"))

    @Test fun textCleaned() =
        assertEquals("Goa beach café\nOpen till 11 pm, Anjuna", Screenshots.clean("  Goa beach café \n\n|\n4G\nOpen till 11 pm, Anjuna  "))

    // Final review #7: files sharing the cursor's time are not skipped, files already read are not read again
    @Test fun sameTimeNotSkipped() {
        fun f(n: String, t: Long) = app.era.brain.PhoneIndex.Found("u/$n", "file", "t", n, "image/png", 1, t)
        val list = listOf(f("a.png", 100), f("b.png", 100), f("c.png", 200))
        assertEquals(listOf("u/b.png", "u/c.png"), Screenshots.todo(list, cursor = 100, done = { it == "u/a.png" }, max = 40).map { it.uri })
    }
}
