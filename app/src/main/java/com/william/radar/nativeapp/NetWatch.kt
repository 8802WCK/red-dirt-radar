package com.william.radar.nativeapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/** v0.7.0 r1: the phone's network as light data sees it ([LightData.Net]), with changes reported on the main thread:
 *  - the default network's capabilities (metered, bandwidth estimate) via a NetworkCallback;
 *  - Data Saver switched on or off via ACTION_RESTRICT_BACKGROUND_CHANGED (0.7.0 only noticed it at the next
 *    capability change; the platform sends this broadcast to registered receivers only).
 *  Moved out of MainActivity so it can be tested (V070r1AndroidTest). */
class NetWatch(private val ctx: Context, private val onChange: (LightData.Net?) -> Unit) {
    private val cm: ConnectivityManager? = ctx.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var started = false

    /** The network now, or null when there is none / it can't be read. */
    fun read(): LightData.Net? = cm?.let { c -> runCatching { toNet(c, c.getNetworkCapabilities(c.activeNetwork)) }.getOrNull() }

    private val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) { cm?.let { onChange(toNet(it, caps)) } }
        override fun onLost(n: Network) { onChange(null) }
    }
    private val saver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { onChange(read()) }
    }

    fun start() {
        if (started || cm == null) return
        started = true
        runCatching { cm?.registerDefaultNetworkCallback(cb, main) }
        runCatching { ContextCompat.registerReceiver(ctx, saver, IntentFilter(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED), null, main, ContextCompat.RECEIVER_NOT_EXPORTED) }
    }
    fun stop() {
        if (!started) return
        started = false
        runCatching { cm?.unregisterNetworkCallback(cb) }
        runCatching { ctx.unregisterReceiver(saver) }
    }

    companion object {
        fun toNet(cm: ConnectivityManager, caps: NetworkCapabilities?): LightData.Net? = if (caps == null) null else LightData.Net(
            metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            saver = cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            kbps = caps.linkDownstreamBandwidthKbps.takeIf { it > 0 })
    }
}
