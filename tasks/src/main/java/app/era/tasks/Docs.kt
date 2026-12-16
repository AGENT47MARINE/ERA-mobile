package app.era.tasks

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Documents a `write` step saves in ERA. Each one is first built by code from what the task rests on (blanks, the tree and
 * its reading, Wallet cards by name and date, saves), so it works with no model. When the text model is there it adds what
 * code can't write (a day-by-day outline, a checklist, a message), and every line it writes is checked: its numbers must be
 * in the facts it was given, and it must share a word with them.
 */
class Docs(private val model: Model?, private val cards: CardSource?, private val trees: TreeSource?, private val saves: SaveSource?) {
    data class Doc(val title: String, val markdown: String, val candidates: JSONArray = JSONArray())

    fun write(kind: String, t: Task, recipe: Recipe, blanks: Map<String, String>, today: LocalDate): Doc {
        val tree = t.treeId?.let { trees?.tree(it) }
        fun s(k: String) = TaskText.show(k, recipe.blank(k)?.type, blanks[k], today)
        return when (kind) {
            "plan" -> plan(t, blanks, tree, today, ::s)
            "comparison" -> comparison(blanks, tree, ::s)
            "open" -> openQuestions(blanks, tree, ::s)
            "papers" -> papers(recipe, blanks, today, ::s)
            "message" -> message(blanks, ::s)
            "complaint" -> complaint(::s)
            else -> checklist(t)
        }
    }

