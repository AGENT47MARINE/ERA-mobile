package app.era.feed

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** One story from a feed. [link] is https (an http link is upgraded, since ERA opens nothing in the clear). */
data class Article(val title: String, val link: String, val summary: String, val published: Long?, val host: String)

/**
 * RSS 2.0, RSS 1.0 (RDF) and Atom, read leniently (the laptop's `world.parse_feed`): elements are matched by local
 * name, so namespaces and odd prefixes don't matter. No DTDs and no external entities.
 */
object Rss {
    const val TITLE_MAX = 200
    const val SUMMARY_MAX = 400
    const val PER_FEED = 40

    fun parse(bytes: ByteArray, host: String): List<Article> {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true; isExpandEntityReferences = false; isValidating = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = runCatching { f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)) }.getOrNull() ?: return emptyList()
        val entries = all(doc.documentElement, "item") + all(doc.documentElement, "entry")
        return entries.mapNotNull { e ->
            val title = clean(text(e, "title")).take(TITLE_MAX)
            val link = link(e) ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null
            val summary = clip(clean(text(e, "description") ?: text(e, "summary") ?: text(e, "encoded") ?: text(e, "content")), SUMMARY_MAX)
            val published = (text(e, "pubDate") ?: text(e, "published") ?: text(e, "updated") ?: text(e, "date"))?.let(::time)
            Article(title, link, summary, published, host)
        }.distinctBy { it.link }.take(PER_FEED)
    }

    private fun all(root: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(n: Node) {
            var c = n.firstChild
            while (c != null) {
                if (c is Element) { if (local(c) == name) out += c else walk(c) }
                c = c.nextSibling
            }
        }
        walk(root)
        return out
    }

    private fun local(e: Element) = (e.localName ?: e.tagName).substringAfter(':')

    private fun child(e: Element, name: String): Element? {
        var c = e.firstChild
        while (c != null) { if (c is Element && local(c) == name) return c; c = c.nextSibling }
        return null
    }

    private fun text(e: Element, name: String): String? = child(e, name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun link(e: Element): String? {
        // Atom: <link rel="alternate" href="…"/>; RSS: <link>…</link>; some feeds only give a permalink <guid>
        var c = e.firstChild
        var best: String? = null
        while (c != null) {
            if (c is Element && local(c) == "link") {
                val href = c.getAttribute("href").trim()
                val rel = c.getAttribute("rel").trim()
                if (href.isNotEmpty() && (rel.isEmpty() || rel == "alternate")) { best = href; break }
                if (href.isEmpty() && c.textContent.isNotBlank()) { best = c.textContent.trim(); break }
            }
            c = c.nextSibling
        }
        val raw = best ?: text(e, "guid")?.takeIf { it.startsWith("http") } ?: return null
        val u = if (raw.startsWith("http://")) "https://" + raw.removePrefix("http://") else raw
        return u.takeIf { it.startsWith("https://") && it.length < 1000 && ' ' !in it }
    }

    private val TAG = Regex("<[^>]*>")
    private val SPACE = Regex("\\s+")
    private val ENTITIES = mapOf("&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'", "&nbsp;" to " ",
        "&#8217;" to "’", "&#8216;" to "‘", "&#8220;" to "“", "&#8221;" to "”", "&#8211;" to "–", "&#8212;" to "—", "&hellip;" to "…")

    /** HTML in a summary becomes plain text: tags dropped, common entities decoded, spaces folded. */
    fun clean(s: String?): String {
        var t = TAG.replace(s.orEmpty(), " ")
        ENTITIES.forEach { (k, v) -> t = t.replace(k, v) }
        t = Regex("&#(\\d{2,6});").replace(t) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        return SPACE.replace(t, " ").trim()
    }

    fun clip(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1).substringBeforeLast(' ').trimEnd() + "…"

    private val RFC = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH)
    private val RFC_ZONE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss zzz", Locale.ENGLISH)

    fun time(s: String): Long? = runCatching { ZonedDateTime.parse(s.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(s.trim(), RFC).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(s.trim(), RFC_ZONE).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli() }.getOrNull()
}
