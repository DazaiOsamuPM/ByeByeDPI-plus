package io.github.romanvht.byedpi.plus

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.google.gson.Gson
import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.data.ServicePlan
import java.io.File
import java.io.FileNotFoundException

/** Keeps the active plan and its per-network copies in filesDir, readable from both app processes. */
object ServicePlanStore {
    private const val TAG = "ServicePlanStore"
    private const val FILE_NAME = "service_plan.json"
    private const val PROFILE_PREFIX = "service_plan_"
    private const val PROFILE_SUFFIX = ".json"
    private val lock = Any()
    private val gson = Gson()

    private fun activeFile(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))

    private fun safeProfile(profile: String?): String =
        profile?.takeIf { it.matches(Regex("[a-z0-9_-]{1,32}")) } ?: "unknown"

    private fun profileFile(context: Context, profile: String) = AtomicFile(File(
        context.applicationContext.filesDir,
        PROFILE_PREFIX + safeProfile(profile) + PROFILE_SUFFIX,
    ))

    /** The command currently used by the engine, independent of the detected network. */
    fun load(context: Context): ServicePlan? = synchronized(lock) { read(activeFile(context)) }

    /** Loads a saved network profile. An active legacy plan is accepted when it declares the same profile. */
    fun loadProfile(context: Context, profile: String): ServicePlan? = synchronized(lock) {
        read(profileFile(context, profile)) ?: read(activeFile(context))?.takeIf {
            safeProfile(it.networkProfile) == safeProfile(profile)
        }
    }

    /** Saves both the active command and the corresponding network profile. */
    fun save(context: Context, plan: ServicePlan) = synchronized(lock) {
        plan.networkProfile = safeProfile(plan.networkProfile)
        if (plan.networkProfile != "unknown") write(profileFile(context, plan.networkProfile), plan)
        write(activeFile(context), plan)
    }

    fun clear(context: Context) = synchronized(lock) {
        activeFile(context).delete()
    }

    fun clearAll(context: Context) = synchronized(lock) {
        val directory = context.applicationContext.filesDir
        activeFile(context).delete()
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith(PROFILE_PREFIX) && file.name.endsWith(PROFILE_SUFFIX)) file.delete()
        }
    }

    private fun read(file: AtomicFile): ServicePlan? {
        return try {
            val text = file.readFully().toString(Charsets.UTF_8)
            sanitize(gson.fromJson(text, ServicePlan::class.java))
        } catch (_: FileNotFoundException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read service plan", e)
            null
        }
    }

    private fun write(file: AtomicFile, plan: ServicePlan) {
        val output = file.startWrite()
        try {
            output.write(gson.toJson(plan).toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    /** Gson ignores Kotlin nullability, rebuild the plan with safe values. */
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
            networkProfile = safeProfile(plan.networkProfile),
        )
    }
}
