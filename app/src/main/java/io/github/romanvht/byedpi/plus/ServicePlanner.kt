package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.data.ServicePlan
import io.github.romanvht.byedpi.data.SiteResult
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.data.median

/** Picks the best strategy for every service out of the strategy test results */
object ServicePlanner {
    const val MAX_CANDIDATES = 5
    const val MAX_CANARIES = 3

    data class ServiceInput(val id: String, val name: String, val domains: List<String>)

    private class Ranked(
        val command: String,
        val ok: Int,
        val total: Int,
        val overall: Double,
        /** Median response time over the sites the rank is about, null when unknown */
        val timeMs: Long?,
    ) {
        val ratio: Double get() = if (total > 0) ok.toDouble() / total else 0.0
        val percent: Int get() = if (total > 0) ok * 100 / total else 0
    }

    private fun key(site: String) = site.trim().lowercase()

    private fun overall(result: StrategyResult): Double {
        val ok = result.siteResults.sumOf { it.successCount }
        val total = result.siteResults.sumOf { it.totalCount }
        return if (total > 0) ok.toDouble() / total else 0.0
    }

    private fun timeMs(sites: List<SiteResult>): Long? = sites.mapNotNull { it.responseTimeMs }.median()

    private fun hasHostFilter(command: String): Boolean =
        StrategyComposer.parse(command).groups.any { group -> group.options.any { it.key == 'H' || it.key == 'j' } }

    private val order = compareByDescending<Ranked> { it.ratio }
        .thenByDescending { it.overall }
        .thenBy(nullsLast()) { it.timeMs }
        .thenBy { StrategyComposer.groupCount(it.command) }
        .thenBy { it.command.length }

    fun build(
        services: List<ServiceInput>,
        results: List<StrategyResult>,
        now: Long = System.currentTimeMillis(),
    ): ServicePlan? {
        val tested = results
            // strategies screened out by the quick test have results for a small sample only
            .filter { !it.skipped && it.siteResults.isNotEmpty() && it.command.isNotBlank() }
            .distinctBy { it.command.trim() }
        if (tested.isEmpty()) return null
        val overallScores = tested.associate { it.command to overall(it) }

        // fallback for everything outside of the services: best strategy over all sites
        val universal = tested.filterNot { hasHostFilter(it.command) }.ifEmpty { tested }
        val fallback = universal
            .map {
                Ranked(it.command, it.siteResults.sumOf { s -> s.successCount },
                    it.siteResults.sumOf { s -> s.totalCount }, overallScores.getValue(it.command), timeMs(it.siteResults))
            }
            .filter { it.ok > 0 }
            .sortedWith(order)
            .take(MAX_CANDIDATES)

        val choices = services.mapNotNull { service ->
            val sites = service.domains.map { key(it) }.filter { it.isNotEmpty() }.toSet()
            if (sites.isEmpty()) return@mapNotNull null
            val filter = sites.mapNotNull { StrategyComposer.filterDomain(it) }.distinct()
            if (filter.isEmpty()) return@mapNotNull null

            val ranked = tested.mapNotNull { result ->
                val own = result.siteResults.filter { key(it.site) in sites }
                if (own.isEmpty()) null
                else Ranked(result.command, own.sumOf { it.successCount }, own.sumOf { it.totalCount },
                    overallScores.getValue(result.command), timeMs(own))
            }.filter { it.ok > 0 }.sortedWith(order).take(MAX_CANDIDATES)

            val best = ranked.firstOrNull()
            val canaries = if (best == null) emptyList() else {
                tested.first { it.command == best.command }.siteResults
                    .filter { key(it.site) in sites && it.successCount > 0 }
                    .sortedByDescending { if (it.totalCount > 0) it.successCount.toDouble() / it.totalCount else 0.0 }
                    .map { key(it.site) }
                    .distinct()
                    .take(MAX_CANARIES)
            }

            ServiceChoice(
                id = service.id,
                name = service.name,
                filterDomains = filter,
                canaries = canaries,
                candidates = ranked.map { it.command },
                scores = ranked.map { it.percent },
            )
        }

        if (choices.none { it.candidates.isNotEmpty() } && fallback.isEmpty()) return null

        val plan = ServicePlan(
            services = choices,
            fallbackCandidates = fallback.map { it.command },
            fallbackScores = fallback.map { it.percent },
            createdAt = now,
        )
        plan.command = StrategyComposer.compose(plan)
        return plan
    }

    /**
     * Switches the service to its next candidate.
     * Returns false when there are no candidates left.
     */
    fun advance(plan: ServicePlan, serviceId: String): Boolean {
        val service = plan.services.firstOrNull { it.id == serviceId } ?: return false
        if (service.current + 1 >= service.candidates.size) return false
        service.previousCurrent = service.current
        service.current++
        plan.command = StrategyComposer.compose(plan)
        return true
    }

    /** Restores the candidate used before the last switch. */
    fun rollback(plan: ServicePlan, serviceId: String): Boolean {
        val service = plan.services.firstOrNull { it.id == serviceId } ?: return false
        val target = when {
            service.previousCurrent in service.candidates.indices && service.previousCurrent != service.current ->
                service.previousCurrent
            service.current > 0 -> service.current - 1
            else -> return false
        }
        service.current = target
        service.previousCurrent = -1
        plan.command = StrategyComposer.compose(plan)
        return true
    }

    /** Returns every service to its best candidate and clears switch-rate history. */
    fun reset(plan: ServicePlan) {
        for (service in plan.services) {
            service.current = 0
            service.previousCurrent = -1
            service.lastSwitchAt = 0L
            service.lastSwitchReason = ""
            service.switchingPaused = false
        }
        plan.fallbackCurrent = 0
        plan.healHistory.clear()
        plan.command = StrategyComposer.compose(plan)
    }
}
