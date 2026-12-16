package app.era.feed

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The only network code for public data (SYSTEM-DESIGN.md §5 "Data leaving the phone"): https only, to allow-listed
 * hosts only, redirects followed by hand so each hop is checked, no cookies, a generic user agent, nothing about you
 * in the request. Any other host is refused and reported through [refused] (counted, never logged with a path).
 */
class PublicFetcher(
    private val allowed: (String) -> Boolean = { it in Sources.HOSTS },
    private val refused: (String) -> Unit = {},
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    sealed class Result {
        data class Ok(val bytes: ByteArray, val url: String) : Result()
        data class Failed(val why: String) : Result()
    }

    fun get(url: String): Result {
        var u = url
        repeat(MAX_REDIRECTS + 1) {
            if (!u.startsWith("https://")) return Result.Failed("not https")
            val host = Sources.host(u)
            if (!allowed(host)) { refused(host); return Result.Failed("host not allowed: $host") }
            val c = runCatching { open(URL(u)) }.getOrElse { return Result.Failed(it.javaClass.simpleName) }
            try {
                c.instanceFollowRedirects = false
                c.useCaches = false
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.5")
                val code = runCatching { c.responseCode }.getOrElse { return Result.Failed(it.javaClass.simpleName) }
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: return Result.Failed("redirect without a location")
                    u = URL(URL(u), next).toString()
                    return@repeat
                }
                if (code != 200) return Result.Failed("HTTP $code")
                val out = ByteArrayOutputStream()
                c.inputStream.use { s ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = s.read(buf); if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) return Result.Failed("too large")
                    }
                }
                return Result.Ok(out.toByteArray(), u)
            } finally { c.disconnect() }
        }
        return Result.Failed("too many redirects")
    }

    companion object {
        const val MAX_REDIRECTS = 4
        const val MAX_BYTES = 3 * 1024 * 1024
        /** The same for every phone: says nothing about who is reading. */
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android) RSS reader"
    }
}
