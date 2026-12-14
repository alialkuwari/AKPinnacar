package com.pinnacar.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address

/** Prefer Wi‑Fi (else Ethernet) private IPv4 for Local TLS bind. */
object LanBind {
    data class Target(val network: Network?, val ipv4: String)

    fun resolve(context: Context): Target? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Prefs.ipv4LanAddress()?.let { Target(null, it) }
        val wifi = find(cm, NetworkCapabilities.TRANSPORT_WIFI)
        if (wifi != null) return wifi
        val eth = find(cm, NetworkCapabilities.TRANSPORT_ETHERNET)
        if (eth != null) return eth
        return Prefs.ipv4LanAddress()?.let { Target(null, it) }
    }

    @Suppress("DEPRECATION")
    private fun find(cm: ConnectivityManager, transport: Int): Target? {
        // allNetworks still the simplest sync scan; NetworkCallback is async-only.
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(transport)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) continue
            val lp = cm.getLinkProperties(network) ?: continue
            val ip = lp.linkAddresses
                .mapNotNull { it.address as? Inet4Address }
                .mapNotNull { addr ->
                    val host = addr.hostAddress ?: return@mapNotNull null
                    if (Prefs.isPrivateIpv4(host)) host else null
                }
                .firstOrNull()
            if (ip != null) return Target(network, ip)
        }
        return null
    }
}
