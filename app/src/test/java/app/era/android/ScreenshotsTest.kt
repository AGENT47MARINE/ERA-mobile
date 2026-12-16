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
}
