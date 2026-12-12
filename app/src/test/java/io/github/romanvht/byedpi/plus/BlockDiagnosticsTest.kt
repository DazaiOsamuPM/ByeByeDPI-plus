package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.plus.BlockDiagnostics.Step
import io.github.romanvht.byedpi.plus.BlockDiagnostics.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockDiagnosticsTest {
    @Test
    fun bogonAddresses() {
        listOf("0.0.0.0", "10.10.34.36", "127.0.0.1", "192.168.1.1", "172.20.0.1", "100.64.1.1", "169.254.0.1", "224.0.0.1", "198.18.0.1")
            .forEach { assertTrue(it, BlockDiagnostics.isBogon(it)) }
        listOf("142.250.74.110", "1.1.1.1", "172.32.0.1", "100.128.0.1", "195.208.0.1")
            .forEach { assertFalse(it, BlockDiagnostics.isBogon(it)) }
        assertFalse(BlockDiagnostics.isBogon("not an ip"))
    }

    @Test
    fun dnsSpoofing() {
        assertTrue("stub address", BlockDiagnostics.dnsSpoofed(listOf("10.10.34.36"), listOf("142.250.74.110")))
        assertTrue("no answer", BlockDiagnostics.dnsSpoofed(emptyList(), listOf("142.250.74.110")))
        assertFalse("different CDN nodes are fine", BlockDiagnostics.dnsSpoofed(listOf("142.250.74.100"), listOf("142.250.74.110")))
        assertFalse("DoH unavailable", BlockDiagnostics.dnsSpoofed(listOf("10.10.34.36"), emptyList()))
    }

    @Test
    fun classification() {
        assertEquals(Verdict.NO_ADDRESS, BlockDiagnostics.classify(false, Step.SKIPPED, Step.SKIPPED, Step.SKIPPED, 0))
        assertEquals(Verdict.IP_BLOCK, BlockDiagnostics.classify(true, Step.TIMEOUT, Step.SKIPPED, Step.SKIPPED, 0))
        assertEquals(Verdict.SNI_RESET, BlockDiagnostics.classify(true, Step.OK, Step.RESET, Step.SKIPPED, 0))
        assertEquals(Verdict.SNI_TIMEOUT, BlockDiagnostics.classify(true, Step.OK, Step.TIMEOUT, Step.SKIPPED, 0))
        assertEquals(Verdict.TLS_ERROR, BlockDiagnostics.classify(true, Step.OK, Step.ERROR, Step.SKIPPED, 0))
        assertEquals(Verdict.FREEZE, BlockDiagnostics.classify(true, Step.OK, Step.OK, Step.TIMEOUT, 14_000))
        assertEquals(Verdict.OK, BlockDiagnostics.classify(true, Step.OK, Step.OK, Step.OK, 3_000))
        assertEquals("stopped reading at the limit", Verdict.OK, BlockDiagnostics.classify(true, Step.OK, Step.OK, Step.OK, 65_536))
    }

    @Test
    fun dohAnswerParsing() {
        val json = """{"Status":0,"Answer":[{"name":"youtube.com","type":5,"data":"youtube-ui.l.google.com."},
            {"name":"youtube-ui.l.google.com","type":1,"TTL":300,"data":"142.250.74.110"},
            {"name":"x","type":1,"data":"999.1.1.1"}]}"""
        assertEquals(listOf("142.250.74.110"), BlockDiagnostics.parseDohAnswer(json))
        assertEquals(emptyList<String>(), BlockDiagnostics.parseDohAnswer("""{"Status":3}"""))
        assertEquals(emptyList<String>(), BlockDiagnostics.parseDohAnswer("garbage"))
    }
}
