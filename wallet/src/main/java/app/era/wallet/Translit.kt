package app.era.wallet

import java.text.Normalizer

/**
 * A small rule-based romaniser for Devanagari (ported from the desktop's privacy/translit.py), used for the Latin copy
 * of Hindi keywords ("खाना" → "khana") and for matching words across scripts and spellings. Not a general transliterator.
 */
object Translit {
    private val VOWELS = mapOf('अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ii", 'उ' to "u", 'ऊ' to "uu", 'ऋ' to "ri",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e")
    private val MATRAS = mapOf('ा' to "aa", 'ि' to "i", 'ी' to "ii", 'ु' to "u", 'ू' to "uu", 'ृ' to "ri",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e")
    private val CONSONANTS = mapOf('क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng", 'च' to "ch", 'छ' to "chh",
        'ज' to "j", 'झ' to "jh", 'ञ' to "ny", 'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n", 'त' to "t",
        'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n", 'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h", 'ळ' to "l")
    private val NUKTA_FORMS = mapOf('क' to "q", 'ख' to "kh", 'ग' to "g", 'ज' to "z", 'ड' to "r", 'ढ' to "rh", 'फ' to "f", 'य' to "y")
    private const val VIRAMA = '्'
    private const val NUKTA = '़'
    private val SIGNS = mapOf('ं' to "n", 'ँ' to "n", 'ः' to "h")
    private val DEVANAGARI = Regex("[\u0900-\u097F]")

    fun isDevanagari(s: String?) = s != null && DEVANAGARI.containsMatchIn(s)

    /**
     * Rough Latin rendering; Latin text passes through. With [readable], long vowels are written once ("khana", not
     * "khaanaa") and a word-final inherent vowel is dropped ("ram", not "rama"), as people type Hindi in Latin letters.
     */
    fun romanise(text: String, readable: Boolean = true): String {
        val t = Normalizer.normalize(text, Normalizer.Form.NFD)
        val out = StringBuilder()
        var i = 0
        while (i < t.length) {
            val ch = t[i]
            val base0 = CONSONANTS[ch]
            if (base0 != null) {
                var base = base0
                var j = i + 1
                if (j < t.length && t[j] == NUKTA) { base = NUKTA_FORMS[ch] ?: base; j++ }
                val next = t.getOrNull(j)
                when {
                    next != null && next in MATRAS -> { out.append(base).append(MATRAS[next]); j++ }
                    next == VIRAMA -> { out.append(base); j++ }
                    else -> {
                        val wordEnds = next == null || !(next in CONSONANTS || next in VOWELS || next in SIGNS)
                        val firstOfWord = i == 0 || t[i - 1] !in '\u0900'..'\u097F'
                        out.append(base); if (!(readable && wordEnds && !firstOfWord)) out.append('a')
                    }
                }
                i = j; continue
            }
            when {
                ch in VOWELS -> out.append(VOWELS[ch])
                ch in SIGNS -> out.append(SIGNS[ch])
                ch in '०'..'९' -> out.append('0' + (ch - '०'))
                ch == VIRAMA || ch == NUKTA -> {}
                else -> out.append(ch)
            }
            i++
        }
        var s = out.toString()
        if (readable) s = s.replace(Regex("aa+"), "a").replace(Regex("ii+"), "i").replace(Regex("uu+"), "u")
        return s
    }

    private val FOLDS = listOf("aa+" to "a", "ii+|ee+" to "i", "uu+|oo+" to "u", "w" to "v", "ph" to "f", "z" to "j", "q" to "k",
        "chh" to "ch", "([bcdfghjklmnpqrstvxyz])\\1" to "$1").map { Regex(it.first) to it.second }

    /** A key that compares alike across scripts and common spellings: "खाना", "khaana" and "Khana" all give "khan". */
    fun matchKey(s: String): String {
        var k = Normalizer.normalize(romanise(s, readable = false), Normalizer.Form.NFKD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .lowercase().replace(Regex("[^a-z0-9 ]+"), " ")
        for ((rx, rep) in FOLDS) k = rx.replace(k, rep)
        return k.split(' ').filter { it.isNotBlank() }.joinToString(" ") { w -> if (w.length > 2 && w.endsWith("a")) w.dropLast(1) else w }
    }
}
