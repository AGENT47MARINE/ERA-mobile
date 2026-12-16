package app.era.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTest {
    private val sql = JdbcSql.fresh()
    private var now = 1_000L
    private val ctx = ContextLines(sql) { now++ }
    private fun texts(f: String) = ctx.lines(f).map { it.text }
    private fun learned(vararg t: String) = t.map { ContextLines.Learned(it, weight = 1.0, evidence = listOf("save:1")) }

    @Test fun romanisedHindi() {
        assertEquals("khana", Translit.romanise("खाना"))
        assertEquals("ram", Translit.romanise("राम"))
        assertEquals("namaste", Translit.romanise("नमस्ते"))
        assertEquals(Translit.matchKey("खाना"), Translit.matchKey("Khaana"))
    }

    @Test fun yourWordsWin() {
        ctx.replaceLearned("keywords", learned("sourdough", "goa", "filter coffee"))
        val goa = ctx.lines("keywords").first { it.text == "goa" }
        ctx.edit(goa.id, "Goa trip in March")                       // editing makes it yours and locked
        val coffee = ctx.lines("keywords").first { it.text == "filter coffee" }
        ctx.delete(coffee.id)                                       // deleting leaves a tombstone
        ctx.replaceLearned("keywords", learned("sourdough", "goa", "filter coffee", "kombucha"))
        assertEquals(setOf("Goa trip in March", "sourdough", "kombucha"), texts("keywords").toSet())
        assertTrue(ctx.lines("keywords").first { it.text == "Goa trip in March" }.let { it.yours && it.locked })
        ctx.replaceLearned("keywords", learned("kombucha"))           // no longer supported: learned lines go, yours stay
        assertEquals(setOf("Goa trip in March", "kombucha"), texts("keywords").toSet())
    }

    @Test fun everyChangeCanBeUndone() {
        val id = ctx.add("goals", "Open a second shop")
        ctx.edit(id, "Open a second shop by summer")
        ctx.setPrivate(id, true)
        assertEquals("You made private: Open a second shop by summer", ctx.lastChange())
        ctx.delete(id)
        assertEquals("You deleted: Open a second shop by summer", ctx.lastChange())
        assertTrue(ctx.undo()); assertEquals(listOf("Open a second shop by summer"), texts("goals"))
        assertTrue(ctx.get(id)!!.private)
        assertTrue(ctx.undo()); assertFalse(ctx.get(id)!!.private)
        assertTrue(ctx.undo()); assertEquals(listOf("Open a second shop"), texts("goals"))
        assertFalse(ctx.isTombstoned("goals", "Open a second shop"))    // undoing the edit lifts its tombstone
        assertTrue(ctx.undo()); assertTrue(texts("goals").isEmpty())
        assertFalse(ctx.undo())
    }

    @Test fun keywordsComeBackAcrossSavesAndKeepTheirHindi() {
        val day = 86_400_000L; val t = 200 * day
        val docs = listOf(
            Keywords.Doc("save:1", "Best sourdough starter tips https://www.kingarthurbaking.com/recipes/sourdough-starter #sourdough", t - 3 * day),
            Keywords.Doc("save:2", "My sourdough starter finally rose! Blue Tokai coffee on the side", t - 2 * day),
            Keywords.Doc("save:3", "घर का खाना recipe, dal tadka with ghee", t - day),
            Keywords.Doc("save:4", "Weekend plan: dal tadka and घर का खाना for everyone", t),
            Keywords.Doc("save:5", "Note to self: call the plumber", t - 150 * day),
        )
        val k = Keywords.mine(docs, t)
        val words = k.map { it.text }
        assertTrue(words.toString(), "sourdough starter" in words && "dal tadka" in words)
        assertFalse("a two-word keyword hides its words", "starter" in words || "tadka" in words)
        assertTrue(words.toString(), "#sourdough" in words && "kingarthurbaking.com" in words && "Blue Tokai" in words)   // fresh names
        assertEquals("khana", k.first { it.text == "खाना" }.textAlt)
        assertFalse("the plumber", words.any { "plumber" in it })
        assertTrue(words.none { it in setOf("the", "best", "recipe", "https", "www") || it == "का" })
    }

    @Test fun packsPutRulesFirstAndStayInBudget() {
        ctx.add("rules", "Never suggest flights before 9 am")
        ctx.add("places", "Home is in Kothrud, Pune")
        ctx.add("about", "I run a home bakery")
        repeat(30) { ctx.add("goals", "Goal number $it with quite a lot of words to fill the budget") }
        val p = ContextPack.build(ContextPack.Purpose.ASK, "bakery in Pune", ctx.lines(), tokenBudget = 60)
        assertTrue(p.text, p.text.startsWith("Rules for ERA: Never suggest flights"))
        assertTrue(p.text, "Kothrud" in p.text && "home bakery" in p.text)
        assertTrue(p.text.length <= 60 * 4 + 40)
    }

    @Test fun theSummaryLeavesOutPrivateLinesAndTheVault() {
        ctx.add("about", "I run a home bakery")
        ctx.setPrivate(ctx.add("about", "I am saving for a flat"), true)
        sql.exec("INSERT INTO context_lines(family, text, origin, locked, private, weight, evidence, updated) VALUES ('commitments', 'Car insurance expires on 13 Dec 2026', 'learned', 0, 0, 1, '[]', 1)")
        val s = ContextPack.summary(ctx.lines())
        assertTrue(s, "home bakery" in s)
        assertFalse(s, "flat" in s || "insurance" in s)
        assertTrue(s.length <= 1500)
    }
}
