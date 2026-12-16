package app.era.wallet

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules reader and the checks on the desktop's 64 synthetic documents (made-up people and numbers, 10 in Hindi,
 * 12 look-alikes). Graded as the desktop grades (engine/wallet_eval.py). The rules were written while looking at
 * these templates, so these numbers are optimistic: real documents will score lower, which is why every rules card
 * is "Check" until you confirm it.
 */
class SyntheticDocumentsTest {
    private val docs: JSONArray = JSONArray(javaClass.classLoader!!.getResource("synthetic-documents.json")!!.readText())

    private fun digits(s: String) = s.replace(Regex("""[.,]00\b"""), "").filter(Char::isDigit)

    private fun correct(field: String, pred: String, truth: Any?): Boolean {
        if (pred.isBlank() || truth == null) return false
        val options = if (truth is JSONArray) (0 until truth.length()).map { truth.getString(it) } else listOf(truth.toString())
        return options.any { t ->
            when {
                field in Dates.DATE_FIELDS -> Dates.iso(pred) == t
                field == "amount" -> digits(pred).isNotEmpty() && digits(pred) == digits(t)
                else -> {
                    val a = Text.norm(pred); val b = Text.norm(t)
                    a == b || (a.length >= 4 && b.length >= 4 && (a in b || b in a) && minOf(a.length, b.length).toDouble() / maxOf(a.length, b.length) >= 0.5)
                }
            }
        }
    }

    @Test fun rulesReaderOnSyntheticDocuments() {
        var kept = 0; var right = 0; var known = 0; var cards = 0; var typeOk = 0; var important = 0; var falseCards = 0; var distractors = 0
        val wrong = mutableListOf<String>()
        for (i in 0 until docs.length()) {
            val d = docs.getJSONObject(i)
            val text = d.getString("text"); val truth: JSONObject = d.getJSONObject("truth")
            val card = Verifier.finalize(RuleReader.read(text), text).card
            if (d.getBoolean("important")) {
                important++; known += truth.length()
                if (card != null) { cards++; if (card.type == d.getString("type")) typeOk++ else wrong += "#${d.getInt("id")} type ${card.type} ≠ ${d.getString("type")}" }
                else wrong += "#${d.getInt("id")} ${d.getString("type")}: no card"
            } else {
                distractors++
                if (card != null) { falseCards++; wrong += "#${d.getInt("id")} look-alike became ${card.type}" }
            }
            card?.fields?.forEach { (f, v) ->
                kept++
                if (correct(f, v, truth.opt(f))) right++ else wrong += "#${d.getInt("id")} ${d.opt("type")} $f='$v' truth=${truth.opt(f)}"
            }
            for (f in truth.keys()) if (card?.get(f) == null) wrong += "#${d.getInt("id")} ${d.opt("type")} missed $f=${truth.get(f)}"
        }
        val precision = right.toDouble() / kept; val recall = right.toDouble() / known
        println("Rules reader on ${docs.length()} synthetic documents: field precision %.3f (%d/%d), field recall %.3f (%d/%d), cards %d/%d (type right %d), look-alike cards %d/%d"
            .format(precision, right, kept, recall, right, known, cards, important, typeOk, falseCards, distractors))
        wrong.forEach(::println)
        assertEquals("look-alikes must make no card", 0, falseCards)
        assertTrue("field precision $precision", precision >= 0.95)
        assertTrue("field recall $recall", recall >= 0.85)
        assertTrue("cards with the right type $typeOk/$important", typeOk >= important - 2)
    }
}
