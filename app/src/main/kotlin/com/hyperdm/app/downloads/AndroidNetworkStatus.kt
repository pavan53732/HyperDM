package com.hyperdm.app.downloads

import android.content.Context
import android.net.ConnectivityManager
import com.hyperdm.downloads.NetworkStatus

/**
 * Connectivity-backed [NetworkStatus].
 *
 * "Unmetered" follows the platform's own active-network metering flag, so Wi-Fi and Ethernet
 * count while mobile data does not. With no active network the platform reports the connection
 * as metered, which parks Wi-Fi-only transfers until a network is usable.
 */
class AndroidNetworkStatus(private val context: Context) : NetworkStatus {

    override fun isUnmetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
        return !manager.isActiveNetworkMetered
    }
}
