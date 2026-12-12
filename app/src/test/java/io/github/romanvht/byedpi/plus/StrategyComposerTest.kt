package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.utility.shellSplit
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the per-service command composer */
class StrategyComposerTest {
    private val failures = mutableListOf<String>()

    private fun check(name: String, cond: Boolean, info: Any? = null) {
        if (!cond) failures += "$name :: $info"
    }

    private fun sr(cmd: String, vararg sites: Pair<String, Int>, total: Int = 2) = StrategyResult(
        command = cmd,
        successCount = sites.sumOf { it.second },
        totalRequests = sites.size * total,
        isCompleted = true,
        siteResults = sites.map { SiteResult(it.first, it.second, total) }.toMutableList()
    )

    @Test
    fun composer() {
        // --- parse
        val p = StrategyComposer.parse("-s3:5:2+sm -f-200 -Qr -a1 -At,r,s,c -d1 -s4+sm -a1")
        check("parse groups", p.groups.size == 2, p)
        check("parse trigger", p.groups[1].trigger == listOf("-At,r,s,c"), p.groups[1].trigger)
        check("parse opts", p.groups[0].options.map { it.key } == listOf('s','f','Q','a'), p.groups[0].options)
        val p2 = StrategyComposer.parse("ciadpi -i 127.0.0.1 --port=1080 -Ku -NUs1 -T 5 --tim 3 -x1 -D -A t -d1 --ttl 8 --fake-data=\":GET / HTTP/1.1\"")
        check("parse drop i/p/D", p2.globals.none { (it.key ?: '?') in "ipD" } && p2.groups.flatMap { it.options }.none { (it.key ?: '?') in "ipD" }, p2)
        check("parse globals", p2.globals.map { it.key } == listOf('N','U','T','T','x'), p2.globals)
        check("parse combined", p2.groups[0].options.map { it.tokens } == listOf(listOf("-Ku"), listOf("-s1")), p2.groups[0].options)
        check("parse separate trigger", p2.groups[1].trigger == listOf("-A", "t"), p2.groups[1].trigger)
        check("parse long value", p2.groups[1].options.map { it.tokens } == listOf(listOf("-d1"), listOf("--ttl","8"), listOf("--fake-data=:GET / HTTP/1.1")), p2.groups[1].options)

        // --- compose
        val yt = "-s1 -o1 -a1 -At,r,s,c -d1 -a1"
        val ds = "-n \"google.com\" -Qr -f-200 -a1"
        val fb = "-o1 -a1 -At,r,s,c -s1 -T5 -a1"
        val cmd = StrategyComposer.compose(listOf(
            StrategyComposer.Block(yt, listOf("youtube.com", "ytimg.com")),
            StrategyComposer.Block(ds, listOf("discord.com")),
        ), fb)
        val toks = shellSplit(cmd)
        check("compose global hoisted", toks.first() == "-T5" && toks.count { it == "-T5" } == 1, toks)
        check("compose H count", toks.count { it.startsWith("-H:") } == 3, toks)
        check("compose H value", toks.contains("-H:youtube.com ytimg.com"), toks)
        check("compose An", toks.count { it == "-An" } == 2, toks)
        check("compose sni kept", toks.zipWithNext().any { it.first == "-n" && it.second == "google.com" }, toks)
        check("compose fallback last unrestricted", toks.takeLast(6) == listOf("-An","-o1","-a1","-At,r,s,c","-s1","-a1"), toks.takeLast(6))
        // reparse groups: yt(2) + ds(1) + fb(2) = 5
        val re = StrategyComposer.parse(cmd)
        check("compose groups", re.groups.size == 5, re.groups.size)
        check("compose every service group restricted", re.groups.take(3).all { g -> g.options.first().key == 'H' }, re.groups)
        // render round trip with nasty tokens
        val nasty = listOf("-H:a b", "--fake-data=\"q\" x", "-l:it's", "-x\\", "a\\\"b c\\", "{list:YouTube}", "")
        check("render roundtrip", shellSplit(StrategyComposer.render(nasty)) == nasty, shellSplit(StrategyComposer.render(nasty)))
        // strategy own -H is replaced inside service block
        val c2 = StrategyComposer.compose(listOf(StrategyComposer.Block("-H:x.com -s1 -An -H:y.com -d1", listOf("a.com"))), null)
        check("own H dropped", shellSplit(c2) == listOf("-H:a.com", "-s1", "-An", "-H:a.com", "-d1"), c2)
        // group limit
        val big = (1..15).joinToString(" -At ") { "-s$it" } // 15 groups
        val many = (1..6).map { StrategyComposer.Block(big + " -o$it", listOf("d$it.com")) }
        val cl = StrategyComposer.compose(many, fb)
        check("group limit", StrategyComposer.parse(cl).groups.size <= StrategyComposer.MAX_GROUPS, StrategyComposer.parse(cl).groups.size)
        check("group limit keeps fallback", cl.endsWith("-An -o1 -a1 -At,r,s,c -s1 -a1") && StrategyComposer.parse(cl).groups.size == 47, cl.takeLast(60) + " " + StrategyComposer.parse(cl).groups.size)
        // no blocks: fallback only, no -An at start
        check("fallback only", StrategyComposer.compose(emptyList(), fb) == "-T5 -o1 -a1 -At,r,s,c -s1 -a1", StrategyComposer.compose(emptyList(), fb))

        // group limit: dropped blocks are reported
        val detailed = StrategyComposer.composeDetailed(many, fb)
        check("dropped reported", detailed.dropped.map { it.domains } == listOf(listOf("d4.com"), listOf("d5.com"), listOf("d6.com")), detailed.dropped)
        check("detailed same command", detailed.command == cl)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
