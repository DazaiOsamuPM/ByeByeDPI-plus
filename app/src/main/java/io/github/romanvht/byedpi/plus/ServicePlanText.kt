package io.github.romanvht.byedpi.plus

import android.content.Context
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.ServicePlan

/** Human readable description of a plan for dialogs */
object ServicePlanText {
    fun describe(context: Context, plan: ServicePlan): String = buildString {
        val fallback = plan.fallbackCommand
        for (service in plan.services) {
            val command = service.currentCommand
            append("• ").append(service.name).append(": ")
            when {
                command == null -> append(context.getString(R.string.plan_service_none))
                command == fallback -> append(context.getString(R.string.plan_service_fallback, service.currentScore))
                else -> {
                    append(context.getString(R.string.plan_service_score, service.currentScore,
                        service.current + 1, service.candidates.size))
                    append('\n').append("   ").append(command)
                }
            }
            append('\n')
        }
        val dropped = plan.services.filter { it.id in plan.droppedServices }.map { it.name }
        if (dropped.isNotEmpty()) {
            append('\n').append(context.getString(R.string.plan_dropped, dropped.joinToString())).append('\n')
        }
        append('\n')
        if (fallback != null) {
            append(context.getString(R.string.plan_fallback, plan.fallbackScore)).append('\n').append(fallback)
        } else {
            append(context.getString(R.string.plan_no_fallback))
        }
        append("\n\n")
        append(context.getString(R.string.plan_command, StrategyComposer.groupCount(plan.command)))
        append('\n').append(plan.command)
    }
}
