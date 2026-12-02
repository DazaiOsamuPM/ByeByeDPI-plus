package io.github.romanvht.byedpi.activities

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.core.content.edit
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.Mode
import io.github.romanvht.byedpi.data.RESTART_ACTION
import io.github.romanvht.byedpi.data.START_ACTION
import io.github.romanvht.byedpi.data.STOP_ACTION
import io.github.romanvht.byedpi.receiver.ServiceActionReceiver
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.mode

class ToggleActivity : Activity() {

    companion object {
        private const val TAG = "ToggleServiceActivity"
        private const val VPN_PERMISSION_REQUEST = 41
    }

    private lateinit var prefs: SharedPreferences
    private var pendingAction: String? = null
    private var pendingMode: Mode? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceManager.refresh(this)

        prefs = getPreferences()
        val strategy = intent.getStringExtra("strategy")
        val updated = updateStrategy(strategy)

        val onlyUpdate = intent.getBooleanExtra("only_update", false)
        val onlyStart = intent.getBooleanExtra("only_start", false)
        val onlyStop = intent.getBooleanExtra("only_stop", false)

        val shouldFinish = when {
            onlyUpdate -> {
                Log.i(TAG, "Only update strategy")
                true
            }
            onlyStart -> {
                val (status) = appStatus
                if (status == AppStatus.Halted) {
                    startService()
                } else {
                    Log.i(TAG, "Service already running")
                    true
                }
            }
            onlyStop -> {
                val (status) = appStatus
                if (status == AppStatus.Running) {
                    stopService()
                } else {
                    Log.i(TAG, "Service already stopped")
                }
                true
            }
            else -> toggleService(updated)
        }

        if (shouldFinish) finish()
    }

    private fun startService(): Boolean {
        val mode = prefs.mode()
        if (!requestVpnPermission(START_ACTION, mode)) return false
        sendServiceAction(START_ACTION, mode)
        Log.i(TAG, "Toggle service start")
        return true
    }

    private fun restartService(): Boolean {
        val mode = prefs.mode()
        if (!requestVpnPermission(RESTART_ACTION, mode)) return false
        sendServiceAction(RESTART_ACTION, mode)
        Log.i(TAG, "Toggle service restart")
        return true
    }

    private fun requestVpnPermission(action: String, mode: Mode): Boolean {
        if (mode != Mode.VPN) return true
        val permission = VpnService.prepare(this) ?: return true
        pendingAction = action
        pendingMode = mode
        startActivityForResult(permission, VPN_PERMISSION_REQUEST)
        return false
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != VPN_PERMISSION_REQUEST) return
        val action = pendingAction
        val mode = pendingMode
        pendingAction = null
        pendingMode = null
        if (resultCode == RESULT_OK && action != null && mode != null) {
            sendServiceAction(action, mode)
        } else {
            Toast.makeText(this, R.string.vpn_permission_denied, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun stopService() {
        sendServiceAction(STOP_ACTION, appStatus.second)
        Log.i(TAG, "Toggle service stop")
    }

    private fun sendServiceAction(action: String, mode: Mode) {
        sendBroadcast(Intent(this, ServiceActionReceiver::class.java).setAction(action)
            .putExtra(ServiceActionReceiver.EXTRA_MODE, mode.name))
    }

    private fun toggleService(restart: Boolean): Boolean {
        val (status) = appStatus
        return when (status) {
            AppStatus.Halted -> startService()
            AppStatus.Running -> {
                if (restart) restartService() else {
                    stopService()
                    true
                }
            }
        }
    }

    private fun updateStrategy(strategy: String?): Boolean {
        val current = prefs.getCmdArgs()
        if (strategy != null && strategy != current) {
            prefs.edit(commit = true) { putString("byedpi_cmd_args", strategy) }
            Log.i(TAG, "Strategy updated")
            return true
        }
        return false
    }
}
