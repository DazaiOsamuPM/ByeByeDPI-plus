package io.github.romanvht.byedpi.plus

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import io.github.romanvht.byedpi.data.ServiceChoice
import io.github.romanvht.byedpi.receiver.HealReceiver
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getCmdEnable
import io.github.romanvht.byedpi.utility.getIntStringNotNull
import io.github.romanvht.byedpi.utility.getPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Periodically checks canary sites through the local proxy and reports results to the main process. */
internal class HealthMonitor(context: Context, host: String, port: Int) {
    companion object {
        private const val TAG = "HealthMonitor"
        private const val FIRST_CHECK_DELAY = 60_000L
        private const val RECHECK_DELAY = 60_000L
        private const val OFFLINE_DELAY = 60_000L
        private const val FAILURES_REQUIRED = 2
    }

    private val context = context.applicationContext
    private val checker = ServiceHealthChecker(host, port)
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                monitor()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Health monitor failed", e)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun monitor() {
        val prefs = context.getPreferences()
        if (!prefs.getBoolean(SelfHealing.PREF_ENABLED, true) || !prefs.getCmdEnable()) return
        val plan = ServicePlanStore.load(context) ?: return
        if (prefs.getCmdArgs().trim() != plan.command.trim()) {
            Log.i(TAG, "Command differs from the service plan, monitoring disabled")
            return
        }
        val watched = plan.services.filter { it.currentCommand != null && it.canaries.isNotEmpty() }
        if (watched.isEmpty()) return
        val interval = prefs.getIntStringNotNull(SelfHealing.PREF_INTERVAL, 15).coerceIn(5, 720) * 60_000L
        val failures = HashMap<String, Int>()
        Log.i(TAG, "Monitoring ${watched.size} services every ${interval / 60_000} min")

        delay(FIRST_CHECK_DELAY)
        while (true) {
            val detectedProfile = NetworkProfiles.current(context)
            if (detectedProfile != NetworkProfiles.UNKNOWN && detectedProfile != plan.networkProfile) {
                reportNetwork(detectedProfile)
                delay(RECHECK_DELAY)
                continue
            }
            if (!networkValidated()) {
                delay(OFFLINE_DELAY)
                continue
            }
            val results = checker.check(watched)
            reportChecks(plan.command, plan.networkProfile, results)
            for (result in results) {
                if (result.successful) failures.remove(result.serviceId)
                else failures[result.serviceId] = (failures[result.serviceId] ?: 0) + 1
                Log.i(TAG, "${result.serviceName}: ${result.passed}/${result.total}")
            }
            val failing = failures.filterValues { it >= FAILURES_REQUIRED }.keys.toList()
            if (failing.isNotEmpty() && networkValidated()) {
                report(plan.command, failing)
                // A restart normally cancels this monitor. If healing is paused, exhausted or
                // cannot restart the engine, keep observing instead of stopping forever.
                failing.forEach(failures::remove)
                delay(interval)
                continue
            }
            delay(if (failures.isEmpty()) interval else RECHECK_DELAY)
        }
    }

    /** True when some non-VPN network is validated by the system (so a failure is not just "no internet"). */
    private fun networkValidated(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
            @Suppress("DEPRECATION")
            manager.allNetworks.any { network ->
                val caps = manager.getNetworkCapabilities(network) ?: return@any false
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun reportChecks(command: String, network: String, results: List<ServiceHealthResult>) {
        context.sendBroadcast(Intent(context, HealReceiver::class.java).apply {
            action = HealReceiver.ACTION_CHECKS
            putExtra(HealReceiver.EXTRA_COMMAND, command)
            putExtra(HealReceiver.EXTRA_NETWORK, network)
            putExtra(HealReceiver.EXTRA_RESULT_IDS, results.map { it.serviceId }.toTypedArray())
            putExtra(HealReceiver.EXTRA_RESULT_NAMES, results.map { it.serviceName }.toTypedArray())
            putExtra(HealReceiver.EXTRA_RESULT_PASSED, results.map { it.passed }.toIntArray())
            putExtra(HealReceiver.EXTRA_RESULT_TOTAL, results.map { it.total }.toIntArray())
        })
    }

    private fun reportNetwork(profile: String) {
        context.sendBroadcast(Intent(context, HealReceiver::class.java).apply {
            action = HealReceiver.ACTION_NETWORK
            putExtra(HealReceiver.EXTRA_NETWORK, profile)
        })
    }

    private fun report(command: String, failing: List<String>) {
        Log.w(TAG, "Services failing: $failing")
        context.sendBroadcast(
            Intent(context, HealReceiver::class.java)
                .setAction(HealReceiver.ACTION_HEAL)
                .putExtra(HealReceiver.EXTRA_SERVICES, failing.toTypedArray())
                .putExtra(HealReceiver.EXTRA_COMMAND, command)
        )
    }
}
