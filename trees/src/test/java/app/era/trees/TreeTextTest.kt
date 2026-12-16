package app.era.trees

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeTextTest {
    @Test fun specificWordsAndNames() {
        assertEquals(setOf("palolem", "beach", "huts", "cottage"), TreeText.keys("The Palolem beach huts are here, cottages too"))
        assertTrue("canacona" in TreeText.specifics("Take the train to Canacona by 2027."))
        assertTrue("2027" in TreeText.specifics("Take the train to Canacona by 2027."))
        assertFalse("take" in TreeText.specifics("Take the train."))
        assertTrue(TreeText.known("vsts", "free vst plugins"))
    }

    @Test fun quotesComeFromTheDotsOwnWords() {
        val text = "Palolem beach huts are cheap in March, quiet after the season, with kayaking at dawn."
        assertEquals("Palolem beach huts are cheap in March", TreeText.ownWords("palolem beach huts are cheap in march", text))
        assertEquals("", TreeText.ownWords("Mountains in Manali are cold in winter", text))
    }

    @Test fun sentencesPointingByNumberAreCaught() {
        assertTrue(TreeText.byNumber("See Dot 2 for this.", 5, 0, ""))
        assertTrue(TreeText.byNumber("As D3 says, go early.", 5, 0, ""))
        assertFalse(TreeText.byNumber("Return the borrowed Canon M50.", 5, 2, "the borrowed canon m50"))
        assertEquals("You need a scooter.", TreeText.toYou("The user needs a scooter."))
        assertEquals("Download the app.", TreeText.unlabel("The Build Plan: download the app.", TreeText.LABEL_WORDS))
        assertEquals("Figma: make a frame.", TreeText.unlabel("Figma: make a frame.", TreeText.LABEL_WORDS))
    }

    @Test fun linksAreTheSameWithoutTheirDecoration() {
        assertEquals(TreeText.uidUrl("https://www.example.com/a/?x=1"), TreeText.uidUrl("http://example.com/a#top"))
    }
}
