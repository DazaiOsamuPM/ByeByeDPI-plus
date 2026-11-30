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
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.mode
import io.github.romanvht.byedpi.utility.registerNotificationChannel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Main-process part of self-healing: switches failing services to their next strategy */
object SelfHealing {
    const val PREF_ENABLED = "self_heal_enabled"
    const val PREF_INTERVAL = "self_heal_interval"
    const val PREF_AUTO_RETEST = "self_heal_auto_retest"

    private const val TAG = "SelfHealing"
    private const val CHANNEL = "ByeDPI self-healing"
    private const val NOTIFICATION_ID = 7
    private const val MAX_HEALS = 4
    private const val HEAL_WINDOW = 6 * 60 * 60 * 1000L

    private val mutex = Mutex()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "Self-healing task failed", error)
        }
    )
    private var retestMode: Mode? = null

    /** Builds a plan for the active domain lists out of strategy test results */
    fun buildPlan(context: Context, results: List<StrategyResult>): ServicePlan? {
        val services = DomainListUtils.getLists(context)
            .filter { it.isActive && it.domains.isNotEmpty() }
            .map { ServicePlanner.ServiceInput(it.id, it.name, it.domains) }
        return ServicePlanner.build(services, results.filter { it.isCompleted })
    }

    /** Stores the plan and makes its command the active command line */
    fun savePlan(context: Context, plan: ServicePlan) {
        ServicePlanStore.save(context, plan)
        context.getPreferences().edit(commit = true) {
            putString("byedpi_cmd_args", plan.command)
            putBoolean("byedpi_enable_cmd_settings", true)
        }
    }

    suspend fun onServicesFailing(context: Context, failing: List<String>, command: String) = mutex.withLock {
        val app = context.applicationContext
        if (TestService.isRunning) return@withLock
        val prefs = app.getPreferences()
        if (!prefs.getBoolean(PREF_ENABLED, true)) return@withLock
        val plan = withContext(Dispatchers.IO) { ServicePlanStore.load(app) } ?: return@withLock
        if (plan.command != command || prefs.getCmdArgs().trim() != plan.command.trim()) return@withLock

        val now = System.currentTimeMillis()
        plan.healHistory.removeAll { now - it > HEAL_WINDOW || it > now }
        fun name(id: String) = plan.services.firstOrNull { it.id == id }?.name ?: id

        if (plan.healHistory.size >= MAX_HEALS) {
            notify(app, app.getString(R.string.heal_limit_text, failing.joinToString { name(it) }), retest = true)
            return@withLock
        }

        val switched = mutableListOf<String>()
        val exhausted = mutableListOf<String>()
        for (id in failing) {
            if (ServicePlanner.advance(plan, id)) switched += name(id) else exhausted += name(id)
        }

        if (switched.isEmpty()) {
            if (prefs.getBoolean(PREF_AUTO_RETEST, false)) {
                plan.healHistory += now
                withContext(Dispatchers.IO) { ServicePlanStore.save(app, plan) }
                startRetest(app)
            } else {
                notify(app, app.getString(R.string.heal_exhausted_text, exhausted.joinToString()), retest = true)
            }
            return@withLock
        }

        plan.healHistory += now
        withContext(Dispatchers.IO) { savePlan(app, plan) }
        val mode = NativeEngine.running(app)?.first
        val restarted = mode == null || restart(app, mode)
        val text = buildString {
            append(app.getString(R.string.heal_switched_text, switched.joinToString()))
            if (exhausted.isNotEmpty()) append('\n').append(app.getString(R.string.heal_exhausted_text, exhausted.joinToString()))
            if (!restarted) append('\n').append(app.getString(R.string.heal_restart_needed))
        }
        notify(app, text, retest = exhausted.isNotEmpty(), startMode = if (restarted) null else mode)
    }

    /** Runs the full strategy test and applies the per-service plan when it finishes */
    fun startRetest(context: Context) {
        val app = context.applicationContext
        if (TestService.isRunning) return
        retestMode = NativeEngine.running(app)?.first ?: app.getPreferences().mode()
        TestService.start(app, autoApply = true)
    }

    /** Called by TestService after a test started with autoApply has completed */
    fun onRetestFinished(context: Context, results: List<StrategyResult>) {
        val app = context.applicationContext
        val mode = retestMode ?: app.getPreferences().mode()
        retestMode = null
        scope.launch {
            val plan = withContext(Dispatchers.IO) { buildPlan(app, results) }
            if (plan == null) {
                notify(app, app.getString(R.string.heal_retest_failed), retest = true)
                return@launch
            }
            withContext(Dispatchers.IO) {
                savePlan(app, plan)
                HistoryUtils(app).addCommand(plan.command)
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

    /**
     * Android 12+ forbids starting foreground services from the background.
     * VPN apps and apps without battery optimization are exempt.
     */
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
