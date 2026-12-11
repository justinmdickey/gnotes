package com.erisdor.gnotes.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Feeds [SyncMonitor] from the system's default-network callback. The system calls back only when the network changes, so
 * this costs nothing while it stays the same (no timers, no pings).
 */
class NetworkWatcher(context: Context, private val monitor: SyncMonitor) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var started = false

    @Synchronized fun start() {
        if (started || cm == null) return
        started = true
        monitor.network(hasInternet(cm.getNetworkCapabilities(cm.activeNetwork)))
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = monitor.network(true)
                override fun onLost(network: Network) = monitor.network(false)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = monitor.network(hasInternet(caps))
            })
        }
    }

    // Not "validated": a server on the home network works on a Wi-Fi that has no internet, and a failed call says the rest.
    private fun hasInternet(c: NetworkCapabilities?) = c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
