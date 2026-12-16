package app.era.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class FeedTest {
    @Test fun readsRss() {
        val xml = """<?xml version="1.0"?><rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel><title>T</title>
            <item><title>Rates cut &amp; markets rise</title><link>http://example.org/a</link>
            <description><![CDATA[<p>Two banks <b>cut</b> rates&nbsp;today.</p>]]></description><pubDate>Sat, 12 Dec 2026 10:00:00 +0530</pubDate></item>
            <item><title></title><link>https://example.org/b</link></item>
            <item><title>No link</title></item>
            </channel></rss>""".toByteArray()
        val a = Rss.parse(xml, "example.org")
        assertEquals(1, a.size)
        assertEquals("Rates cut & markets rise", a[0].title)
        assertEquals("https://example.org/a", a[0].link)                 // upgraded: ERA opens nothing in the clear
        assertEquals("Two banks cut rates today.", a[0].summary)
        assertTrue(a[0].published!! > 0)
    }

    @Test fun readsAtom() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Atom story</title>
            <link rel="self" href="https://x.org/self"/><link rel="alternate" href="https://x.org/story"/>
            <summary>Short</summary><updated>2026-12-12T08:00:00Z</updated></entry></feed>""".toByteArray()
        val a = Rss.parse(xml, "x.org")
        assertEquals("https://x.org/story", a.single().link)
        assertEquals(1_797_062_400_000L, a.single().published)
    }

    @Test fun refusesDtdsAndBrokenXml() {
        val evil = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&x;</title><link>https://a.org/1</link></item></channel></rss>"""
        assertTrue(Rss.parse(evil.toByteArray(), "a.org").none { it.title.contains("root") })
        assertTrue(Rss.parse("not xml".toByteArray(), "a.org").isEmpty())
    }

    @Test fun everySourceIsHttpsAndAllowListed() {
        Sources.ALL.flatMap { it.urls }.forEach { u -> assertTrue(u, u.startsWith("https://") && Sources.host(u) in Sources.HOSTS) }
        assertEquals(Sources.ALL.size, Sources.ALL.map { it.key }.toSet().size)
    }

    private class Fake(url: URL, val code: Int, val location: String? = null, val body: String = "") : HttpURLConnection(url) {
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray())
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
    }

    @Test fun fetcherChecksEveryHop() {
        val refused = ArrayList<String>()
        val opened = ArrayList<String>()
        val f = PublicFetcher(allowed = { it == "feeds.bbci.co.uk" || it == "www.bbc.co.uk" }, refused = { refused += it }, open = { u ->
            opened += u.toString()
            when (u.host) {
                "feeds.bbci.co.uk" -> if (u.path == "/a") Fake(u, 301, "https://www.bbc.co.uk/a") else Fake(u, 302, "https://tracker.example/x")
                else -> Fake(u, 200, body = "<rss/>")
            }
        })
        assertTrue(f.get("https://feeds.bbci.co.uk/a") is PublicFetcher.Result.Ok)
        val bad = f.get("https://feeds.bbci.co.uk/b")
        assertTrue(bad is PublicFetcher.Result.Failed)
        assertEquals(listOf("tracker.example"), refused)
        assertTrue(opened.none { it.contains("tracker") })                 // never even opened
        assertTrue(f.get("http://feeds.bbci.co.uk/a") is PublicFetcher.Result.Failed)
        assertTrue(f.get("https://evil.example/") is PublicFetcher.Result.Failed)
    }
}
