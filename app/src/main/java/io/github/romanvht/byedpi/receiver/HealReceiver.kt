package io.github.romanvht.byedpi.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.romanvht.byedpi.plus.NetworkProfiles
import io.github.romanvht.byedpi.plus.SelfHealing
import io.github.romanvht.byedpi.plus.ServiceHealthResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class HealReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "HealReceiver"
        private const val MAX_RESULTS = 256
        const val ACTION_HEAL = "io.github.romanvht.byedpi.plus.HEAL"
        const val ACTION_RETEST = "io.github.romanvht.byedpi.plus.RETEST"
        const val ACTION_CHECKS = "io.github.romanvht.byedpi.plus.CHECKS"
        const val ACTION_NETWORK = "io.github.romanvht.byedpi.plus.NETWORK"
        const val EXTRA_SERVICES = "services"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_NETWORK = "network"
        const val EXTRA_RESULT_IDS = "result_ids"
        const val EXTRA_RESULT_NAMES = "result_names"
        const val EXTRA_RESULT_PASSED = "result_passed"
        const val EXTRA_RESULT_TOTAL = "result_total"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_HEAL -> {
                val services = intent.getStringArrayExtra(EXTRA_SERVICES)?.toList().orEmpty()
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                if (services.isEmpty() || services.size > MAX_RESULTS) return
                process(context) { SelfHealing.onServicesFailing(it, services, command) }
            }
            ACTION_CHECKS -> {
                val ids = intent.getStringArrayExtra(EXTRA_RESULT_IDS)
                val names = intent.getStringArrayExtra(EXTRA_RESULT_NAMES)
                val passed = intent.getIntArrayExtra(EXTRA_RESULT_PASSED)
                val total = intent.getIntArrayExtra(EXTRA_RESULT_TOTAL)
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                val network = intent.getStringExtra(EXTRA_NETWORK) ?: return
                if (ids == null || names == null || passed == null || total == null ||
                    ids.isEmpty() || ids.size > MAX_RESULTS || names.size != ids.size ||
                    passed.size != ids.size || total.size != ids.size) return
                val results = ids.indices.map { index ->
                    ServiceHealthResult(ids[index], names[index], passed[index], total[index])
                }
                process(context) { SelfHealing.onHealthResults(it, command, network, results) }
            }
            ACTION_NETWORK -> {
                val profile = intent.getStringExtra(EXTRA_NETWORK) ?: return
                if (profile !in setOf(NetworkProfiles.WIFI, NetworkProfiles.MOBILE, NetworkProfiles.OTHER)) return
                process(context) { SelfHealing.onNetworkChanged(it, profile) }
            }
            ACTION_RETEST -> SelfHealing.startRetest(context.applicationContext)
        }
    }

    private fun process(context: Context, block: suspend (Context) -> Unit) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                block(app)
            } catch (e: Exception) {
                Log.e(TAG, "Plus background action failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
