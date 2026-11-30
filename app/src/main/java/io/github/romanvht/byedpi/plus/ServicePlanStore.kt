package io.github.romanvht.byedpi.plus

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.google.gson.Gson
import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.data.ServicePlan
import java.io.File
import java.io.FileNotFoundException

/** Keeps the per-service plan in filesDir, readable from both app processes */
object ServicePlanStore {
    private const val TAG = "ServicePlanStore"
    private const val FILE_NAME = "service_plan.json"
    private val lock = Any()
    private val gson = Gson()

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))

    fun load(context: Context): ServicePlan? = synchronized(lock) {
        try {
            val text = file(context).readFully().toString(Charsets.UTF_8)
            sanitize(gson.fromJson(text, ServicePlan::class.java))
        } catch (_: FileNotFoundException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read service plan", e)
            null
        }
    }

    fun save(context: Context, plan: ServicePlan) = synchronized(lock) {
        val target = file(context)
        val output = target.startWrite()
        try {
            output.write(gson.toJson(plan).toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }

    fun clear(context: Context) = synchronized(lock) {
        file(context).delete()
    }

    /** Gson ignores Kotlin nullability, rebuild the plan with safe values */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    private fun sanitize(plan: ServicePlan?): ServicePlan? {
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
                current = service.current,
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
        )
    }
}
