package app.era.wallet

/**
 * What Ask, Trees and Tasks are given of you (PLAN.md §8A context packs): your rules first, then the families the
 * purpose needs, then lines close to the request, within a token budget (about 4 characters a token). Vault values are
 * never in a line, so never in a pack. The caller logs the line ids it used, never their text.
 */
object ContextPack {
    enum class Purpose(val families: List<String>) {
        ASK(listOf("about", "people", "places", "goals", "commitments", "keywords")),
        TREES(listOf("goals", "taste", "trees", "keywords", "people", "places")),
        TASKS(listOf("about", "routines", "commitments", "places", "people", "goals")),
    }

    data class Pack(val text: String, val lineIds: List<Long>)

    fun build(purpose: Purpose, query: String?, lines: List<ContextLines.Line>, tokenBudget: Int = 600): Pack {
        val q = query?.let { Translit.matchKey(it).split(' ').filter { w -> w.length >= 3 }.toSet() } ?: emptySet()
        fun near(l: ContextLines.Line) = Translit.matchKey(l.text + " " + (l.textAlt ?: "")).split(' ').count { it in q }
        val rules = lines.filter { it.family == "rules" }
        val rest = lines.filter { it.family in purpose.families }
            .sortedWith(compareByDescending<ContextLines.Line> { near(it) }.thenBy { purpose.families.indexOf(it.family) }
                .thenByDescending { it.yours }.thenByDescending { it.weight })
        val budget = tokenBudget * 4
        val used = mutableListOf<ContextLines.Line>(); var size = 0
        for (l in rules + rest) {
            val cost = l.text.length + 4
            if (size + cost > budget) { if (l.family == "rules") continue else break }
            used += l; size += cost
        }
        val text = used.groupBy { it.family }.entries.sortedBy { (f, _) -> if (f == "rules") -1 else purpose.families.indexOf(f) }
            .joinToString("\n") { (f, ls) -> "${ContextLines.family(f)?.label ?: f}: " + ls.joinToString("; ") { it.text } }
        return Pack(text, used.map { it.id })
    }

    /**
     * About 1,500 characters to paste into another AI app (PLAN.md §8A export). Leaves out private lines, the
     * commitments taken from your vault, and of course the vault itself.
     */
    fun summary(lines: List<ContextLines.Line>, maxChars: Int = 1500): String {
        val sb = StringBuilder("About me (from my ERA Context Wallet):\n")
        for (f in ContextLines.FAMILIES.filter { it.key !in setOf("commitments", "trees") }) {
            val ls = lines.filter { it.family == f.key && !it.private }
            if (ls.isEmpty()) continue
            val sep = if (f.key == "keywords") ", " else "; "
            val head = "${f.label}: "
            if (sb.length + head.length + 20 > maxChars) break
            sb.append(head)
            var first = true
            for (l in ls) {
                val piece = (if (first) "" else sep) + l.text
                if (sb.length + piece.length + 1 > maxChars) break
                sb.append(piece); first = false
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }
}
