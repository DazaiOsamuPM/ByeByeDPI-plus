package io.github.romanvht.byedpi.plus

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.activities.MainActivity
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.Mode
import io.github.romanvht.byedpi.data.RESTART_ACTION
import io.github.romanvht.byedpi.data.ServicePlan
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.receiver.HealReceiver
import io.github.romanvht.byedpi.receiver.ServiceActionReceiver
import io.github.romanvht.byedpi.services.NativeEngine
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.DomainListUtils
import io.github.romanvht.byedpi.utility.HistoryUtils
import io.github.romanvht.byedpi.utility.PermissionUtils
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getCmdEnable
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.mode
import io.github.romanvht.byedpi.utility.registerNotificationChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Main-process coordination for checks, per-network plans and self-healing. */
object SelfHealing {
    const val PREF_ENABLED = "self_heal_enabled"
    const val PREF_INTERVAL = "self_heal_interval"
    const val PREF_AUTO_RETEST = "self_heal_auto_retest"

    private const val TAG = "SelfHealing"
    private const val CHANNEL = "ByeDPI self-healing"
    private const val NOTIFICATION_ID = 7
    private const val MAX_HEALS = 4
    private const val HEAL_WINDOW = 6 * 60 * 60 * 1000L
    private const val PROFILE_RETEST_WINDOW = 10 * 60 * 1000L

    enum class ActionStatus {
        SUCCESS, NO_PLAN, NOT_RUNNING, INACTIVE, NO_CHANGES, BUSY, RESTART_NEEDED, FAILED
    }

    data class ActionOutcome(val status: ActionStatus, val count: Int = 0)

    private data class Baseline(val passed: Int, val total: Int) {
        val ratio: Double get() = if (total > 0) passed.toDouble() / total else 0.0
    }

    private data class Verification(
        val kept: List<String>,
        val rolledBack: List<String>,
        val restartNeeded: Boolean,
    )

    private data class RetestRequest(
        val mode: Mode,
        val command: String,
        val networkProfile: String,
        val domainsSignature: Int,
    )

