package dev.opencoms.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log

/**
 * Keeps the watch's Wi-Fi on while it's wanted. A watch switches Wi-Fi off to save its battery, and without
 * Bluetooth that is the only way left to the phone.
 */
class WifiHold(context: Context) {
    private val net = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun set(on: Boolean) {
        if (on == (callback != null)) return
        try {
            if (on) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { Log.i(WatchHub.TAG, "no Bluetooth to the phone: Wi-Fi is on") }
                }
                net.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
                callback = cb
            } else {
                callback?.let(net::unregisterNetworkCallback)
                callback = null
            }
        } catch (e: RuntimeException) {
            Log.w(WatchHub.TAG, "can't change Wi-Fi", e)
            callback = null
        }
    }
}
