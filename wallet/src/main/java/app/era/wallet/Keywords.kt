package app.era.wallet

import kotlin.math.pow

/**
 * Keywords for the Context Wallet, chosen by rules, not a model (PLAN.md §8A): terms that come back across your saves,
 * newest counting most, plus names (hashtags, handles, sites, capitalised names). Until the public feed arrives (M5)
 * there is no background corpus to say what is rare for everyone, so a stop-word list stands in for it.
 * Hindi keywords keep Devanagari and get a romanised copy.
 */
object Keywords {
    data class Doc(val id: String, val text: String, val ts: Long)

    private val STOP = """
        a about above after again against all also am an and any are as at be because been before being below between both but by can
        could did do does doing done down during each few for from further get got had has have having he her here hers him his how i if
        in into is it its itself just let like make many me more most much must my no nor not now of off on once only or other our ours out
        over own same she should so some such than that the their theirs them then there these they this those through to too under until
        up very was we were what when where which while who whom why will with would you your yours yourself one two three new best top
        way ways thing things day days time year years today week month really get gets going go see look watch read try use using used
        want need good great nice amazing love best via per vs etc http https www com org net html htm php amp utm source medium campaign
        reel reels post posts video videos share shared link links instagram youtube facebook twitter tweet status story stories shorts
        watch app page click here follow like comment subscribe channel igsh igshid fbclid gclid si feature com mobile index
        hai hain ka ki ke ko se me mein mera meri mere tera teri apna apni wala wali wale kya kab kaha kahan kaise kitna kitni kitne kaun
        kis aur nahi nahin tha thi the woh wo yeh ye jo jab tab abhi bhi toh to hi ho kar karo karna liye diya liya gaya gayi hua hui
        है हैं का की के को से में मेरा मेरी मेरे और नहीं था थी थे वह यह जो जब तब अभी भी तो ही हो कर करो करना लिए दिया लिया गया गई हुआ हुई एक पर इस उस
    """.trim().split(Regex("\\s+")).toSet()

    private val URL = Regex("""https?://([^\s/?#]+)([^\s]*)""")
    private val HASHTAG = Regex("""#[\p{L}\p{M}\p{N}_]{3,40}""")
    private val HANDLE = Regex("""(?<![\w.])@[A-Za-z0-9_.]{3,30}""")
    private val CAPS = Regex("""\b[A-Z][a-z]{2,}(?: [A-Z][a-z]{2,}){1,2}\b""")
    private val WORD = Regex("""[\p{L}\p{M}][\p{L}\p{M}\p{N}'’-]*""")

    data class Hit(val surface: String, val entity: Boolean)

    /** Candidate keys of one document (lower-case key → how it is written). */
    fun candidates(text: String): Map<String, Hit> {
        val out = linkedMapOf<String, Hit>()
        fun put(k: String, surface: String, entity: Boolean) { if (k !in out || entity) out[k] = Hit(surface, entity) }
        var body = text
        for (m in URL.findAll(text)) {
            val host = m.groupValues[1].lowercase().removePrefix("www.").removePrefix("m.")
            if (host.split('.').size >= 2 && host !in setOf("instagram.com", "youtube.com", "youtu.be", "facebook.com", "x.com", "twitter.com", "t.co", "bit.ly"))
                put(host, host, true)
            // a link's path often names its subject: "/goa-beach-cafes-guide"
            body = body.replace(m.value, " " + m.groupValues[2].replace(Regex("[/_\\-+.=?&]"), " ").replace(Regex("\\b[0-9a-zA-Z]{9,}\\b"), " ") + " ")
        }
        HASHTAG.findAll(body).forEach { put(it.value.lowercase(), it.value, true) }
        HANDLE.findAll(body).forEach { put(it.value.lowercase(), it.value, true) }
        CAPS.findAll(body).forEach { m -> if (m.value.split(' ').none { it.lowercase() in STOP }) put(m.value.lowercase(), m.value, true) }
        for (line in body.split(Regex("[\\n.!?;:|,()\\[\\]\"]+"))) {
            val words = WORD.findAll(line.replace(HASHTAG, " ").replace(HANDLE, " ")).map { it.value.trim('\'', '’', '-') }.toList()
            var prev: String? = null
            for (w in words) {
                val lw = w.lowercase()
                val keep = lw !in STOP && lw.any(Char::isLetter) &&
                    (if (Translit.isDevanagari(lw)) lw.count { it.isLetter() } >= 2 else lw.length >= 3)
                if (keep) {
                    put(lw, lw, false)
                    if (prev != null) put("$prev $lw", "$prev $lw", false)
                    prev = lw
                } else prev = null
            }
        }
        return out
    }

    /**
     * Ranks candidates by support: distinct documents that use them, each counting 0.5^(age / 90 days). Plain terms need
     * two documents; a name seen once is kept only while fresh (14 days, the 6 newest). A two-word keyword hides its
     * single words when they never appear without it.
     */
    fun mine(docs: List<Doc>, now: Long, cap: Int = 40): List<ContextLines.Learned> {
        data class Acc(var support: Double = 0.0, var docs: Int = 0, var newest: Long = 0, val ids: MutableList<String> = mutableListOf(), var hit: Hit? = null)
        val acc = linkedMapOf<String, Acc>()
        for (d in docs) for ((k, h) in candidates(d.text)) {
            val a = acc.getOrPut(k) { Acc() }
            val age = (now - d.ts).coerceAtLeast(0) / 86_400_000.0
            a.support += 0.5.pow(age / 90); a.docs++; a.newest = maxOf(a.newest, d.ts); a.ids += d.id
            if (a.hit == null || h.entity) a.hit = h
        }
        val fresh = acc.filter { (_, a) -> a.docs == 1 && a.hit!!.entity && now - a.newest <= 14 * 86_400_000L }
            .entries.sortedByDescending { it.value.newest }.take(6).map { it.key }.toSet()
        val kept = acc.filter { (k, a) -> a.docs >= 2 || k in fresh }
        val hidden = kept.keys.filter { k -> ' ' !in k && kept.any { (b, ab) -> ' ' in b && k in b.split(' ') && ab.docs >= kept.getValue(k).docs } }.toSet()
        return kept.filterKeys { it !in hidden }.map { (k, a) ->
            val score = a.support * (if (' ' in k) 1.3 else 1.0) * (if (a.hit!!.entity) 1.2 else 1.0)
            val surface = a.hit!!.surface
            ContextLines.Learned(surface, if (Translit.isDevanagari(surface)) Translit.romanise(surface) else null,
                Math.round(score * 100) / 100.0, a.ids.distinct().takeLast(12))
        }.sortedByDescending { it.weight }.take(cap)
    }
}
