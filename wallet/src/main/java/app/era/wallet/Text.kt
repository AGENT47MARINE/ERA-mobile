package app.era.wallet

import java.util.Locale

/** Text folding shared by every check: case, Devanagari digits, spaces and punctuation don't matter. */
object Text {
    private const val DEVA = "०१२३४५६७८९"

    fun asciiDigits(s: String): String = buildString(s.length) {
        for (c in s) { val i = DEVA.indexOf(c); append(if (i >= 0) '0' + i else c) }
    }

    private fun isMark(c: Char): Boolean = Character.getType(c).let {
        it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt()
    }

    /** Lower case, ASCII digits, letters, digits and vowel signs only. */
    fun norm(s: String?): String = asciiDigits(s ?: "").lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || isMark(it) }

    /** The value really appears in the document (at least 3 characters after folding). */
    fun grounded(value: String?, textNorm: String): Boolean = norm(value).let { it.length >= 3 && it in textNorm }

    /** A name written in parts ("Surname: NAIR … Given name: DIVYA"): every word is in the document. */
    fun wordsGrounded(value: String?, textNorm: String): Boolean {
        val words = (value ?: "").split(Regex("[\\s,]+")).map(::norm).filter { it.length >= 2 }
        return words.size >= 2 && words.all { it in textNorm }
    }

    val WORD_CHAR = Regex("[\\p{L}\\p{N}_]")
}
