package io.github.romanvht.byedpi.plus

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.data.ServicePlan

/** JSON form of a service plan: storage sanitizing and sharing between devices */
object PlanCodec {
    const val FORMAT = "byebyedpi-plus-plan"
    const val VERSION = 1
    private const val MAX_TEXT = 512 * 1024
    private const val MAX_SERVICES = 64
    private val gson = Gson()

    /**
     * Shareable text of the plan: strategies and domains only, without check history,
     * switch times or the network profile of this device.
     */
    fun encode(plan: ServicePlan): String {
        val clean = ServicePlan(
            services = plan.services.map {
                ServiceChoice(id = it.id, name = it.name, filterDomains = it.filterDomains, canaries = it.canaries,
                    candidates = it.candidates, scores = it.scores, current = it.current)
            },
            fallbackCandidates = plan.fallbackCandidates,
            fallbackScores = plan.fallbackScores,
            fallbackCurrent = plan.fallbackCurrent,
            command = plan.command,
            createdAt = plan.createdAt,
        )
        val root = JsonObject()
        root.addProperty("format", FORMAT)
        root.addProperty("version", VERSION)
        root.add("plan", gson.toJsonTree(clean))
        return gson.toJson(root)
    }

    /**
     * Reads a shared plan. The command is composed again from the strategies, so options that the app
     * manages itself never get in, and the result does not depend on the command text of the sender.
     * Returns null for anything that is not a usable plan.
     */
    @Suppress("SENSELESS_COMPARISON")
    fun decode(text: String): ServicePlan? {
        if (text.length > MAX_TEXT) return null
        return try {
            val root = JsonParser.parseString(text.trim()).asJsonObject
            if (root.get("format")?.asString != FORMAT) return null
            if ((root.get("version")?.asInt ?: 0) > VERSION) return null
            val plan = gson.fromJson(root.getAsJsonObject("plan"), ServicePlan::class.java) ?: return null
            // the command is composed again below, sanitize only needs a non-empty value
            if (plan.command == null || plan.command.isBlank()) plan.command = "-"
            val safe = sanitize(plan) ?: return null
            if (safe.services.none { it.candidates.isNotEmpty() } && safe.fallbackCandidates.isEmpty()) return null
            val max = ServicePlanner.MAX_CANDIDATES
            val imported = ServicePlan(
                services = safe.services.take(MAX_SERVICES).map {
                    val candidates = it.candidates.take(max)
                    ServiceChoice(
                        id = it.id.take(64),
                        name = it.name.take(64),
                        filterDomains = it.filterDomains.mapNotNull { domain -> StrategyComposer.normalizeHost(domain) }.distinct(),
                        canaries = it.canaries.mapNotNull { site -> StrategyComposer.normalizeHost(site) }
                            .distinct().take(ServicePlanner.MAX_CANARIES),
                        candidates = candidates,
                        scores = it.scores.take(max).map { score -> score.coerceIn(0, 100) },
                        current = it.current.coerceIn(0, (candidates.size - 1).coerceAtLeast(0)),
                    )
                },
                fallbackCandidates = safe.fallbackCandidates.take(max),
                fallbackScores = safe.fallbackScores.take(max).map { score -> score.coerceIn(0, 100) },
                fallbackCurrent = safe.fallbackCurrent.coerceIn(0, (safe.fallbackCandidates.take(max).size - 1).coerceAtLeast(0)),
                createdAt = safe.createdAt,
            )
            imported.command = StrategyComposer.compose(imported)
            imported.takeIf { it.command.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** Gson ignores Kotlin nullability, rebuild the plan with safe values. */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    fun sanitize(plan: ServicePlan?): ServicePlan? {
        if (plan == null) return null
        val command = plan.command ?: return null
        if (command.isBlank()) return null
        val services = (plan.services ?: emptyList()).filter { it != null }.map { service ->
            ServiceChoice(
                id = service.id ?: "",
                name = service.name ?: "",
                filterDomains = (service.filterDomains ?: emptyList()).filterNotNull(),
                canaries = (service.canaries ?: emptyList()).filterNotNull(),
                candidates = (service.candidates ?: emptyList()).filterNotNull(),
                scores = (service.scores ?: emptyList()).filterNotNull(),
                current = service.current.coerceIn(0, (service.candidates?.lastIndex ?: 0).coerceAtLeast(0)),
                previousCurrent = service.previousCurrent,
                lastCheckAt = service.lastCheckAt,
                lastCheckPassed = service.lastCheckPassed,
                lastCheckTotal = service.lastCheckTotal,
                lastSwitchAt = service.lastSwitchAt,
                lastSwitchReason = service.lastSwitchReason ?: "",
                switchingPaused = service.switchingPaused,
            )
        }
        return ServicePlan(
            services = services,
            fallbackCandidates = (plan.fallbackCandidates ?: emptyList()).filterNotNull(),
            fallbackScores = (plan.fallbackScores ?: emptyList()).filterNotNull(),
            fallbackCurrent = plan.fallbackCurrent,
            command = command,
            createdAt = plan.createdAt,
            healHistory = (plan.healHistory ?: mutableListOf()).filterNotNull().toMutableList(),
            networkProfile = plan.networkProfile ?: "unknown",
            droppedServices = (plan.droppedServices ?: emptyList()).filterNotNull(),
        )
    }
}
