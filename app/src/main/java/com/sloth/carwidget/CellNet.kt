package com.sloth.carwidget

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Brings up mobile data next to Wi-Fi so requests can bypass a bad Wi-Fi connection.
 * The request is held for a minute after last use, then released to save battery.
 */
object CellNet {
    private const val HOLD_MS = 60_000L
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var cm: ConnectivityManager? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var latch = CountDownLatch(1)
    @Volatile private var network: Network? = null
    /** After mobile data failed to come up, don't wait for it again until this time. */
    @Volatile private var unavailableUntil = 0L

    private val release = Runnable {
        synchronized(lock) {
            callback?.let { runCatching { cm?.unregisterNetworkCallback(it) } }
            callback = null
            network = null
        }
    }

    fun onWifi(context: Context): Boolean {
        val c = context.getSystemService(ConnectivityManager::class.java)
        val caps = c.getNetworkCapabilities(c.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /** Returns the mobile-data network, waiting up to [waitMs] for it to come up; null if unavailable. */
    fun get(context: Context, waitMs: Long = 3_000): Network? {
        if (System.currentTimeMillis() < unavailableUntil) return null
        val l: CountDownLatch
        synchronized(lock) {
            main.removeCallbacks(release)
            main.postDelayed(release, HOLD_MS)
            network?.let { return it }
            if (callback == null) {
                val c = context.applicationContext.getSystemService(ConnectivityManager::class.java)
                cm = c
                latch = CountDownLatch(1)
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) {
                        network = n
                        latch.countDown()
                    }
                    override fun onLost(n: Network) {
                        if (network == n) network = null
                    }
                }
                callback = cb
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                runCatching { c.requestNetwork(req, cb) }.onFailure { callback = null; return null }
            }
            l = latch
        }
        l.await(waitMs, TimeUnit.MILLISECONDS)
        val n = network
        if (n == null) markUnavailable()
        return n
    }

    /** Mobile data didn't come up or didn't work: use Wi-Fi without waiting for 2 minutes. */
    fun markUnavailable() {
        unavailableUntil = System.currentTimeMillis() + 120_000
    }
}
