package com.local.statusmark

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings

data class ProbeSnapshot(
    val isVpnActive: Boolean,
    val isLockdownActive: Boolean,
    val rawLockdownValue: String,
    val lockdownError: String?
)

object StatusProbe {
    const val KEY_ALWAYS_ON_LOCKDOWN = "always_on_vpn_lockdown"

    @Suppress("DEPRECATION")
    fun checkVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false

        val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
        if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            return true
        }

        return runCatching {
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    fun readLockdown(context: Context): Triple<Boolean, String, String?> {
        return try {
            val raw = Settings.Secure.getString(context.contentResolver, KEY_ALWAYS_ON_LOCKDOWN)
            val active = raw == "1"
            Triple(active, raw ?: "null", null)
        } catch (e: Exception) {
            Triple(false, "error", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun snapshot(context: Context): ProbeSnapshot {
        val vpn = checkVpnActive(context)
        val (lockdown, raw, err) = readLockdown(context)
        return ProbeSnapshot(
            isVpnActive = vpn,
            isLockdownActive = lockdown,
            rawLockdownValue = raw,
            lockdownError = err
        )
    }
}
