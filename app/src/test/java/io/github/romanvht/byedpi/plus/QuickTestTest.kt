package io.github.romanvht.byedpi.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTestTest {
    @Test
    fun sampleTakesSitesFromEveryList() {
        val sample = QuickTest.sample(listOf(
            listOf("youtube.com", "i.ytimg.com", "youtu.be"),
            listOf(" discord.com ", "", "discord.gg"),
            listOf("youtube.com", "telegram.org"),
        ))
        assertEquals(listOf("youtube.com", "i.ytimg.com", "discord.com", "discord.gg", "telegram.org"), sample)
    }

    @Test
    fun sampleIsCapped() {
        val lists = (1..20).map { n -> listOf("a$n.com", "b$n.com", "c$n.com") }
        assertEquals(QuickTest.MAX_SAMPLE, QuickTest.sample(lists).size)
    }

    @Test
    fun finalistsAreBestNonZeroInOriginalOrder() {
        assertEquals(listOf(1, 3, 4), QuickTest.finalists(listOf(0, 5, 1, 5, 3, 2), 3))
        assertEquals(listOf(2), QuickTest.finalists(listOf(0, 0, 1), 10))
        assertEquals(emptyList<Int>(), QuickTest.finalists(listOf(0, 0), 3))
        assertEquals("ties keep the earlier strategy", listOf(0), QuickTest.finalists(listOf(2, 2), 1))
    }

    @Test
    fun screeningOnlyWhenItSavesWork() {
        assertTrue(QuickTest.worthIt(strategies = 59, sample = 10, sites = 120, finalists = 10))
        assertFalse(QuickTest.worthIt(strategies = 8, sample = 10, sites = 120, finalists = 10))
        assertFalse(QuickTest.worthIt(strategies = 59, sample = 10, sites = 10, finalists = 10))
        assertFalse(QuickTest.worthIt(strategies = 59, sample = 0, sites = 10, finalists = 10))
    }
}
