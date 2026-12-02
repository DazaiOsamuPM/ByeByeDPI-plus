package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.utility.shellSplit
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the per-service command composer and planner */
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
    fun composerAndPlanner() {
        // --- registrable domain
        val rd = StrategyComposer::registrableDomain
        check("rd www", rd("www.youtube.com") == "youtube.com")
        check("rd gv", rd("rr1---sn-4axm-n8vs.googlevideo.com") == "googlevideo.com")
        check("rd couk", rd("news.bbc.co.uk") == "bbc.co.uk")
        check("rd short", rd("youtu.be") == "youtu.be")
        check("rd url", rd("https://Discord.com/app?x=1") == "discord.com")
        check("rd ip", rd("1.2.3.4") == "1.2.3.4")
        check("rd ipv6", rd("[::1]:443") == null)
        check("rd port", rd("example.org:8443") == "example.org")
        check("rd comtr", rd("www.ekşi.com.tr") == "ekşi.com.tr")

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

        // --- planner
        val services = listOf(
            ServicePlanner.ServiceInput("youtube", "YouTube", listOf("youtube.com", "i.ytimg.com", "youtu.be")),
            ServicePlanner.ServiceInput("googlevideo", "Googlevideo", listOf("rr1---sn-a.googlevideo.com", "rr2---sn-b.googlevideo.com")),
            ServicePlanner.ServiceInput("discord", "Discord", listOf("discord.com", "discord.gg")),
            ServicePlanner.ServiceInput("dup", "Dup", listOf("www.youtube.com", "example.org")),
            ServicePlanner.ServiceInput("dead", "Dead", listOf("blocked.net")),
        )
        val sites = listOf("youtube.com","i.ytimg.com","youtu.be","rr1---sn-a.googlevideo.com","rr2---sn-b.googlevideo.com","discord.com","discord.gg","www.youtube.com","example.org","blocked.net")
        fun res(cmd: String, ok: Set<String>) = sr(cmd, *sites.map { it to (if (it in ok) 2 else 0) }.toTypedArray())
        val A = "-s1 -a1"; val B = "-d1 -a1 -At -s2"; val C = "-o1 -a1"; val D = "-f-1 -a1"
        val results = listOf(
            res(A, setOf("youtube.com","i.ytimg.com","youtu.be","example.org","www.youtube.com")),  // great for yt
            res(B, setOf("discord.com","discord.gg","rr1---sn-a.googlevideo.com")),                 // great for discord
            res(C, setOf("rr1---sn-a.googlevideo.com","rr2---sn-b.googlevideo.com","example.org","youtube.com","discord.com","youtu.be")), // overall best (6)
            res(D, emptySet()),
        )
        val plan = ServicePlanner.build(services, results, 42)!!
        val byId = plan.services.associateBy { it.id }
        check("fallback is overall best", plan.fallbackCommand == C, plan.fallbackCandidates)
        check("fallback excludes zero", D !in plan.fallbackCandidates, plan.fallbackCandidates)
        check("yt picks A", byId["youtube"]!!.currentCommand == A, byId["youtube"])
        check("yt scores", byId["youtube"]!!.scores.first() == 100, byId["youtube"]!!.scores)
        check("gv picks C (fallback)", byId["googlevideo"]!!.currentCommand == C, byId["googlevideo"])
        check("discord picks B", byId["discord"]!!.currentCommand == B, byId["discord"])
        check("discord candidates order", byId["discord"]!!.candidates == listOf(B, C), byId["discord"]!!.candidates)
        check("dead has no candidates", byId["dead"]!!.candidates.isEmpty())
        check("canaries", byId["youtube"]!!.canaries.toSet() == setOf("youtube.com","i.ytimg.com","youtu.be"), byId["youtube"]!!.canaries)
        check("filter domains", byId["youtube"]!!.filterDomains == listOf("youtube.com","ytimg.com","youtu.be"), byId["youtube"]!!.filterDomains)
        val t = shellSplit(plan.command)
        check("plan yt block merged with dup", t.contains("-H:youtube.com ytimg.com youtu.be example.org"), t)
        check("plan no duplicate claimed domain", t.filter { it.startsWith("-H:") }.flatMap { it.removePrefix("-H:").split(" ") }.count { it == "youtube.com" } == 1, t)
        check("plan gv not restricted (uses fallback)", t.none { it.contains("googlevideo") }, t)
        check("plan discord block", t.contains("-H:discord.com discord.gg"), t)
        check("plan stable", StrategyComposer.compose(plan) == plan.command)
        // advance discord: B -> C (fallback) => discord block disappears, domains still claimed
        check("advance ok", ServicePlanner.advance(plan, "discord"))
        check("advance removes block", shellSplit(plan.command).none { it.contains("discord") }, plan.command)
        check("advance exhausted", !ServicePlanner.advance(plan, "discord"))
        check("rollback remembers previous", byId["discord"]!!.previousCurrent == 0)
        check("rollback ok", ServicePlanner.rollback(plan, "discord"))
        check("rollback restored best", byId["discord"]!!.currentCommand == B)
        check("rollback consumes history", byId["discord"]!!.previousCurrent == -1)
        byId["discord"]!!.switchingPaused = true
        plan.healHistory += 123L
        ServicePlanner.reset(plan)
        check("reset restores best", plan.services.all { it.current == 0 })
        check("reset resumes switching", plan.services.none { it.switchingPaused })
        check("reset clears switch limits", plan.healHistory.isEmpty())
        check("reset recomposes command", StrategyComposer.compose(plan) == plan.command)
        // gson-like copy stability is tested on device; empty input
        check("empty results", ServicePlanner.build(services, emptyList()) == null)
        // A command with "dup" service: A is same as youtube -> merged into same block
        val merged = ServicePlanner.build(services.take(1) + services[3], results)!!
        check("same strategy merged", shellSplit(merged.command).contains("-H:youtube.com ytimg.com youtu.be example.org"), merged.command)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
