package app.era.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationTopicsTest {
    private val ig = "com.instagram.android"

    @Test fun messagingAppIgnored() = assertNull(NotificationTopics.read("com.whatsapp", null, false, "Riya", "#goa trip @riya", 0))
    @Test fun unknownAppIgnored() = assertNull(NotificationTopics.read("com.example.app", null, false, "Hi", "#goa", 0))
    @Test fun instagramDmIgnored() = assertNull(NotificationTopics.read(ig, null, true, "riya.k", "sent you a reel #goa", 0))
    @Test fun messageCategoryIgnored() = assertNull(NotificationTopics.read(ig, "msg", false, "riya.k", "#goa", 0))
    @Test fun otpIgnored() = assertNull(NotificationTopics.read(ig, null, false, "Instagram", "Your code is 482913 #security", 0))

    @Test fun keepsHandlesAndTags() {
        val s = NotificationTopics.read(ig, "social", false, "goa.cafes", "@goa.cafes posted a reel: brunch spots #goa #brunch", 5)
        assertNotNull(s)
        assertEquals(listOf("goa", "brunch"), s!!.topics); assertEquals(listOf("@goa.cafes"), s.handles)
        assertEquals("notification", s.source); assertNull(s.key)
    }

    @Test fun nothingToKeepIsNull() = assertNull(NotificationTopics.read(ig, null, false, "Instagram", "Someone liked your photo", 0))

    @Test fun neverKeepsText() {
        val s = NotificationTopics.read("com.google.android.youtube", null, false, "Download complete", "secret-report.pdf #work @me", 0)!!
        assertFalse(s.topics.any { "secret" in it } || s.title != null || s.text != null)
    }

    // Final review #4
    @Test fun conversationIgnored() = assertNull(NotificationTopics.read(ig, "social", false, "riya.k", "#goa", 0, conversation = true))
    @Test fun chromeWebPushIgnored() = assertNull(NotificationTopics.read("com.android.chrome", null, false, "web.whatsapp.com", "@riya #plans", 0))
    @Test fun emailIsNotAHandle() =
        assertEquals(listOf("@cafe.goa"), NotificationTopics.read(ig, null, false, "x", "write to riya@gmail.com or @cafe.goa #food", 0)!!.handles)
    @Test fun messagingAppsKnown() = org.junit.Assert.assertTrue("org.telegram.messenger" in NotificationTopics.MESSAGING && "com.whatsapp" in NotificationTopics.MESSAGING)
}
