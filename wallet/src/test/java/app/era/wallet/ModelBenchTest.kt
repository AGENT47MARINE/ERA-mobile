package app.era.wallet

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Laptop comparison of text models (PLAN.md §7), run by hand, skipped otherwise:
 *  - ERA_BENCH_DUMP=<dir> [ERA_BENCH_CAPTIONS=<captions.json>] writes the app's own prompts and schemas (wallet.jsonl, saves.jsonl).
 *  - ERA_BENCH_GRADE=<dir with wallet.out.jsonl / saves.out.jsonl> grades the replies with the app's own checks
 *    (Verifier.finalize, SaveCards.fromModel) and writes grade.json there.
 * Only synthetic documents and made-up captions are used.
 */
class ModelBenchTest {
    private val docs: JSONArray = JSONArray(javaClass.classLoader!!.getResource("synthetic-documents.json")!!.readText())
    private val today: LocalDate = LocalDate.of(2026, 12, 15)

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

    private fun captions(): JSONArray = JSONObject(File(System.getenv("ERA_BENCH_CAPTIONS")!!).readText()).getJSONArray("items")

    @Test fun dump() {
        val dir = System.getenv("ERA_BENCH_DUMP"); assumeTrue(dir != null)
        File(dir!!).mkdirs()
        File(dir, "wallet.jsonl").bufferedWriter().use { w ->
            for (i in 0 until docs.length()) {
                val d = docs.getJSONObject(i)
                w.write(JSONObject().put("id", "w${d.getInt("id")}").put("prompt", FillPrompt.prompt("document-%02d.pdf".format(i + 1), d.getString("text")))
                    .put("schema", FillPrompt.SCHEMA).put("max_tokens", 700).toString()); w.newLine()
            }
        }
        if (System.getenv("ERA_BENCH_CAPTIONS") != null) File(dir, "saves.jsonl").bufferedWriter().use { w ->
            val c = captions()
            for (i in 0 until c.length()) {
                val it = c.getJSONObject(i)
                w.write(JSONObject().put("id", it.getString("id")).put("prompt", SaveCards.prompt(mapOf("caption" to it.getString("caption")), it.getString("from"), today))
                    .put("schema", SaveCards.SCHEMA).put("max_tokens", 450).toString()); w.newLine()
            }
        }
    }

    private fun replies(f: File): Map<String, JSONObject> = if (!f.isFile) emptyMap() else
        f.readLines().filter { it.isNotBlank() }.map { JSONObject(it) }.associateBy { it.getString("id") }

    @Test fun grade() {
        val dir = System.getenv("ERA_BENCH_GRADE"); assumeTrue(dir != null)
        val out = JSONObject()
        val w = replies(File(dir!!, "wallet.out.jsonl"))
        if (w.isNotEmpty()) {
            var kept = 0; var right = 0; var known = 0; var cards = 0; var typeOk = 0; var important = 0; var falseCards = 0; var distractors = 0
            var parsed = 0; var hindiKnown = 0; var hindiRight = 0
            val wrong = JSONArray()
            for (i in 0 until docs.length()) {
                val d = docs.getJSONObject(i)
                val r = w["w${d.getInt("id")}"] ?: continue
                val text = d.getString("text"); val truth = d.getJSONObject("truth")
                val reading = r.optString("out").takeIf { it.isNotBlank() }?.let { FillPrompt.parse(it, "bench") }
                if (reading != null) parsed++
                val card = reading?.let { Verifier.finalize(it, text).card }
                val hindi = d.optString("lang") == "hi"
                if (d.getBoolean("important")) {
                    important++; known += truth.length(); if (hindi) hindiKnown += truth.length()
                    if (card != null) { cards++; if (card.type == d.getString("type")) typeOk++ else wrong.put("#${d.getInt("id")} type ${card.type} vs ${d.getString("type")}") }
                    else wrong.put("#${d.getInt("id")} ${d.getString("type")}: no card")
                } else {
                    distractors++
                    if (card != null) { falseCards++; wrong.put("#${d.getInt("id")} look-alike became ${card.type}") }
                }
                card?.fields?.forEach { (f, v) ->
                    kept++
                    if (correct(f, v, truth.opt(f))) { right++; if (hindi) hindiRight++ } else wrong.put("#${d.getInt("id")} $f wrong")
                }
            }
            out.put("wallet", JSONObject().put("docs", w.size).put("parsed", parsed).put("field_precision", right.toDouble() / maxOf(1, kept))
                .put("field_recall", right.toDouble() / maxOf(1, known)).put("hindi_field_recall", hindiRight.toDouble() / maxOf(1, hindiKnown))
                .put("cards", cards).put("important", important).put("type_right", typeOk).put("false_cards", falseCards).put("distractors", distractors)
                .put("kept", kept).put("right", right).put("known", known).put("wrong", wrong))
        }
        val s = replies(File(dir, "saves.out.jsonl"))
        if (s.isNotEmpty() && System.getenv("ERA_BENCH_CAPTIONS") != null) {
            val c = captions()
            val byLang = mutableMapOf<String, IntArray>()   // lang -> [items, cards, kind right]
            var fieldsKnown = 0; var fieldsRight = 0; var fieldsKept = 0; var fieldsWrong = 0
            val notes = JSONArray()
            for (i in 0 until c.length()) {
                val it = c.getJSONObject(i)
                val r = s[it.getString("id")] ?: continue
                val lang = it.getString("lang"); val row = byLang.getOrPut(lang) { IntArray(3) }
                row[0]++
                val sources = mapOf("caption" to it.getString("caption"))
                val m = r.optString("out").takeIf { x -> x.isNotBlank() }?.let { x -> SaveCards.fromModel(x, sources, "bench") }
                if (m == null) { notes.put("${it.getString("id")}: no card"); continue }
                row[1]++
                val kinds = it.getJSONArray("kind").let { a -> (0 until a.length()).map(a::getString) }
                if (m.kind in kinds) row[2]++ else notes.put("${it.getString("id")}: kind ${m.kind} vs $kinds")
                fieldsKept += m.fields.size
                val want = mapOf("city" to it.optString("city"), "price" to it.optString("price"), "event_date" to it.optString("event_date"), "deadline" to it.optString("deadline"))
                    .filterValues { v -> v.isNotBlank() }
                for ((f, v) in want) {
                    fieldsKnown++
                    val got = m.fields[f]?.value.orEmpty()
                    val ok = when (f) { "price" -> digits(got).isNotEmpty() && digits(got) == digits(v); "city" -> Text.norm(got).let { g -> g.isNotEmpty() && (g in Text.norm(v) || Text.norm(v) in g) }; else -> got == v }
                    if (ok) fieldsRight++ else notes.put("${it.getString("id")}: $f '${got}' vs '$v'")
                }
                for ((f, fv) in m.fields) if (f in want.keys && want[f] != null) Unit else if (f in setOf("price", "event_date", "deadline") && f !in want) { fieldsWrong++; notes.put("${it.getString("id")}: extra $f '${fv.value}'") }
                notes.put("${it.getString("id")} title: ${m.title}")
            }
            val langs = JSONObject(); byLang.forEach { (k, v) -> langs.put(k, JSONObject().put("items", v[0]).put("cards", v[1]).put("kind_right", v[2])) }
            out.put("saves", JSONObject().put("by_lang", langs).put("fields_known", fieldsKnown).put("fields_right", fieldsRight)
                .put("fields_kept", fieldsKept).put("unasked_dates_prices", fieldsWrong).put("notes", notes))
        }
        File(dir, "grade.json").writeText(out.toString(2))
    }
}
