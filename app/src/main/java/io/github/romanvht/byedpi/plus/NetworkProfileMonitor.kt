package io.github.romanvht.byedpi.plus

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import io.github.romanvht.byedpi.receiver.HealReceiver

/** Watches transport changes only while the foreground native engine is running. */
internal class NetworkProfileMonitor(context: Context) {
    companion object {
        private const val TAG = "NetworkProfileMonitor"
    }

    private val context = context.applicationContext
    @Suppress("DEPRECATION")
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var registered = false
    private var current = NetworkProfiles.UNKNOWN

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = changed()
        override fun onLost(network: Network) = changed()
    }

    fun start() {
        if (registered || manager == null) return
        current = NetworkProfiles.current(context)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.registerDefaultNetworkCallback(callback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                manager.registerNetworkCallback(request, callback)
            }
            registered = true
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network profile callback", e)
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            manager?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
    }

    private fun changed() {
        val profile = NetworkProfiles.current(context)
        if (profile == NetworkProfiles.UNKNOWN || profile == current) return
        current = profile
        context.sendBroadcast(Intent(context, HealReceiver::class.java).apply {
            action = HealReceiver.ACTION_NETWORK
            putExtra(HealReceiver.EXTRA_NETWORK, profile)
        })
    }
}
