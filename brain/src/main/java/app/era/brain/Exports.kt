package app.era.brain

import org.json.JSONArray
import org.json.JSONObject

/**
 * Your data exports (PLAN.md §5.1 source 5): Instagram's "Download your information" (JSON) and Google Takeout Chrome
 * history. Ported from the laptop's `parse_instagram_export` and `engine/exports.py`, tolerant of the export's shapes.
 * [files] maps a path inside the export to its bytes; unknown files and bad JSON are skipped.
 */
object Exports {
    const val MAX = 50_000
    /** One file is parsed at a time and must fit a phone's memory with its JSON tree (final review #6). */
    const val MAX_FILE_BYTES = 16L shl 20
    /** Web mail and chat pages: their titles can carry message subjects, so they are never imported. */
    private val PRIVATE_HOSTS = listOf("mail.google.com", "web.whatsapp.com", "outlook.live.com", "outlook.office.com", "outlook.office365.com",
        "mail.yahoo.com", "messenger.com", "web.telegram.org", "discord.com/channels", "teams.microsoft.com", "app.slack.com",
        "instagram.com/direct", "facebook.com/messages", "web.skype.com", "mail.proton.me")
    private const val IG = "com.instagram.android"
    private const val CHROME = "com.android.chrome"
    private val IG_URL = Regex("""^https?://(www\.)?instagram\.com/\S+""")
    private val HANDLE = Regex("""[\w.]{1,40}""")

    fun wanted(path: String): Boolean = kindOf(path.substringAfterLast('/').lowercase()) != null

    private fun kindOf(base: String): String? = when (base) {
        "saved_posts.json", "saved_collections.json" -> "saved"
        "liked_posts.json" -> "liked"
        "posts_viewed.json", "videos_watched.json" -> "viewed"
        "browserhistory.json" -> "visited"
        else -> null
    }

    fun read(files: Map<String, () -> ByteArray>, max: Int = MAX): List<Seen> {
        val out = ArrayList<Seen>()
        for ((path, bytes) in files) {
            if (out.size >= max) break
            val base = path.substringAfterLast('/').lowercase()
            val kind = kindOf(base) ?: continue
            val doc = runCatching { String(bytes(), Charsets.UTF_8).trim() }.getOrNull() ?: continue
            val json = runCatching { if (doc.startsWith("[")) JSONObject().put("x", JSONArray(doc)) else JSONObject(doc) }.getOrNull() ?: continue
            val room = max - out.size
            out += (if (kind == "visited") chrome(json) else instagram(json, kind, "collection" in base)).take(room)
        }
        return out
    }

    private fun chrome(j: JSONObject): List<Seen> {
        val a = j.optJSONArray("Browser History") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { e ->
            val url = e.optString("url").trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return@mapNotNull null
            val bare = url.substringAfter("://").removePrefix("www.").lowercase()
            if (PRIVATE_HOSTS.any { bare.startsWith(it) }) return@mapNotNull null
            val ts = e.optLong("time_usec", 0L) / 1000
            if (ts <= 0) return@mapNotNull null
            Seen("import", CHROME, "visited", Weights.STAYED_SHORT, ts, key = "import:$url", title = e.optString("title").trim().take(300).ifBlank { null }, url = url)
        }
    }

    private fun entries(j: JSONObject): List<JSONObject> {
        val a = j.keys().asSequence().map { j.opt(it) }.firstOrNull { it is JSONArray } as JSONArray? ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private class Fields(var href: String? = null, var ts: Long? = null, var name: String? = null, var author: String? = null)

    private fun fields(e: JSONObject): Fields {
        val f = Fields()
        fun take(k: String, v: JSONObject) {
            v.optString("href").takeIf { it.isNotBlank() }?.let { f.href = f.href ?: it }
            v.optLong("timestamp", 0L).takeIf { it > 0 }?.let { f.ts = f.ts ?: it }
            val value = v.optString("value").trim()
            if (value.isNotEmpty()) when (k.lowercase()) {
                "name", "collection name" -> f.name = f.name ?: value
                "author", "owner", "username" -> f.author = f.author ?: value
            }
        }
        e.optJSONObject("string_map_data")?.let { m -> m.keys().forEach { k -> m.optJSONObject(k)?.let { take(k, it) } } }
        e.optJSONArray("string_list_data")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.forEach { take("", it) } }
        e.optJSONArray("label_values")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.forEach { take(it.optString("label"), it) } }
        if (f.ts == null) e.optLong("timestamp", 0L).takeIf { it > 0 }?.let { f.ts = it }
        return f
    }

    private fun instagram(j: JSONObject, kind: String, collections: Boolean): List<Seen> {
        val weight = if (kind == "viewed") Weights.STAYED_SHORT else Weights.SAVE_OR_LIKE
        var current: String? = null
        val out = ArrayList<Seen>()
        for (e in entries(j)) {
            val f = fields(e)
            val title = e.optString("title").trim()
            if (collections && (title.equals("collection", true) || (f.name != null && f.href == null))) { current = (f.name ?: title).take(60); continue }
            val href = f.href?.takeIf { IG_URL.matches(it) }
            val author = (title.takeIf { it.isNotEmpty() && !it.equals("collection", true) } ?: f.author)?.takeIf { HANDLE.matches(it) }
            val ts = f.ts ?: continue
            if (href == null && author == null) continue
            out += Seen("import", IG, kind, weight, if (ts < 100_000_000_000L) ts * 1000 else ts, key = href?.let { "import:$it" },
                title = author?.let { "Instagram post by @$it" }, url = href, topics = listOfNotNull(current?.lowercase()), handles = listOfNotNull(author?.let { "@$it" }))
        }
        return out
    }
}
