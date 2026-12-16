package app.era.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportsTest {
    private fun files(vararg f: Pair<String, String>) = f.associate { (n, s) -> n to { s.toByteArray() } }

    @Test fun instagramSaved() {
        val r = Exports.read(files("your_instagram_activity/saved/saved_posts.json" to
            """{"saved_saved_media":[{"title":"goa.cafes","string_map_data":{"Saved on":{"href":"https://www.instagram.com/p/AbC123/","timestamp":1734000000}}}]}"""))
        val s = r.single()
        assertEquals("import", s.source); assertEquals("saved", s.kind); assertEquals(Weights.SAVE_OR_LIKE, s.weight, 0.0)
        assertEquals("import:https://www.instagram.com/p/AbC123/", s.key); assertEquals(1_734_000_000_000L, s.ts); assertEquals(listOf("@goa.cafes"), s.handles)
    }

    @Test fun instagramLikedAndViewed() {
        val r = Exports.read(files(
            "likes/liked_posts.json" to """{"likes_media_likes":[{"title":"chef.r","string_list_data":[{"href":"https://www.instagram.com/p/X1/","value":"x","timestamp":1734000100}]}]}""",
            "ads_information/ads_and_topics/posts_viewed.json" to """{"impressions_history_posts_seen":[{"string_map_data":{"Author":{"value":"travel.in"},"Time":{"timestamp":1734000200}}}]}""",
            "ads_information/ads_and_topics/videos_watched.json" to """{"impressions_history_videos_watched":[{"string_map_data":{"Author":{"value":"food.m"},"Time":{"timestamp":1734000300}}}]}"""))
        assertEquals(listOf("liked", "viewed", "viewed"), r.map { it.kind })
        assertEquals(listOf("@travel.in"), r[1].handles); assertEquals(null, r[1].key)
    }

    @Test fun collectionsTolerated() {
        val r = Exports.read(files("saved/saved_collections.json" to
            """{"saved_saved_collections":[{"title":"Collection","string_map_data":{"Name":{"value":"Goa trip"}}},{"title":"cafe.x","string_map_data":{"Added Time":{"href":"https://www.instagram.com/reel/Q9/","timestamp":1734000000}}}]}"""))
        assertEquals("https://www.instagram.com/reel/Q9/", r.single().url); assertEquals(listOf("goa trip"), r.single().topics)
    }

    @Test fun chromeHistory() {
        val r = Exports.read(files("Takeout/Chrome/BrowserHistory.json" to
            """{"Browser History":[{"title":"Best brunch in Goa","url":"https://example.com/goa-brunch","time_usec":1734000000123456}]}"""))
        val s = r.single()
        assertEquals("visited", s.kind); assertEquals("Best brunch in Goa", s.title); assertEquals(1_734_000_000_123L, s.ts); assertEquals("com.android.chrome", s.app)
    }

    @Test fun skipsLocalUrls() = assertTrue(Exports.read(files("Chrome/BrowserHistory.json" to
        """{"Browser History":[{"title":"s","url":"chrome://settings","time_usec":1},{"title":"f","url":"file:///sdcard/a.pdf","time_usec":2}]}""")).isEmpty())

    @Test fun badJsonIgnored() = assertTrue(Exports.read(files("saved_posts.json" to "{not json", "readme.txt" to "hi")).isEmpty())

    @Test fun capsRecords() {
        val many = (1..60).joinToString(",") { """{"title":"t","url":"https://e.com/$it","time_usec":${1_734_000_000_000_000L + it * 1000}}""" }
        assertEquals(50, Exports.read(files("BrowserHistory.json" to """{"Browser History":[$many]}"""), max = 50).size)
    }

    // Final review #6: one file in memory at a time, small enough to parse on a phone
    @Test fun fileCapFitsAPhone() = assertTrue(Exports.MAX_FILE_BYTES <= 16L shl 20)

    // Final review #4d: mail and chat pages are never imported from Chrome history
    @Test fun mailAndChatPagesSkipped() = assertTrue(Exports.read(files("BrowserHistory.json" to
        """{"Browser History":[{"title":"Inbox (3) - Re: rent","url":"https://mail.google.com/mail/u/0/#inbox","time_usec":1734000000000000},{"title":"WhatsApp","url":"https://web.whatsapp.com/","time_usec":1734000000000001}]}""")).isEmpty())
}
