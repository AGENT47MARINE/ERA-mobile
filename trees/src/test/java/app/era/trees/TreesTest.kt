package app.era.trees

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreesTest {
    private fun setup(): Triple<JdbcSql, Trees, Map<String, Long>> {
        val sql = JdbcSql.fresh()
        val ids = Library.all(sql)
        return Triple(sql, Trees(sql) { Library.NOW }, ids)
    }

    @Test fun branchesSeparateTwoSubjects() {
        val (_, trees, ids) = setup()
        val t = trees.create("Trip and a skill", "a Goa trip in March, and learning guitar")
        (Library.GOA.take(5) + Library.GUITAR).forEach { assertNotNull(trees.addSave(t.id, ids.getValue(it.first))) }
        val threads = trees.threads(t.id)
        val dots = trees.dots(t.id).associateBy { it.id }
        val big = threads.filter { it.dots.size >= 2 }
        println("branches: " + big.map { th -> th.name + " " + th.dots.map { dots.getValue(it).title.take(18) } })
        assertTrue("two branches at least", big.size >= 2)
        for (th in big) {
            val goa = th.dots.count { dots.getValue(it).title in Library.GOA.map { g -> g.first } }
            assertTrue("a branch mixes the subjects: ${th.name}", goa == 0 || goa == th.dots.size)
        }
    }

    @Test fun suggestionsPreferTheTreesSubject() {
        val (_, trees, ids) = setup()
        val t = trees.create("Goa trip", "a week in south Goa in March")
        Library.GOA.take(4).forEach { trees.addSave(t.id, ids.getValue(it.first)) }
        val s = trees.suggest(t.id)
        println("suggest: " + s.map { "${it.save.title.take(24)} ${it.z} (${it.why})" })
        assertTrue(s.isNotEmpty())
        assertTrue("top suggestion is about Goa", s.first().save.title in Library.GOA.map { it.first })
        assertTrue("no loan or guitar saves", s.none { it.save.title in (Library.LOAN + Library.GUITAR).map { p -> p.first } })
        assertEquals(s.size, s.map { it.save.id }.toSet().size)
    }

    @Test fun aSaveFindsItsTreeAndAGrowingTreeTakesIt() {
        val (_, trees, ids) = setup()
        val goa = trees.create("Goa trip", "south Goa in March")
        Library.GOA.take(5).forEach { trees.addSave(goa.id, ids.getValue(it.first)) }
        val loan = trees.create("Home loan", "choosing a home loan")
        Library.LOAN.take(3).forEach { trees.addSave(loan.id, ids.getValue(it.first)) }
        val last = ids.getValue(Library.GOA.last().first)
        val fits = trees.fits(last)
        println("fits: $fits")
        assertEquals(listOf(goa.id), fits.map { it.tree })
        trees.update(goa.id, settings = mapOf("grow" to fits.first().sure))
        trees.placeSave(last)
        val expected = if (fits.first().sure) 6 else 5
        assertEquals(expected, trees.dotCount(goa.id))
        if (!fits.first().sure) assertEquals(listOf(last), trees.offers(goa.id))
        assertTrue(trees.fits(ids.getValue(Library.OTHER.first().first)).isEmpty())
    }

    @Test fun dotsDontDoubleAndTheTreeKeepsItsLimit() {
        val (_, trees, ids) = setup()
        val t = trees.create("Goa", "")
        val id = ids.getValue(Library.GOA.first().first)
        assertNotNull(trees.addSave(t.id, id))
        assertNull(trees.addSave(t.id, id))
        assertNotNull(trees.addNote(t.id, "Ask Riya about the March dates"))
        assertNull(trees.addNote(t.id, "Ask Riya about the March dates"))
        repeat(80) { trees.addNote(t.id, "note number $it about the trip") }
        assertEquals(Trees.MAX_DOTS, trees.dotCount(t.id))
    }

    @Test fun aBurstOfSavesIsOfferedAsASeed() {
        val (_, trees, _) = setup()
        val seeds = trees.seeds()
        println("seeds: " + seeds.map { "${it.name} ${it.saveIds.size} recent ${it.recent}" })
        assertTrue(seeds.isNotEmpty())
        val goa = Library.GOA.indices.map { it + 1L }.toSet()        // the Goa saves were inserted first
        val first = seeds.first().saveIds
        assertTrue("mostly the Goa saves: $first", first.count { it in goa } >= 5 && first.count { it !in goa } <= 1)
        val t = Trees(JdbcSql.fresh()) { Library.NOW }
        assertTrue(t.seeds().isEmpty())
    }

    @Test fun groupingStoresBranchesAndStalenessFollowsTheDots() {
        val (_, trees, ids) = setup()
        val t = trees.create("Goa", "south Goa in March")
        Library.GOA.take(4).forEach { trees.addSave(t.id, ids.getValue(it.first)) }
        assertTrue(trees.stale(t.id))
        val reader = TreeReader(trees, null)
        val rd = reader.read(t.id)
        assertEquals("counts", rd.optString("by"))
        assertTrue(!trees.stale(t.id))
        assertTrue(trees.dots(t.id).all { it.branch != null })
        val before = trees.dots(t.id).associate { it.id to it.branch }
        trees.addSave(t.id, ids.getValue(Library.GOA[4].first))
        assertTrue(trees.stale(t.id))
        val th = trees.threads(t.id)
        assertEquals(5, th.sumOf { it.dots.size })
        assertEquals("sorted dots keep their branch until the next reading", before, trees.dots(t.id).filter { it.id in before }.associate { it.id to it.branch })
    }
}

