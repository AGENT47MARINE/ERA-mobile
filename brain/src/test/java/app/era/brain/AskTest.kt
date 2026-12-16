package app.era.brain

import app.era.wallet.CardView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import app.era.trees.CachedVectors
import app.era.trees.EmbeddingTable
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Synthetic library only. */
class AskTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = Library.NOW
    private val day = Library.DAY

    /** A reel you saw on Instagram (as M4 will record it): an item and a seen event. */
    private fun seen(sql: JdbcSql, title: String, text: String, handle: String, at: Long, url: String) {
        sql.exec("INSERT INTO items(app, item_key, url, handle, title, card_text, first_seen, last_seen) VALUES ('instagram', ?, ?, ?, ?, ?, ?, ?)",
            "ig:$url", url, handle, title, text, at, at)
        val id = sql.lastId()
        sql.exec("INSERT INTO events(ts, app, surface, kind, item_id, dwell_ms, weight, source, slot) VALUES (?, 'instagram', 'reels', 'viewed', ?, 9000, 0.4, 'a11y', 0)", at, id)
    }

    private fun setup(): Pair<JdbcSql, Map<String, Long>> {
        val sql = JdbcSql.fresh()
        val ids = Library.fill(sql, Library.GOA to 1, Library.GUITAR to 12, Library.OTHER to 20)
        seen(sql, "Hidden café in Assagao", "A tiny garden café in Assagao, north Goa, with filter coffee and banana bread.", "@goafoodtrail",
            now - 2 * day, "https://www.instagram.com/reel/abc123/")
        seen(sql, "Leg day routine", "Squats, lunges and deadlifts for leg day at the gym.", "@liftwithme", now - 3 * day, "https://www.instagram.com/reel/def456/")
        return sql to ids
    }

    private fun ask(sql: JdbcSql, model: AskModel? = null, cards: List<CardView> = emptyList(), g: Ask.Gates = Ask.Gates(vault = cards.isNotEmpty(), context = true)) =
        Ask(sql, zone, { now }, { g }, { cards }, model)

    /** M6C (R9.4): with the pinned embedding table, when it is on this laptop (skipped elsewhere). */
    @Test fun meaningFromTheEmbeddingTable() {
        val file = listOfNotNull(System.getenv("ERA_EMBED_TABLE"), System.getenv("LOCALAPPDATA")?.let { "$it/ERA-models/${EmbeddingTable.FILE}" })
            .map(::File).firstOrNull { it.isFile }
        assumeTrue("embedding table not on this machine", file != null)
        val table = CachedVectors(EmbeddingTable.open(file!!))
        val (sql, _) = setup()
        val a = Ask(sql, zone, { now }, { Ask.Gates() }, { emptyList() }, null) { table }
        val r = a.ask("cheap beach stays")
        // among the three shown; second today, behind "Agonda beach stays calm", while words and meaning have equal votes
        assertTrue(r.text, r.sources.take(3).any { it.title.startsWith("Goa in March: Palolem beach huts") })
        assertTrue(r.steps.any { "by meaning" in it })
        // no word in common: meaning lets these through as "closest", never as "this is it" (MEANING_MAX < SURE)
        for (q in listOf("सस्ते बीच वाले कमरे", "sasta beach wala hotel")) {
            val h = a.ask(q)
            assertTrue("$q -> ${h.text}", h.sources.count { it.title.contains("Goa") && it.title.contains("beach") } >= 2)
            assertTrue(h.confidence != "high")
        }
        // from Hindi, with no word in common, the meaning list alone reaches the Goa beach saves
        val u = Understand.read("सस्ते बीच वाले कमरे", now, zone)
        val hits = a.gather(u, a.pool(u, Ask.Gates(), now)).filter { "meaning" in it.why }
        assertTrue(hits.take(5).count { it.s.title.contains("Goa") && it.s.title.contains("beach") } >= 2)
    }

    @Test fun understandsTimeAppAndTopic() {
        val u = Understand.read("that reel about the Goa café last week", now, zone)
        assertEquals(listOf("Goa", "café"), u.terms)
        assertEquals("instagram", u.app); assertEquals("reel", u.kind); assertEquals("last week", u.window?.words)
        assertEquals("find", u.intent)
        assertEquals("recall", Understand.read("what did I save yesterday?", now, zone).intent)
        assertEquals("count", Understand.read("how many reels did I save this month", now, zone).intent)
        assertEquals("in the last 3 days", Understand.window("in the last 3 days", now, zone)?.words)
        assertEquals("last week", Understand.window("pichhle hafte wala reel", now, zone)?.words)
        assertTrue(Understand.grounded("guitar", "my guitar notes") && !Understand.grounded("piano", "my guitar notes"))
    }

    @Test fun visualMemorySearchFindsTheReel() {
        val (sql, _) = setup()
        val a = ask(sql).ask("that reel about the Goa café I saw this week")
        println("${a.text} | ${a.steps}")
        assertEquals("high", a.confidence)
        assertEquals("Hidden café in Assagao", a.sources[0].title)
        assertEquals("Instagram", a.sources[0].opensIn)
        assertTrue(a.text.contains("@goafoodtrail"))
        assertTrue(a.steps.any { it.startsWith("Understood by rules") })
    }

    @Test fun findsASaveByMeaningAndWords() {
        val (sql, _) = setup()
        val a = ask(sql).ask("the save about barre chords")
        assertEquals("Barre chords without pain", a.sources[0].title)
        val b = ask(sql).ask("Konkan railway")
        assertTrue(b.sources.first().title.contains("Konkan"))
        val none = ask(sql).ask("something about submarines")
        assertEquals("none", none.confidence)
    }

    @Test fun recallAndCount() {
        val (sql, _) = setup()
        val r = ask(sql).ask("what did I save last week?")
        assertEquals("list", r.confidence)
        assertTrue(r.sources.all { it.kind == "save" && it.at < now })
        val c = ask(sql).ask("how many reels did I see this week")
        assertTrue(c.text, c.text.startsWith("You saw 2 reels"))
    }

    @Test fun walletQuestionsAreAnsweredByCode() {
        val (sql, _) = setup()
        val due = LocalDate.of(2027, 1, 5).toString()
        val card = CardView(3, "insurance_policy", "Car insurance", null, "Acme General", "•••• 4321", null, due, null, null, "accepted")
        val a = ask(sql, cards = listOf(card)).ask("when does my car insurance expire?")
        assertEquals("wallet", a.by)
        assertNotNull(a.wallet)
        assertTrue(a.text.contains("5 Jan 2027"))
        assertFalse(a.text.contains("4321") && a.text.contains("full"))
        // a question about saves never goes to the Wallet
        assertEquals("code", ask(sql, cards = listOf(card)).ask("the reel I saved about Goa beach").by)
    }

    @Test fun modelAnswersOnlyWhenItsQuoteAndNumbersHold() {
        val (sql, _) = setup()
        val honest = AskModel { _, _, _ -> JSONObject().put("answer", "Palolem beach huts cost under 2000 a night in March.").put("source", 1)
            .put("quote", "Palolem beach huts are cheap in March").toString() }
        val a = ask(sql, honest).ask("how much are the Palolem beach huts?")
        println("${a.text} | ${a.steps}")
        assertEquals("model", a.by)
        assertEquals("Palolem beach huts are cheap in March", a.quote)
        // an invented quote, or a number the source doesn't hold: dropped
        val liar = AskModel { _, _, _ -> JSONObject().put("answer", "They cost 3500 a night.").put("source", 1).put("quote", "Palolem beach huts are cheap in March").toString() }
        assertEquals("code", ask(sql, liar).ask("how much are the Palolem beach huts?").by)
        val faker = AskModel { _, _, _ -> JSONObject().put("answer", "Cheap.").put("source", 1).put("quote", "huts are free for students").toString() }
        assertEquals("code", ask(sql, faker).ask("how much are the Palolem beach huts?").by)
        assertNull(Ask(sql).read("q", emptyList()))
    }

    @Test fun groundingChecks() {
        assertTrue(Ask.quoteIn("Cheap in  MARCH", "Palolem huts are cheap in March, quiet"))
        assertFalse(Ask.quoteIn("ok", "ok computer"))
        assertTrue(Ask.numbersIn("Under 2,000 a night", "huts under 2000 a night"))
        assertFalse(Ask.numbersIn("Costs 2500", "huts under 2000 a night"))
    }

    @Test fun aboutMeFromContextLines() {
        val (sql, _) = setup()
        sql.exec("INSERT INTO context_lines(family, text, origin, private, updated) VALUES ('about', 'My blood group is O positive', 'yours', 0, ?)", now)
        sql.exec("INSERT INTO context_lines(family, text, origin, private, updated) VALUES ('about', 'My blood test is due', 'yours', 1, ?)", now)
        val a = ask(sql).ask("what is my blood group?")
        assertEquals(listOf("My blood group is O positive"), a.lines)          // private lines stay out
    }

    @Test fun consentGatesTheSearch() {
        val (sql, _) = setup()
        val a = ask(sql, g = Ask.Gates(saves = false, feed = false, seen = false)).ask("Goa beach")
        assertEquals("none", a.confidence)
        val onlySeen = ask(sql, g = Ask.Gates(saves = false, feed = false, seen = true)).ask("Goa")
        assertTrue(onlySeen.sources.all { it.kind == "seen" })
    }
}
