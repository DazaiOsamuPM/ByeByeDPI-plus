package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.utility.shellSplit
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the per-service planner */
class ServicePlannerTest {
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
    fun planner() {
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
        // services that do not fit into the group limit are reported in the plan
        val big = (1..25).joinToString(" -At ") { "-s$it" } // 25 groups each
        val heavy = (1..3).map { ServicePlanner.ServiceInput("s$it", "S$it", listOf("d$it.com")) }
        val heavyResults = (1..3).map { n -> sr("$big -o$n", *(1..3).map { "d$it.com" to (if (it == n) 2 else 0) }.toTypedArray()) } +
            sr("-o9 -a1", *(1..3).map { "d$it.com" to 1 }.toTypedArray())
        val heavyPlan = ServicePlanner.build(heavy, heavyResults)!!
        check("dropped service recorded", heavyPlan.droppedServices == listOf("s3"), heavyPlan.droppedServices)
        check("dropped within limit", StrategyComposer.groupCount(heavyPlan.command) <= StrategyComposer.MAX_GROUPS)
        check("shared platform filter", ServicePlanner.build(
            listOf(ServicePlanner.ServiceInput("yt", "YT", listOf("youtube.com", "googleapis.com", "youtubei.googleapis.com"))),
            listOf(sr(A, "youtube.com" to 2, "googleapis.com" to 2, "youtubei.googleapis.com" to 2)),
        )!!.services.single().filterDomains == listOf("youtube.com", "youtubei.googleapis.com"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun fasterStrategyWinsTie() {
        val service = ServicePlanner.ServiceInput("yt", "YouTube", listOf("youtube.com", "i.ytimg.com"))
        fun timed(cmd: String, ms: Long?) = StrategyResult(
            command = cmd,
            successCount = 4,
            totalRequests = 4,
            isCompleted = true,
            siteResults = mutableListOf(
                SiteResult("youtube.com", 2, 2, ms),
                SiteResult("i.ytimg.com", 2, 2, ms),
            ),
        )
        val plan = ServicePlanner.build(listOf(service),
            listOf(timed("-s1 -a1", 900), timed("-d1 -a1", null), timed("-o1 -a1", 150)))!!
        val choice = plan.services.single()
        org.junit.Assert.assertEquals(listOf("-o1 -a1", "-s1 -a1", "-d1 -a1"), choice.candidates)
    }
}