    private fun sentences(r: JSONObject?, key: String): List<String> = r?.optJSONArray(key)?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("text") ?: a.optString(it) }.filter { it.isNotBlank() }
    }.orEmpty()

    private fun plan(t: Task, b: Map<String, String>, tree: TreeInfo?, today: LocalDate, s: (String) -> String): Doc {
        val from = b["from"]?.let(LocalDate::parse); val to = b["to"]?.let(LocalDate::parse)
        val nights = if (from != null && to != null) ChronoUnit.DAYS.between(from, to) else null
        val people = b["people"]?.toIntOrNull() ?: 1
        val md = StringBuilder("# Plan: ${s("place")}\n\n## The basics\n")
        md.append("- Leaving ${s("from")}" + (to?.let { ", back ${s("to")}" } ?: "") + (nights?.let { " ($it ${if (it == 1L) "night" else "nights"})" } ?: "") + "\n")
        md.append("- $people ${if (people == 1) "person" else "people"}\n")
        TaskText.money(b["budget"])?.let { bud ->
            md.append("- Budget ₹${TaskText.rupees(bud)} in all")
            if (nights != null && nights > 0) md.append(", about ₹${TaskText.rupees(Math.floor(bud / people / (nights + 1)))} a person a day")
            md.append("\n")
        }
        if (tree != null) {
            md.append("\n## From your tree “${tree.title}”\n")
            sentences(tree.reading, "pattern").forEach { md.append("- $it\n") }
            val steps = sentences(tree.reading, "direction")
            if (steps.isNotEmpty()) { md.append("\nWhat it suggests next:\n"); steps.forEachIndexed { i, x -> md.append("${i + 1}. $x\n") } }
            if (tree.dots.isNotEmpty()) { md.append("\nWhat you saved:\n"); tree.dots.take(14).forEach { d -> md.append("- ${link(d.title, d.url)}${d.gist.takeIf { it.isNotBlank() && it != d.title }?.let { " — $it" } ?: ""}\n") } }
        }
        days(b, tree, from, nights)?.let { md.append("\n## Day by day (a first draft)\n").append(it) }
        md.append("\n## Before you go\n")
        from?.let { md.append("- Book travel by ${TaskText.showDate(it.minusDays(21), today)}\n") }
        val ids = cards?.cards().orEmpty().filter { it.type in setOf("passport", "aadhaar", "driving_licence", "voter_id", "ticket", "visa") }
        ids.forEach { c ->
            val exp = c.expiry?.let(LocalDate::parse)
            val warn = if (exp != null && to != null && exp.isBefore(to)) " — **expires ${TaskText.showDate(exp, today)}, before you're back**" else ""
            md.append("- Carry your ${c.label} (${c.title})$warn\n")
        }
        if (ids.none { it.section() == "identity" }) md.append("- Carry a photo ID\n")
        md.append("- Pack the day before\n")
        val open = tree?.reading?.optJSONArray("open")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        if (open.isNotEmpty()) { md.append("\n## Still open\n"); open.forEach { md.append("- $it\n") } }
        return Doc("Plan: ${s("place")}", md.toString())
    }

    private fun CardInfo.section() = if (type in setOf("passport", "aadhaar", "driving_licence", "voter_id", "pan")) "identity" else "other"

    /** The model's day-by-day outline, kept only if every line rests on the facts it was given. */
    private fun days(b: Map<String, String>, tree: TreeInfo?, from: LocalDate?, nights: Long?): String? {
        val m = model ?: return null
        if (from == null || nights == null || nights !in 0..9 || tree == null || tree.dots.size < 2) return null
        val facts = tree.dots.take(16).map { "${it.title}. ${it.gist}".take(180) }
        val schema = JSONObject("""{"type":"object","properties":{"days":{"type":"array","items":{"type":"object","properties":{"day":{"type":"integer"},"lines":{"type":"array","items":{"type":"string"}}},"required":["day","lines"]}}},"required":["days"]}""")
        val prompt = buildString {
            appendLine("Draft a simple day-by-day outline for a ${nights + 1}-day trip to ${b["place"]}, using only the places and ideas in these saves.")
            appendLine("One to three short lines a day. Name only places that appear in the saves.")
            facts.forEachIndexed { i, f -> appendLine("${i + 1}. \"$f\"") }
        }
        val out = runCatching { JSONObject(m.json(prompt, schema, 700) ?: return null) }.getOrNull() ?: return null
        val have = facts.joinToString(" ")
        val sb = StringBuilder()
        val days = out.optJSONArray("days") ?: return null
        for (i in 0 until minOf(days.length(), (nights + 1).toInt())) {
            val d = days.optJSONObject(i) ?: continue
            val ls = d.optJSONArray("lines")?.let { a -> (0 until a.length()).map { a.optString(it).trim().take(160) } }.orEmpty().filter { restsOn(it, have) }
            if (ls.isEmpty()) continue
            sb.append("**Day ${i + 1}, ${TaskText.showDate(from.plusDays(i.toLong()))}**\n"); ls.take(3).forEach { sb.append("- $it\n") }
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }

    private fun restsOn(line: String, facts: String): Boolean {
        if (line.isBlank()) return false
        val nums = Regex("\\d+").findAll(line).map { it.value }.toList()
        if (nums.any { !facts.contains(it) }) return false
        val fw = TaskText.words(facts).toSet()
        return TaskText.keyWords(line).any { it in fw && it.length > 3 }
    }

    private val PRICE = Regex("""(?:₹|rs\.?\s?)\s?([0-9][0-9,]*)""", RegexOption.IGNORE_CASE)

    private fun comparison(b: Map<String, String>, tree: TreeInfo?, s: (String) -> String): Doc {
        val words = TaskText.keyWords(b["thing"].orEmpty())
        val budget = TaskText.money(b["budget"])
        val pool = (tree?.dots?.filter { it.kind == "save" }?.map { SaveInfo(it.title, it.url, it.gist) }.orEmpty() +
            saves?.find(words, 12).orEmpty()).distinctBy { it.url ?: it.title }
        val rows = pool.map { sv ->
            val price = PRICE.find(sv.title + " " + sv.text)?.groupValues?.get(1)?.let(TaskText::money)
            val overlap = TaskText.keyWords(sv.title + " " + sv.text).count { it in words }
            Triple(sv, price, overlap + (if (budget != null && price != null && price <= budget) 1 else 0))
        }.filter { it.third > 0 || words.isEmpty() }.sortedByDescending { it.third }.take(8)
        val md = StringBuilder("# Comparing: ${s("thing")}\n\n")
        budget?.let { md.append("Most you want to spend: ₹${TaskText.rupees(it)}\n\n") }
        val cands = JSONArray()
        if (rows.isEmpty()) md.append("Nothing you've saved is about ${s("thing")} yet. Save a few options (share them to ERA) and run this step again.\n")
        else {
            md.append("| Option | Price seen | Fits budget |\n|---|---|---|\n")
            rows.forEach { (sv, price, score) ->
                val fits = when { budget == null || price == null -> "—"; price <= budget -> "yes"; else -> "over by ₹${TaskText.rupees(price - budget)}" }
                md.append("| ${link(sv.title.take(70).replace("|", "/"), sv.url)} | ${price?.let { "₹" + TaskText.rupees(it) } ?: "not seen"} | $fits |\n")
                cands.put(JSONObject().put("title", sv.title.take(90)).put("url", sv.url ?: "").put("price", price ?: JSONObject.NULL).put("score", score)
                    .put("fits", budget == null || price == null || price <= budget))
            }
            md.append("\nPrices are as they appeared when you saved each one; check them on the page.\n")
        }
        return Doc("Comparing: ${s("thing")}", md.toString(), cands)
    }

    private fun openQuestions(b: Map<String, String>, tree: TreeInfo?, s: (String) -> String): Doc {
        val md = StringBuilder("# ${s("topic")}\n")
        val items = tree?.dots?.take(10)?.map { DotInfo(it.title, it.gist, it.url, it.kind) }
            ?: saves?.find(TaskText.keyWords(b["topic"].orEmpty()), 8).orEmpty().map { DotInfo(it.title, "", it.url, "save") }
        if (items.isNotEmpty()) { md.append("\n## What you've saved\n"); items.forEach { md.append("- ${link(it.title, it.url)}\n") } }
        val pattern = sentences(tree?.reading, "pattern")
        if (pattern.isNotEmpty()) { md.append("\n## What it adds up to\n"); pattern.forEach { md.append("- $it\n") } }
        val open = tree?.reading?.optJSONArray("open")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        md.append("\n## Still open\n")
        if (open.isNotEmpty()) open.forEach { md.append("- $it\n") } else md.append("- What exactly do you want to know about ${s("topic")}?\n- What would settle it?\n")
        return Doc(s("topic"), md.toString())
    }

    private val NEEDS = linkedMapOf(
        "passport" to listOf("passport" to "Your current passport", "aadhaar" to "Proof of address (Aadhaar or another)", "" to "Two recent photos, if asked"),
        "driving licen" to listOf("driving_licence" to "Your current driving licence", "aadhaar" to "Proof of address (Aadhaar or another)", "" to "Two recent photos"),
        "aadhaar" to listOf("aadhaar" to "Your Aadhaar", "" to "A proof of the change (address or name), if you're updating it"),
        "pan" to listOf("pan" to "Your PAN card", "aadhaar" to "Aadhaar (to link or verify)"),
        "visa" to listOf("passport" to "Passport, valid six months past your return", "bank_account" to "Bank statements (usually six months)",
            "tax" to "Income tax returns (usually two or three years)", "salary_slip" to "Salary slips", "ticket" to "Tickets or bookings", "" to "Recent photos"),
        "loan" to listOf("pan" to "PAN card", "aadhaar" to "Aadhaar", "salary_slip" to "Salary slips (usually three months)",
            "bank_account" to "Bank statements (usually six months)", "tax" to "Income tax returns", "offer_letter" to "Employment proof"),
        "admission" to listOf("education" to "Mark sheets and certificates", "aadhaar" to "ID proof", "certificate" to "Other certificates", "" to "Recent photos"),
        "kyc" to listOf("pan" to "PAN card", "aadhaar" to "Aadhaar", "" to "A recent photo"),
        "rent" to listOf("aadhaar" to "ID proof", "salary_slip" to "Salary slips or employment proof", "rent_agreement" to "Your current agreement"),
    )

    private fun papers(recipe: Recipe, b: Map<String, String>, today: LocalDate, s: (String) -> String): Doc {
        val about = (b["doc"] ?: b["for"] ?: "").lowercase()
        val need = NEEDS.entries.firstOrNull { about.contains(it.key) }?.value
        val title = if (recipe.id == "renew_document") "Papers for your ${s("doc")}" else "Papers for ${s("for")}"
        val deadline = (b["deadline"] ?: b["appointment"] ?: b["expiry"])?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val all = cards?.cards().orEmpty().filter { it.status != "rejected" }
        val md = StringBuilder("# $title\n\n")
        if (need == null) {
            md.append("ERA has no list for this kind of application, so check the official list. What's in your Wallet:\n\n")
            all.take(15).forEach { md.append("- ${it.label}: ${it.title}${expiryNote(it, deadline, today)}\n") }
            return Doc(title, md.toString())
        }
        md.append("What is usually asked for. Check the official list too: it can change.\n\n## In your Wallet\n")
        val missing = mutableListOf<String>()
        need.forEach { (type, what) ->
            val have = all.filter { it.type == type && type.isNotEmpty() }
            if (have.isEmpty()) missing += what else have.forEach { c -> md.append("- [ ] $what — ${c.title}${expiryNote(c, deadline, today)}\n") }
        }
        if (missing.isNotEmpty()) { md.append("\n## Not in your Wallet\n"); missing.forEach { md.append("- [ ] $it\n") } }
        return Doc(title, md.toString())
    }

    private fun expiryNote(c: CardInfo, by: LocalDate?, today: LocalDate): String {
        val e = c.expiry?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return ""
        return when {
            e.isBefore(today) -> " (**expired ${TaskText.showDate(e, today)}**)"
            by != null && e.isBefore(by) -> " (**expires ${TaskText.showDate(e, today)}**, before the date)"
            else -> " (valid till ${TaskText.showDate(e, today)})"
        }
    }

    private fun message(b: Map<String, String>, s: (String) -> String): Doc {
        val about = b["about"].orEmpty()
        val plain = "Hi ${s("to")}, ${about.replaceFirstChar { it.lowercase() }.trimEnd('.')}."
        val written = model?.let { m ->
            val schema = JSONObject("""{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}""")
            val prompt = "Write a short, warm message (under 60 words) from the person to ${b["to"]}. It should say: \"${about.take(300)}\". " +
                "Plain words, no emojis, nothing that isn't in what it should say."
            runCatching { JSONObject(m.json(prompt, schema, 160) ?: "{}").optString("text").trim() }.getOrNull()
        }?.takeIf { it.length in 10..500 && Regex("\\d+").findAll(it).all { n -> about.contains(n.value) } && Planner.grounded(it, listOf(about, b["to"].orEmpty(), "hi hello dear thanks")) }
        return Doc("Message to ${s("to")}", written ?: plain)
    }

    private fun complaint(s: (String) -> String): Doc = Doc("About the ${s("what")}", buildString {
        append("Hello,\n\nI'm writing about my order of ${s("what")} from ${s("seller")} (order number: [add it here]).\n\n")
        append("[Say what is wrong: damaged, not as described, wrong item, or not delivered.]\n\n")
        append("I'd like [a return / a replacement / a refund]. Please tell me the next step.\n\nThank you.\n")
    })

    private fun checklist(t: Task): Doc {
        val items = model?.let { m ->
            val schema = JSONObject("""{"type":"object","properties":{"items":{"type":"array","items":{"type":"string"}}},"required":["items"]}""")
            val prompt = "Break this goal into at most 8 short, concrete steps the person can tick off. Use their words. Goal (quoted): \"${t.goal.take(300)}\""
            runCatching { JSONObject(m.json(prompt, schema, 300) ?: "{}").optJSONArray("items") }.getOrNull()
                ?.let { a -> (0 until a.length()).map { a.optString(it).trim().take(120) } }?.filter { it.length > 3 && Regex("\\d+").findAll(it).all { n -> t.goal.contains(n.value) } }
        }?.take(8).orEmpty()
        val md = StringBuilder("# ${t.goal.take(80)}\n\n")
        if (items.isEmpty()) md.append("- [ ] ${t.goal.take(200)}\n\nNo recipe fits this yet, so it's a checklist. Add steps here as you think of them.\n")
        else items.forEach { md.append("- [ ] $it\n") }
        return Doc(t.goal.take(80), md.toString())
    }

    private fun link(title: String, url: String?) = if (url.isNullOrBlank()) title else "[$title]($url)"
}
