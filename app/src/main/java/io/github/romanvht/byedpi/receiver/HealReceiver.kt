package io.github.romanvht.byedpi.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.romanvht.byedpi.plus.SelfHealing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class HealReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "HealReceiver"
        const val ACTION_HEAL = "io.github.romanvht.byedpi.plus.HEAL"
        const val ACTION_RETEST = "io.github.romanvht.byedpi.plus.RETEST"
        const val EXTRA_SERVICES = "services"
        const val EXTRA_COMMAND = "command"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_HEAL -> {
                val services = intent.getStringArrayExtra(EXTRA_SERVICES)?.toList().orEmpty()
                val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
                if (services.isEmpty()) return
                val pending = goAsync()
                CoroutineScope(Dispatchers.Main.immediate).launch {
                    try {
                        SelfHealing.onServicesFailing(context.applicationContext, services, command)
                    } catch (e: Exception) {
                        Log.e(TAG, "Self-healing failed", e)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_RETEST -> SelfHealing.startRetest(context.applicationContext)
        }
    }
}