    private val mutex = Mutex()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "Self-healing task failed", error)
        }
    )
    private const val PREF_RETEST_MODE = "plus_retest_mode"
    private const val PREF_RETEST_COMMAND = "plus_retest_command"
    private const val PREF_RETEST_NETWORK = "plus_retest_network"
    private const val PREF_RETEST_DOMAINS = "plus_retest_domains"

    /** Kept in preferences, so a retest killed together with the process is still reported later. */
    private fun loadRetestRequest(context: Context): RetestRequest? {
        val prefs = context.getPreferences()
        val mode = prefs.getString(PREF_RETEST_MODE, null)
            ?.let { name -> Mode.entries.firstOrNull { it.name == name } } ?: return null
        return RetestRequest(
            mode = mode,
            command = prefs.getString(PREF_RETEST_COMMAND, null) ?: "",
            networkProfile = prefs.getString(PREF_RETEST_NETWORK, null) ?: NetworkProfiles.UNKNOWN,
            domainsSignature = prefs.getInt(PREF_RETEST_DOMAINS, 0),
        )
    }

    private fun saveRetestRequest(context: Context, request: RetestRequest?) {
        context.getPreferences().edit(commit = true) {
            if (request == null) {
                remove(PREF_RETEST_MODE)
                remove(PREF_RETEST_COMMAND)
                remove(PREF_RETEST_NETWORK)
                remove(PREF_RETEST_DOMAINS)
            } else {
                putString(PREF_RETEST_MODE, request.mode.name)
                putString(PREF_RETEST_COMMAND, request.command)
                putString(PREF_RETEST_NETWORK, request.networkProfile)
                putInt(PREF_RETEST_DOMAINS, request.domainsSignature)
            }
        }
    }

    /** Takes the pending automatic retest request, if any. */
    private fun takeRetestRequest(context: Context): RetestRequest? =
        loadRetestRequest(context)?.also { saveRetestRequest(context, null) }

    /**
     * Reports an automatic retest that ended together with the app process (no test is running,
     * but its request is still stored). Safe to call on every app start.
     */
    fun recoverInterruptedRetest(context: Context) {
        if (TestService.isRunning) return
        val app = context.applicationContext
        val request = takeRetestRequest(app) ?: return
        profileRetest = null
        notify(app, app.getString(R.string.heal_retest_interrupted), retest = true, startMode = request.mode)
    }
    private var profileRetest: Pair<String, Long>? = null

    /** Builds a plan for the active domain lists out of strategy test results. */
    fun buildPlan(context: Context, results: List<StrategyResult>): ServicePlan? {
        val services = DomainListUtils.getLists(context)
            .filter { it.isActive && it.domains.isNotEmpty() }
            .map { ServicePlanner.ServiceInput(it.id, it.name, it.domains) }
        return ServicePlanner.build(services, results.filter { it.isCompleted })?.also {
            it.networkProfile = NetworkProfiles.current(context)
        }
    }

    /** Stores the plan and makes its command the active command line. */
    fun savePlan(context: Context, plan: ServicePlan) {
        ServicePlanStore.save(context, plan)
        context.getPreferences().edit(commit = true) {
            putString("byedpi_cmd_args", plan.command)
            putBoolean("byedpi_enable_cmd_settings", true)
        }
    }

    /** Records scheduled native-process checks without changing any selected strategy. */
    suspend fun onHealthResults(
        context: Context,
        command: String,
        network: String,
        results: List<ServiceHealthResult>,
    ) = mutex.withLock {
        val app = context.applicationContext
        val plan = withContext(Dispatchers.IO) { ServicePlanStore.load(app) } ?: return@withLock
        if (plan.command != command || plan.networkProfile != network || !isActive(app, plan)) return@withLock
        withContext(Dispatchers.IO) {
            applyHealthResults(app, plan, results, "check")
            ServicePlanStore.save(app, plan)
        }
    }

    /** Runs an on-demand check through the currently running local proxy. */
    suspend fun checkNow(context: Context): ActionOutcome = mutex.withLock {
        val app = context.applicationContext
        if (TestService.isRunning) return@withLock ActionOutcome(ActionStatus.BUSY)
        if (NativeEngine.running(app) == null) return@withLock ActionOutcome(ActionStatus.NOT_RUNNING)
        val prefs = app.getPreferences()
        val plan = withContext(Dispatchers.IO) { ServicePlanStore.load(app) }
            ?: return@withLock ActionOutcome(ActionStatus.NO_PLAN)
        if (!prefs.getCmdEnable() || prefs.getCmdArgs().trim() != plan.command.trim()) {
            return@withLock ActionOutcome(ActionStatus.INACTIVE)
        }
        val watched = plan.services.filter { it.currentCommand != null && it.canaries.isNotEmpty() }
        if (watched.isEmpty()) return@withLock ActionOutcome(ActionStatus.NO_CHANGES)
        try {
            val config = withContext(Dispatchers.IO) { NativeEngine.configuration(app) }
            val results = withContext(Dispatchers.IO) {
                ServiceHealthChecker(config.host, config.port).check(watched)
            }
            withContext(Dispatchers.IO) {
                applyHealthResults(app, plan, results, "manual_check")
                ServicePlanStore.save(app, plan)
            }
            ActionOutcome(ActionStatus.SUCCESS, results.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Manual health check failed", e)
            ActionOutcome(ActionStatus.FAILED)
        }
    }

    /** Restores the previous candidates from the latest automatic switch group. */
    suspend fun rollbackLatest(context: Context): ActionOutcome = mutex.withLock {
        val app = context.applicationContext
        val plan = loadActivePlan(app) ?: return@withLock ActionOutcome(ActionStatus.NO_PLAN)
        if (!isActive(app, plan)) return@withLock ActionOutcome(ActionStatus.INACTIVE)
        val candidates = plan.services.filter {
            it.previousCurrent in it.candidates.indices && it.previousCurrent != it.current
        }
        if (candidates.isEmpty()) return@withLock ActionOutcome(ActionStatus.NO_CHANGES)
        val latest = candidates.maxOf { it.lastSwitchAt }
        val selected = candidates.filter { it.lastSwitchAt == latest }
        val now = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            for (service in selected) {
                if (ServicePlanner.rollback(plan, service.id)) {
                    service.switchingPaused = true
                    service.lastSwitchAt = now
                    service.lastSwitchReason = "manual_rollback"
                    DiagnosticJournal.record(app, "rollback", service.id, service.name,
                        plan.networkProfile, "manual", "previous_strategy", now)
                }
            }
            savePlan(app, plan)
        }
        restartAfterAction(app, selected.size)
    }

    /** Restores the best candidates, resumes automatic switching and clears rate-limit history. */
    suspend fun reset(context: Context): ActionOutcome = mutex.withLock {
        val app = context.applicationContext
        val plan = loadActivePlan(app) ?: return@withLock ActionOutcome(ActionStatus.NO_PLAN)
        if (!isActive(app, plan)) return@withLock ActionOutcome(ActionStatus.INACTIVE)
        withContext(Dispatchers.IO) {
            ServicePlanner.reset(plan)
            savePlan(app, plan)
            DiagnosticJournal.record(app, "reset", network = plan.networkProfile, outcome = "best_strategies")
        }
        restartAfterAction(app, plan.services.size)
    }

    /** Applies a plan shared from another device as the plan of the current network. */
    suspend fun importPlan(context: Context, plan: ServicePlan): ActionOutcome = mutex.withLock {
        val app = context.applicationContext
        if (TestService.isRunning) return@withLock ActionOutcome(ActionStatus.BUSY)
        withContext(Dispatchers.IO) {
            plan.networkProfile = NetworkProfiles.current(app)
            plan.healHistory.clear()
            savePlan(app, plan)
            HistoryUtils(app).addCommand(plan.command)
            DiagnosticJournal.record(app, "import", network = plan.networkProfile, outcome = "plan_applied")
        }
        restartAfterAction(app, plan.services.size)
    }

    private suspend fun restartAfterAction(context: Context, count: Int): ActionOutcome {
        val mode = NativeEngine.running(context)?.first
            ?: return ActionOutcome(ActionStatus.SUCCESS, count)
        return if (restart(context, mode)) ActionOutcome(ActionStatus.SUCCESS, count)
        else ActionOutcome(ActionStatus.RESTART_NEEDED, count)
    }

    private suspend fun loadActivePlan(context: Context): ServicePlan? =
        withContext(Dispatchers.IO) { ServicePlanStore.load(context) }

    private fun isActive(context: Context, plan: ServicePlan): Boolean {
        val prefs = context.getPreferences()
        return prefs.getCmdEnable() && prefs.getCmdArgs().trim() == plan.command.trim()
    }

    /** Advances failing services and verifies the replacement before keeping it. */
    suspend fun onServicesFailing(context: Context, failing: List<String>, command: String) = mutex.withLock {
        val app = context.applicationContext
        if (TestService.isRunning) return@withLock
        val prefs = app.getPreferences()
        if (!prefs.getBoolean(PREF_ENABLED, true)) return@withLock
        val plan = loadActivePlan(app) ?: return@withLock
        if (plan.command != command || !isActive(app, plan)) return@withLock

        val now = System.currentTimeMillis()
        plan.healHistory.removeAll { now - it > HEAL_WINDOW || it > now }
        fun name(id: String) = plan.services.firstOrNull { it.id == id }?.name ?: id
        val requested = failing.distinct()
        val paused = requested.filter { id -> plan.services.firstOrNull { it.id == id }?.switchingPaused == true }
        val eligible = requested - paused.toSet()
        if (eligible.isEmpty()) {
            withContext(Dispatchers.IO) {
                DiagnosticJournal.record(app, "self_heal", network = plan.networkProfile,
                    outcome = "paused", detail = "verification_rollback")
            }
            notify(app, app.getString(R.string.heal_paused_text, paused.joinToString { name(it) }), retest = true)
            return@withLock
        }

        if (plan.healHistory.size >= MAX_HEALS) {
            notify(app, app.getString(R.string.heal_limit_text, eligible.joinToString { name(it) }), retest = true)
            return@withLock
        }

        val switched = mutableListOf<String>()
        val switchedNames = mutableListOf<String>()
        val exhausted = mutableListOf<String>()
        val baseline = HashMap<String, Baseline>()
        for (id in eligible) {
            val service = plan.services.firstOrNull { it.id == id } ?: continue
            baseline[id] = Baseline(service.lastCheckPassed, service.lastCheckTotal)
            if (ServicePlanner.advance(plan, id)) {
                service.lastSwitchAt = now
                service.lastSwitchReason = "health_check_failed"
                switched += id
                switchedNames += service.name
            } else {
                exhausted += service.name
            }
        }

        if (switched.isEmpty()) {
            if (prefs.getBoolean(PREF_AUTO_RETEST, false)) {
                plan.healHistory += now
                withContext(Dispatchers.IO) {
                    ServicePlanStore.save(app, plan)
                    DiagnosticJournal.record(app, "self_heal", network = plan.networkProfile,
                        outcome = "retest", detail = "candidates_exhausted")
                }
                startRetest(app)
            } else {
                notify(app, app.getString(R.string.heal_exhausted_text, exhausted.joinToString()), retest = true)
            }
            return@withLock
        }

        plan.healHistory += now
        withContext(Dispatchers.IO) {
            savePlan(app, plan)
            for (id in switched) {
                val service = plan.services.first { it.id == id }
                DiagnosticJournal.record(app, "switch", id, service.name, plan.networkProfile,
                    "next_strategy", "health_check_failed", now)
            }
        }
        val mode = NativeEngine.running(app)?.first
        val restarted = mode != null && restart(app, mode)
        var verification: Verification? = null
        if (restarted) {
            verification = verifySwitches(app, plan, switched, baseline)
        } else {
            withContext(Dispatchers.IO) {
                DiagnosticJournal.record(app, "verification", network = plan.networkProfile,
                    outcome = "unavailable", detail = "restart_failed")
            }
        }

        val text = buildString {
            append(app.getString(R.string.heal_switched_text, switchedNames.joinToString()))
            if (exhausted.isNotEmpty()) {
                append('\n').append(app.getString(R.string.heal_exhausted_text, exhausted.joinToString()))
            }
            verification?.let {
                if (it.kept.isNotEmpty()) {
                    append('\n').append(app.getString(R.string.heal_verified_text, it.kept.joinToString()))
                }
                if (it.rolledBack.isNotEmpty()) {
                    append('\n').append(app.getString(R.string.heal_rollback_text, it.rolledBack.joinToString()))
                }
                if (it.restartNeeded) append('\n').append(app.getString(R.string.heal_restart_needed))
            }
            if (!restarted) append('\n').append(app.getString(R.string.heal_restart_needed))
        }
        notify(app, text, retest = exhausted.isNotEmpty(),
            startMode = if (!restarted || verification?.restartNeeded == true) mode else null)
    }

    /** Must be called with [mutex] held; helpers below deliberately do not acquire it again. */
    private suspend fun verifySwitches(
        context: Context,
        plan: ServicePlan,
        switched: List<String>,
        baseline: Map<String, Baseline>,
    ): Verification {
        val services = switched.mapNotNull { id -> plan.services.firstOrNull { it.id == id } }
        if (services.isEmpty()) return Verification(emptyList(), emptyList(), restartNeeded = false)
        return try {
            delay(750)
            val config = withContext(Dispatchers.IO) { NativeEngine.configuration(context) }
            val results = withContext(Dispatchers.IO) {
                ServiceHealthChecker(config.host, config.port).check(services)
            }
            val byId = results.associateBy { it.serviceId }
            val kept = mutableListOf<String>()
            val rolledBack = mutableListOf<String>()
            val now = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                applyHealthResults(context, plan, results, "verification")
                for (service in services) {
                    val result = byId[service.id] ?: continue
                    val old = baseline[service.id] ?: Baseline(0, 0)
                    val newRatio = if (result.total > 0) result.passed.toDouble() / result.total else 0.0
                    val worse = newRatio < old.ratio
                    // A completely failing replacement is not an improvement over a failing original.
                    if (worse || result.passed == 0) {
                        if (ServicePlanner.rollback(plan, service.id)) {
                            service.switchingPaused = true
                            service.lastSwitchAt = now
                            service.lastSwitchReason = if (worse) "rollback_worse" else "rollback_failed"
                            rolledBack += service.name
                            DiagnosticJournal.record(context, "rollback", service.id, service.name,
                                plan.networkProfile, "automatic", service.lastSwitchReason, now)
                        }
                    } else {
                        kept += service.name
                    }
                }
                if (rolledBack.isNotEmpty()) savePlan(context, plan) else ServicePlanStore.save(context, plan)
            }
            val restartNeeded = rolledBack.isNotEmpty() && NativeEngine.running(context)?.first?.let {
                !restart(context, it)
            } == true
            Verification(kept, rolledBack, restartNeeded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Post-switch verification failed", e)
            val rolledBack = mutableListOf<String>()
            val now = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                DiagnosticJournal.record(context, "verification", network = plan.networkProfile,
                    outcome = "unavailable", detail = "probe_failed")
                // Never keep a replacement that could not be verified at all.
                for (service in services) {
                    if (ServicePlanner.rollback(plan, service.id)) {
                        service.switchingPaused = true
                        service.lastSwitchAt = now
                        service.lastSwitchReason = "rollback_failed"
                        rolledBack += service.name
                        DiagnosticJournal.record(context, "rollback", service.id, service.name,
                            plan.networkProfile, "automatic", "verification_unavailable", now)
                    }
                }
                if (rolledBack.isNotEmpty()) savePlan(context, plan) else ServicePlanStore.save(context, plan)
            }
            val restartNeeded = rolledBack.isNotEmpty() && NativeEngine.running(context)?.first?.let {
                !restart(context, it)
            } == true
            Verification(emptyList(), rolledBack, restartNeeded)
        }
    }

    private fun applyHealthResults(
        context: Context,
        plan: ServicePlan,
        results: List<ServiceHealthResult>,
        type: String,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        for (result in results) {
            val service = plan.services.firstOrNull { it.id == result.serviceId } ?: continue
            service.lastCheckAt = timestamp
            service.lastCheckPassed = result.passed.coerceAtLeast(0)
            service.lastCheckTotal = result.total.coerceAtLeast(0)
            val outcome = when {
                result.total <= 0 -> "unavailable"
                result.passed > 0 -> "passed"
                else -> "failed"
            }
            DiagnosticJournal.record(context, type, service.id, service.name, plan.networkProfile,
                outcome, "passed_${result.passed.coerceAtLeast(0)}_of_${result.total.coerceAtLeast(0)}", timestamp)
        }
    }

    /** Activates a saved transport profile, or starts a fresh test when that profile is unknown. */
    suspend fun onNetworkChanged(context: Context, profile: String) = mutex.withLock {
        val app = context.applicationContext
        if (profile == NetworkProfiles.UNKNOWN || TestService.isRunning) return@withLock
        val prefs = app.getPreferences()
        if (!prefs.getBoolean(PREF_ENABLED, true)) return@withLock
        val current = loadActivePlan(app) ?: return@withLock
        if (current.networkProfile == profile || !isActive(app, current)) return@withLock
        val now = System.currentTimeMillis()
        val saved = withContext(Dispatchers.IO) { ServicePlanStore.loadProfile(app, profile) }
        if (saved != null) {
            saved.networkProfile = profile
            withContext(Dispatchers.IO) {
                savePlan(app, saved)
                DiagnosticJournal.record(app, "network", network = profile,
                    outcome = "profile_applied", timestamp = now)
            }
            val mode = NativeEngine.running(app)?.first
            val restarted = mode == null || restart(app, mode)
            if (!restarted) {
                notify(app, app.getString(R.string.heal_network_applied, profile), retest = false, startMode = mode)
            }
            return@withLock
        }

        val last = profileRetest
        if (last?.first == profile && now - last.second < PROFILE_RETEST_WINDOW) return@withLock
        profileRetest = profile to now
        withContext(Dispatchers.IO) {
            DiagnosticJournal.record(app, "network", network = profile,
                outcome = "profile_missing", detail = "retest_requested", timestamp = now)
        }
        if (NativeEngine.running(app) != null) startRetest(app)
    }

    /** Runs the full strategy test and applies it only if its inputs are still current. */
    fun startRetest(context: Context) {
        val app = context.applicationContext
        if (TestService.isRunning) return
        val prefs = app.getPreferences()
        val request = RetestRequest(
            mode = NativeEngine.running(app)?.first ?: prefs.mode(),
            command = prefs.getCmdArgs().trim(),
            networkProfile = NetworkProfiles.current(app),
            domainsSignature = domainsSignature(app),
        )
        saveRetestRequest(app, request)
        if (!TestService.start(app, autoApply = true)) {
            if (loadRetestRequest(app) == request) saveRetestRequest(app, null)
            profileRetest = null
            notify(app, app.getString(R.string.heal_retest_start_failed), retest = false)
        }
    }

    fun onRetestInterrupted(context: Context) {
        val app = context.applicationContext
        val request = takeRetestRequest(app) ?: return
        profileRetest = null
        notify(app, app.getString(R.string.heal_retest_interrupted), retest = true, startMode = request.mode)
    }

    /** Called by TestService after a test started with autoApply has completed. */
    fun onRetestFinished(context: Context, results: List<StrategyResult>) {
        val app = context.applicationContext
        val request = takeRetestRequest(app) ?: return
        profileRetest = null
        val mode = request.mode
        scope.launch {
            mutex.withLock {
                val current = withContext(Dispatchers.IO) {
                    app.getPreferences().getCmdArgs().trim() == request.command &&
                        NetworkProfiles.current(app) == request.networkProfile &&
                        domainsSignature(app) == request.domainsSignature
                }
                if (!current) {
                    withContext(Dispatchers.IO) {
                        DiagnosticJournal.record(app, "retest", network = request.networkProfile,
                            outcome = "discarded", detail = "inputs_changed")
                    }
                    notify(app, app.getString(R.string.heal_retest_outdated), retest = true, startMode = mode)
                    return@withLock
                }
                val plan = withContext(Dispatchers.IO) { buildPlan(app, results) }
                if (plan == null) {
                    notify(app, app.getString(R.string.heal_retest_failed), retest = true, startMode = mode)
                    return@withLock
                }
                withContext(Dispatchers.IO) {
                    savePlan(app, plan)
                    HistoryUtils(app).addCommand(plan.command)
                    DiagnosticJournal.record(app, "retest", network = plan.networkProfile,
                        outcome = "plan_applied")
                }
                val started = canStartInBackground(app, mode) && try {
                    ServiceManager.waitStart(app, mode)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start service after retest", e)
                    false
                }
                val text = buildString {
                    append(app.getString(R.string.heal_retest_done))
                    if (!started) append('\n').append(app.getString(R.string.heal_restart_needed))
                }
                notify(app, text, retest = false, startMode = if (started) null else mode)
            }
        }
    }

    private fun domainsSignature(context: Context): Int = DomainListUtils.getLists(context)
        .filter { it.isActive }
        .map { it.id to it.domains.sorted() }
        .sortedBy { it.first }
        .hashCode()

    private suspend fun restart(context: Context, mode: Mode): Boolean {
        if (!canStartInBackground(context, mode)) return false
        return try {
            ServiceManager.handleAction(context, RESTART_ACTION, mode)
            appStatus.first == AppStatus.Running
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restart service", e)
            false
        }
    }

    /** Android 12+ forbids starting foreground services from the background, with limited exemptions. */
    private fun canStartInBackground(context: Context, mode: Mode): Boolean = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> true
        mode == Mode.VPN -> VpnService.prepare(context) == null
        else -> PermissionUtils.isBatteryOptimizationDisabled(context)
    }

    private fun notify(context: Context, text: String, retest: Boolean, startMode: Mode? = null) {
        try {
            registerNotificationChannel(context, CHANNEL, R.string.heal_channel)
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val builder = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.heal_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(
                    PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                )
            if (startMode != null) {
                builder.addAction(0, context.getString(R.string.service_start_btn), PendingIntent.getBroadcast(
                    context, 71,
                    Intent(context, ServiceActionReceiver::class.java).setAction(RESTART_ACTION)
                        .putExtra(ServiceActionReceiver.EXTRA_MODE, startMode.name),
                    flags,
                ))
            }
            if (retest) {
                builder.addAction(0, context.getString(R.string.heal_action_retest), PendingIntent.getBroadcast(
                    context, 72,
                    Intent(context, HealReceiver::class.java).setAction(HealReceiver.ACTION_RETEST),
                    flags,
                ))
            }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, builder.build())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show notification", e)
        }
    }
}
