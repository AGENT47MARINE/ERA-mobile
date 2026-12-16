package app.era.brain

import app.era.feed.Article
import app.era.feed.Sources
import app.era.trees.Trees
import app.era.wallet.CardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Synthetic people and stories only: no real data. */
class BrainTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = Library.NOW
    private val day = Library.DAY

    private val STORIES = listOf(
        "Goa beach shacks reopen for the season" to "Palolem and Agonda beach shacks open with seafood thalis as Goa tourism picks up.",
        "South Goa beaches see turtle nesting" to "Agonda beach in south Goa records more turtle nests this year.",
        "Nifty ends higher as banks rally" to "The Nifty and Sensex closed higher led by bank stocks and IT shares.",
        "Monsoon session of parliament begins" to "Parliament opens with the budget and inflation on the agenda.",
        "New smartphone launches with big battery" to "A budget smartphone with a 6000 mAh battery and a 50 MP camera launches in India.",
        "IPL auction: teams spend big" to "Cricket teams spent heavily at the IPL auction for fast bowlers.",
        "Guitar maker opens a store in Pune" to "A guitar maker opens a store selling acoustic guitars and chords lessons.",
        "Home loan rates cut by two banks" to "Two banks cut home loan interest rates after the repo rate decision.",
    ) + (1..40).map { "Everyday story $it about weather, traffic and local markets" to "Rain, traffic jams, vegetable prices and municipal news, item $it." }

    private fun brain(sql: JdbcSql, gates: Brain.Gates = Brain.Gates(), cards: List<CardView> = emptyList(), withTrees: Boolean = false) =
        Brain(sql, zone, { now }, { gates }, { cards }, { if (withTrees) Trees(sql) { now } else null })

    private fun withStories(b: Brain) {
        b.store(Sources.ALL.first(), STORIES.mapIndexed { i, (t, s) -> Article(t, "https://feeds.bbci.co.uk/s/$i", s, now - i * 3_600_000L, "feeds.bbci.co.uk") }, now)
    }

    @Test fun taxonomyFindsTheCategory() {
        assertEquals("markets", Taxonomy.match("Swing trading setups on Nifty with RSI")[0].first)
        assertEquals("travel", Taxonomy.match("A weekend getaway itinerary for the mountains")[0].first)
        assertEquals("sports", Taxonomy.named("less cricket".removePrefix("less "))?.id)
        assertTrue(Taxonomy.match("").isEmpty())
    }

    @Test fun interestsFollowWhatYouSaveAndYourRules() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.LOAN to 3)
        val b = brain(sql)
        val p = b.interests.build(SignalReader(sql, zone).all(now, saves = true), now)
        val top = p.top(3)
        assertTrue("travel near the top: $top", "travel" in top)
        assertTrue("written to the interests table", sql.rows("SELECT * FROM interests WHERE slot = -1").isNotEmpty())
        // a rule mutes; a slider of 0 takes it off too
        sql.exec("INSERT INTO context_lines(family, text, origin, updated) VALUES ('rules', 'less travel', 'yours', ?)", now)
        val p2 = b.interests.build(SignalReader(sql, zone).all(now, saves = true), now)
        assertTrue("travel" in p2.muted)
        assertEquals(0.0, p2.blended("travel", 0), 1e-9)
        b.interests.setWeight("property", 2.0)
        assertEquals(2.0, b.interests.prefs().w("property"), 1e-9)
        b.interests.setMuted("property", true)
        assertEquals(0.0, b.interests.prefs().w("property"), 1e-9)
    }

    @Test fun slotsSplitTheWeek() {
        val mondayMorning = LocalDate.of(2026, 12, 14).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val sundayNight = LocalDate.of(2026, 12, 13).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(0, Slots.of(mondayMorning, zone))
        assertEquals(7, Slots.of(sundayNight, zone))
        assertEquals("weekend nights", Slots.name(7))
    }

    @Test fun tasteMapNamesTastesAndScoresNearItemsHigh() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.GUITAR to 2, Library.OTHER to 5)
        val sig = SignalReader(sql, zone).all(now, saves = true)
        val map = TasteMap.build(sig, emptyList(), STORIES.map { "${it.first}. ${it.second}" }, now)
        println("tastes: " + map.tastes.filter { it.shown }.map { "${it.name} (${it.size})" })
        val goa = map.tastes.firstOrNull { it.shown && it.words.any { w -> w.lowercase().startsWith("goa") || w.lowercase().startsWith("palolem") || w.lowercase().startsWith("beach") } }
        assertNotNull("a Goa taste", goa)
        val near = map.score("Agonda and Palolem beach shacks in south Goa")
        val far = map.score("Municipal elections and vegetable prices")
        assertTrue("near ${near.pct} > far ${far.pct}", near.pct > far.pct)
        assertTrue(near.pct >= 0.8)
        // "not for me" on a nearby story pushes similar stories down
        val disliked = listOf(Signal("item:1", "Agonda and Palolem beach shacks in south Goa", now, -0.6, "skipped", "era", 0))
        val map2 = TasteMap.build(sig, disliked, STORIES.map { "${it.first}. ${it.second}" }, now)
        assertTrue(map2.score("Agonda and Palolem beach shacks in south Goa").raw < near.raw)
        // names are never negative and come from the items' own words
        map.tastes.filter { it.shown }.forEach { assertTrue(!it.name.lowercase().startsWith("no ")) }
    }

    @Test fun forYouRanksYourTasteFirstWithABecauseLine() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.GUITAR to 2, Library.OTHER to 5)
        val b = brain(sql)
        withStories(b)
        b.rebuild(now)
        val cards = b.forYou(now).filter { it.kind == "story" }
        println("for you: " + cards.take(5).map { "${it.title} | ${it.because}" })
        val goaRank = cards.indexOfFirst { it.title.contains("Goa") }
        val weather = cards.indexOfFirst { it.title.startsWith("Everyday story") }
        assertTrue("Goa ($goaRank) above everyday ($weather)", goaRank in 0 until weather)
        assertTrue("a because line", cards[goaRank].because.isNotEmpty())
        assertEquals(listOf("keep", "not_for_me", "more", "open"), cards[goaRank].actions)
        // the feed was scored and stories marked shown
        assertTrue(sql.rows("SELECT * FROM feed_items WHERE base_score IS NOT NULL").isNotEmpty())
    }

    @Test fun feedbackIsLearnedAndHidesTheStory() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1)
        val b = brain(sql)
        withStories(b)
        val first = b.forYou(now).first { it.kind == "story" && it.title.startsWith("IPL") }
        b.act(first, Feedback.NOT_FOR_ME, now)
        assertTrue(b.forYou(now).none { it.key == first.key })
        val ev = sql.rows("SELECT * FROM events WHERE source = 'feedback'")
        assertEquals(1, ev.size); assertEquals(-0.6, (ev[0]["weight"] as Number).toDouble(), 1e-9)
        assertNotNull(TasteModel.load(b.state.get(State.TASTE_MODEL), TasteModel.Space().k))
        // "more like this" on a Goa story counts +0.8
        val goa = b.forYou(now).first { it.kind == "story" && it.title.contains("Goa") }
        b.act(goa, Feedback.MORE, now)
        assertEquals(0.8, (sql.rows("SELECT weight FROM events WHERE kind = 'liked'")[0]["weight"] as Number).toDouble(), 1e-9)
        assertEquals(2, b.rankerRows().size)
        // retention keeps what you kept, drops the rest after 14 days
        val kept = b.forYou(now).first { it.kind == "story" }
        b.act(kept, Feedback.KEEP, now)
        b.retention(now + 15 * day)
        assertEquals(listOf(kept.ref), sql.rows("SELECT id FROM feed_items").map { (it["id"] as Number).toLong() })
    }

    @Test fun oldSavesComeBackAtSpacedIntervalsTwoADay() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 2, Library.GUITAR to 30)
        val b = brain(sql, Brain.Gates(feed = false))
        val today = b.forYou(now).filter { it.kind == "resurface" }
        assertEquals(2, today.size)
        assertTrue(today.map { it.because }.toString(), today.all { it.because.first().startsWith("You saved this") })
        assertEquals(today.map { it.key }, b.forYou(now).filter { it.kind == "resurface" }.map { it.key })   // the same all day
        val tomorrow = b.forYou(now + day).filter { it.kind == "resurface" }.map { it.key }
        assertTrue(tomorrow.size <= 2 && tomorrow.none { it in today.map { c -> c.key } })
    }

    @Test fun radarMeetsAWalletDateWithWhatYouBrowse() {
        val sql = JdbcSql.fresh()
        val cars = listOf("Best compact SUV under 12 lakh" to "Compact SUV test drive: mileage, boot space and the EV option compared.",
            "Electric vehicle or petrol car" to "Electric vehicle running costs against a petrol car over five years.")
        Library.fill(sql, cars to 1, Library.OTHER to 20)
        val due = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).plusDays(20)
        val card = CardView(7, "vehicle", "Car insurance", null, "Acme General", "•••• 1234", null, due.toString(), null, null, "accepted")
        val b = brain(sql, Brain.Gates(vault = true, feed = false), listOf(card))
        val radar = b.forYou(now).filter { it.kind == "radar" }
        assertEquals(1, radar.size)
        assertTrue(radar[0].title.startsWith("Car insurance expires"))
        assertEquals(7L, radar[0].ref)
        assertTrue("never the number", radar.none { it.body.contains("1234") || it.title.contains("1234") })
        b.act(radar[0], Feedback.DISMISS, now)
        assertTrue(b.forYou(now).none { it.kind == "radar" })
        // nothing about cars lately: no radar
        val quiet = JdbcSql.fresh(); Library.fill(quiet, Library.OTHER to 20)
        assertTrue(brain(quiet, Brain.Gates(vault = true, feed = false), listOf(card)).forYou(now).none { it.kind == "radar" })
    }

    @Test fun aBurstOfSavesIsOfferedAsATree() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.OTHER to 20)
        val b = brain(sql, Brain.Gates(trees = true, feed = false), withTrees = true)
        val intent = b.forYou(now).firstOrNull { it.kind == "intent" }
        assertNotNull(intent); intent!!
        assertTrue(intent.title.startsWith("You're researching"))
        val tid = b.makeTree(intent, now)
        assertNotNull(tid)
        assertTrue(Trees(sql) { now }.dotCount(tid!!) >= 4)
        assertTrue(b.forYou(now).none { it.kind == "intent" })
    }

    @Test fun learnedRankerIsPromotedOnlyWhenItBeatsTheBaseline() {
        val r = java.util.Random(4)
        // labels follow freshness, which the baseline ignores: the learned ranker should win
        val rows = (0 until 120).map { i ->
            val fresh = r.nextDouble()
            Triple(doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0, fresh, 0.0, 0.0, 0.0), if (fresh > 0.5) 1 else 0, i.toLong())
        }
        val l = Ranker.train(rows)!!
        assertTrue("promoted: ${l.auc} vs ${l.baseAuc}", l.promoted)
        assertNull(Ranker.train(rows.take(30)))                                  // fewer than 50: off
        // labels follow the taste percentile, as the baseline does: no clear win, not promoted
        val same = (0 until 120).map { i -> val t = r.nextDouble(); Triple(doubleArrayOf(t, 0.5, 0.0, 0.5, 0.0, 0.0, 0.0), if (t > 0.5) 1 else 0, i.toLong()) }
        assertTrue(!Ranker.train(same)!!.promoted)
    }

    @Test fun weeklyInsightOnSundays() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 0, Library.LOAN to 9)
        val sunday = LocalDate.of(2026, 12, 13).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
        val b = Brain(sql, zone, { sunday }, { Brain.Gates(feed = false) })
        b.rebuild(sunday)
        val card = b.forYou(sunday).firstOrNull { it.kind == "insight" }
        assertNotNull(card)
        println("insight: ${card!!.body}")
        assertTrue(card.body.contains("this week"))
    }

    @Test fun snapshotForTheWidgets() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 1, Library.GUITAR to 2)
        val b = brain(sql)
        withStories(b)
        b.rebuild(now)
        val s = b.snapshot(now)
        assertTrue(s.has("next") && s.getJSONArray("tastes").length() >= 1)
        assertTrue(s.getJSONArray("tastes").length() <= 3)
    }

    @Test fun consentGatesWhatIsRead() {
        val sql = JdbcSql.fresh()
        Library.fill(sql, Library.GOA to 2)
        val b = brain(sql, Brain.Gates(saves = false, feed = false))
        assertTrue(b.forYou(now).isEmpty())
        assertTrue(b.model(now).profile.empty)
    }

    @Test fun crossAppHandlesAreBoosted() {
        val sql = JdbcSql.fresh()
        val b = brain(sql)
        val s = listOf(Signal("item:1", "a reel", now - day, 0.4, "viewed", "instagram", 0, listOf("@slowtravelindia")),
            Signal("item:2", "a page", now - 2 * day, 0.4, "viewed", "chrome", 0, listOf("slowtravelindia")))
        assertEquals(mapOf("slowtravelindia" to "Chrome and Instagram"), b.crossApp(s, now))
        assertEquals(1, sql.rows("SELECT * FROM entities WHERE score = 1.5").size)
    }

    // Final review #2: deleting one save also deletes its queued reel media rows and what was read from them
    @Test fun forgetSaveTakesReelMedia() {
        val sql = JdbcSql.fresh()
        sql.exec("INSERT INTO items(id, app, item_key) VALUES (1, 'instagram', 'k')")
        sql.exec("INSERT INTO saves(id, item_id, status, kind) VALUES (9, 1, 'queued', 'scan')")
        sql.exec("INSERT INTO media_queue(save_id, kind, path, created) VALUES (9, 'frame', 'x', 0)")
        sql.exec("INSERT INTO reel_reads(save_id, transcript) VALUES (9, 'hello')")
        brain(sql).forgetSave(9)
        assertEquals(0, sql.rows("SELECT * FROM media_queue").size)
        assertEquals(0, sql.rows("SELECT * FROM reel_reads").size)
    }
}
