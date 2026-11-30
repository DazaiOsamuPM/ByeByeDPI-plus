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
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * Runs inside the engine process and periodically opens the canary sites of every service
 * through the local proxy. When a service stops working while the network itself is fine,
 * the main process is asked to switch that service to its next strategy.
 */
internal class HealthMonitor(context: Context, host: String, private val port: Int) {
    companion object {
        private const val TAG = "HealthMonitor"
        private const val FIRST_CHECK_DELAY = 60_000L
        private const val RECHECK_DELAY = 60_000L
        private const val OFFLINE_DELAY = 60_000L
        private const val FAILURES_REQUIRED = 2
        private const val PROBE_TIMEOUT = 10_000
        private const val PROBE_LIMIT = 64L * 1024
    }

    private val context = context.applicationContext
    private val host = when (host) {
        "0.0.0.0" -> "127.0.0.1"
        "::", "[::]" -> "::1"
        else -> host
    }
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job != null) return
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
            if (!networkValidated()) {
                delay(OFFLINE_DELAY)
                continue
            }
            for (service in watched) {
                val alive = isAlive(service)
                if (alive) failures.remove(service.id) else failures[service.id] = (failures[service.id] ?: 0) + 1
                Log.i(TAG, "${service.name}: ${if (alive) "ok" else "failing"}")
            }
            val failing = failures.filterValues { it >= FAILURES_REQUIRED }.keys.toList()
            if (failing.isNotEmpty() && networkValidated()) {
                report(plan.command, failing)
                return
            }
            delay(if (failures.isEmpty()) interval else RECHECK_DELAY)
        }
    }

    private fun isAlive(service: ServiceChoice): Boolean = service.canaries.any { probe(it) }

    /** Opens the site through the proxy and reads up to 64 KiB, which also catches the "freeze after 16 KiB" blocking */
    private fun probe(site: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(if (site.startsWith("http://") || site.startsWith("https://")) site else "https://$site")
            connection = url.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))) as HttpURLConnection
            connection.connectTimeout = PROBE_TIMEOUT
            connection.readTimeout = PROBE_TIMEOUT
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Connection", "close")
            val code = connection.responseCode
            val declared = connection.contentLength.toLong()
            val limit = if (declared in 1..PROBE_LIMIT) declared else PROBE_LIMIT
            var read = 0L
            val stream = if (code in 200..399) connection.inputStream else connection.errorStream
            stream?.use { input ->
                val buffer = ByteArray(8192)
                while (read < limit) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - read).toInt())
                    if (count < 0) break
                    read += count
                }
            }
            code > 0 && (declared <= 0 || read >= limit)
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    /** True when some non-VPN network is validated by the system (so a failure is not just "no internet") */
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
