package io.github.romanvht.byedpi.data

/**
 * Strategy choice for one service (one domain list).
 * candidates are ordered from best to worst, current points to the active one.
 */
data class ServiceChoice(
    val id: String = "",
    val name: String = "",
    val filterDomains: List<String> = emptyList(),
    val canaries: List<String> = emptyList(),
    val candidates: List<String> = emptyList(),
    val scores: List<Int> = emptyList(),
    var current: Int = 0,
    var previousCurrent: Int = -1,
    var lastCheckAt: Long = 0L,
    var lastCheckPassed: Int = 0,
    var lastCheckTotal: Int = 0,
    var lastSwitchAt: Long = 0L,
    var lastSwitchReason: String = "",
    var switchingPaused: Boolean = false,
) {
    val currentCommand: String?
        get() = candidates.getOrNull(current)

    val currentScore: Int
        get() = scores.getOrElse(current) { 0 }
}

/**
 * Result of per-service strategy selection.
 * command is the composed byedpi command that was applied from this plan.
 */
data class ServicePlan(
    val services: List<ServiceChoice> = emptyList(),
    val fallbackCandidates: List<String> = emptyList(),
    val fallbackScores: List<Int> = emptyList(),
    var fallbackCurrent: Int = 0,
    var command: String = "",
    val createdAt: Long = 0L,
    val healHistory: MutableList<Long> = mutableListOf(),
    var networkProfile: String = "unknown",
    /** Services whose block did not fit into the byedpi group limit and use the fallback strategy */
    var droppedServices: List<String> = emptyList(),
) {
    val fallbackCommand: String?
        get() = fallbackCandidates.getOrNull(fallbackCurrent)

    val fallbackScore: Int
        get() = fallbackScores.getOrElse(fallbackCurrent) { 0 }
}
