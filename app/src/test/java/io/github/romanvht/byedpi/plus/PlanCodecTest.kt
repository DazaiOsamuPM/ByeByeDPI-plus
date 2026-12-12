package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.data.ServicePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanCodecTest {
    private fun plan() = ServicePlan(
        services = listOf(
            ServiceChoice(id = "youtube", name = "YouTube", filterDomains = listOf("youtube.com", "ytimg.com"),
                canaries = listOf("youtube.com"), candidates = listOf("-s1 -a1", "-d1 -a1"), scores = listOf(100, 80),
                current = 1, previousCurrent = 0, lastCheckAt = 5, lastSwitchReason = "health_check_failed",
                switchingPaused = true),
        ),
        fallbackCandidates = listOf("-o1 -a1"),
        fallbackScores = listOf(70),
        healHistory = mutableListOf(1L, 2L),
        networkProfile = "wifi",
    ).also { it.command = StrategyComposer.compose(it) }

    @Test
    fun roundTripKeepsStrategiesAndDropsLocalState() {
        val text = PlanCodec.encode(plan())
        assertFalse("no device history in the shared text", text.contains("health_check_failed") || text.contains("wifi"))
        val decoded = PlanCodec.decode(text)!!
        val service = decoded.services.single()
        assertEquals(listOf("-s1 -a1", "-d1 -a1"), service.candidates)
        assertEquals(1, service.current)
        assertEquals(-1, service.previousCurrent)
        assertFalse(service.switchingPaused)
        assertEquals(0L, service.lastCheckAt)
        assertTrue(decoded.healHistory.isEmpty())
        assertEquals(plan().command, decoded.command)
    }

    @Test
    fun commandIsComposedAgainFromStrategies() {
        val text = PlanCodec.encode(plan().also { it.command = "-i 0.0.0.0 -p 9999 --daemon" })
            .replace("\"-s1 -a1\"", "\"-s1 -a1 -p 9999 -D\"")
        val decoded = PlanCodec.decode(text)!!
        assertFalse(decoded.command.contains("9999"))
        assertFalse(decoded.command.contains("-D"))
        assertTrue(decoded.command.contains("-H:youtube.com ytimg.com"))
    }

    @Test
    fun rejectsForeignOrBrokenText() {
        assertNull(PlanCodec.decode(""))
        assertNull(PlanCodec.decode("-s1 -a1"))
        assertNull(PlanCodec.decode("""{"format":"other","version":1,"plan":{}}"""))
        assertNull(PlanCodec.decode("""{"format":"byebyedpi-plus-plan","version":99,"plan":{}}"""))
        assertNull("no strategies", PlanCodec.decode("""{"format":"byebyedpi-plus-plan","version":1,"plan":{"services":[]}}"""))
        assertNotNull(PlanCodec.decode("""{"format":"byebyedpi-plus-plan","version":1,"plan":{"fallbackCandidates":["-s1"]}}"""))
    }

    @Test
    fun sanitizeSurvivesMissingFields() {
        val decoded = PlanCodec.decode("""{"format":"byebyedpi-plus-plan","version":1,"plan":{"services":[{"id":"x","filterDomains":["Example.ORG"],"candidates":["-s1"],"current":7}]}}""")!!
        assertEquals(0, decoded.services.single().current)
        assertEquals("", decoded.services.single().name)
        assertEquals(listOf("example.org"), decoded.services.single().filterDomains)
        assertNull("a plan that composes to nothing is rejected",
            PlanCodec.decode("""{"format":"byebyedpi-plus-plan","version":1,"plan":{"services":[{"id":"x","candidates":["-s1"]}]}}"""))
    }
}
