package io.github.romanvht.byedpi.services

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.romanvht.byedpi.activities.ToggleActivity
import io.github.romanvht.byedpi.data.*
import io.github.romanvht.byedpi.receiver.ServiceActionReceiver

@RequiresApi(Build.VERSION_CODES.N)
class QuickTileService : TileService() {

    companion object {
        private const val TAG = "QuickTileService"
        private var instance: QuickTileService? = null

        fun updateTile() {
            instance?.updateStatus()
        }
    }

    private var appTile: Tile? = null

    override fun onStartListening() {
        super.onStartListening()

        instance = this
        appTile = qsTile

        ServiceManager.refresh(this)
        updateStatus()
    }

    override fun onStopListening() {
        super.onStopListening()

        instance = null
        appTile = null
    }

    override fun onClick() {
        super.onClick()
        ServiceManager.refresh(this)
        handleClick()
    }

    private fun handleClick() {
        val (status) = appStatus

        when (status) {
            AppStatus.Halted -> startService()
            AppStatus.Running -> stopService()
        }

        Log.i(TAG, "Tile clicked")
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // Intent overload is required before Android 14.
    private fun startService() {
        // ToggleActivity shows the VPN permission dialog when needed and starts after approval.
        val intent = Intent(this, ToggleActivity::class.java)
            .putExtra("only_start", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun stopService() {
        sendBroadcast(Intent(this, ServiceActionReceiver::class.java).setAction(STOP_ACTION)
            .putExtra(ServiceActionReceiver.EXTRA_MODE, appStatus.second.name))
        setState(Tile.STATE_INACTIVE)
    }

    private fun updateStatus() {
        val (status) = appStatus

        val newState = when (status) {
            AppStatus.Running -> Tile.STATE_ACTIVE
            AppStatus.Halted -> Tile.STATE_INACTIVE
        }

        setState(newState)
    }

    private fun setState(state: Int) {
        appTile?.apply {
            this.state = state
            updateTile()
        }
    }
}
