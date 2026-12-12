package io.github.romanvht.byedpi.plus

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/** Transport-only network profiles. No SSID, IP address or network name is collected. */
object NetworkProfiles {
    const val UNKNOWN = "unknown"
    const val WIFI = "wifi"
    const val MOBILE = "mobile"
    const val OTHER = "other"

    fun current(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return UNKNOWN
        return try {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return UNKNOWN
            val active = manager.activeNetwork?.let { manager.getNetworkCapabilities(it) }
            profile(active)?.let { return it }

            @Suppress("DEPRECATION")
            val capabilities = manager.allNetworks.mapNotNull { manager.getNetworkCapabilities(it) }
            capabilities.firstNotNullOfOrNull { profile(it, requireValidated = true) }
                ?: capabilities.firstNotNullOfOrNull { profile(it) }
                ?: UNKNOWN
        } catch (_: Exception) {
            UNKNOWN
        }
    }

    private fun profile(caps: NetworkCapabilities?, requireValidated: Boolean = false): String? {
        if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        if (requireValidated && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
            else -> OTHER
        }
    }
}
