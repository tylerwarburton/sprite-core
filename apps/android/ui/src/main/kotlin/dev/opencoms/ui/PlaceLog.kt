package dev.opencoms.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Notes where a recording is made: the first fix, then every move of [STEP_M] meters, at most once a minute.
 * The first may cost battery: without Wi-Fi or masts around only GPS knows it, and Android leaves GPS off unless asked.
 */
class PlaceLog(private val context: Context, private val onPlace: (lat: Double, lon: Double, accuracy: Float?, time: Long) -> Unit) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var last: Location? = null
    private var since = 0L
    private var searching = false
    private val main = Handler(Looper.getMainLooper())
    private val retry = Runnable { follow(old = false) }
    private val giveUp = Runnable { if (searching) thrifty() }

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = note(l)
        // Older Androids call these, and crash without them.
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    /** Never stands in the way of recording: without a place there is just none. */
    fun start() = follow(old = true)

    /** Not during a pause. After it, only a new measurement counts: it may have gone anywhere meanwhile. */
    fun pause(on: Boolean) = if (on) stop() else follow(old = false)

    @SuppressLint("MissingPermission")
    private fun follow(old: Boolean) {
        last = null
        since = SystemClock.elapsedRealtimeNanos() - if (old) FRESH_NS else 0
        if (!allowed(context)) return
        val from = providers()
        // Location is off in Android. The person may switch it on while this runs.
        if (from.isEmpty()) { main.postDelayed(retry, RETRY_MS); return }
        if (old) from.firstOrNull()?.let { runCatching { manager.getLastKnownLocation(it) }.getOrNull()?.let(::note) }
        if (last != null) return thrifty()
        searching = true
        // Android 12's own mix has GPS in it. Before that, whichever answers first.
        if (Build.VERSION.SDK_INT >= 31 && from.firstOrNull() == LocationManager.FUSED_PROVIDER) ask(LocationManager.FUSED_PROVIDER) {
            val exact = LocationRequest.Builder(FIRST_EVERY_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
            manager.requestLocationUpdates(it, exact, context.mainExecutor, listener)
        } else from.forEach { p -> ask(p) { manager.requestLocationUpdates(it, FIRST_EVERY_MS, 0f, listener, Looper.getMainLooper()) } }
        main.postDelayed(giveUp, SEARCH_MS)
    }

    /** Enough to follow someone around, without GPS all the time. */
    @SuppressLint("MissingPermission")
    private fun thrifty() {
        stop()
        providers().firstOrNull()?.let { p -> ask(p) { manager.requestLocationUpdates(it, EVERY_MS, STEP_M, listener, Looper.getMainLooper()) } }
    }

    private fun ask(provider: String, how: (String) -> Unit) {
        try { how(provider) } catch (e: Exception) { Log.w(RecorderCore.TAG, "can't ask $provider where it is", e) }
    }

    fun stop() {
        searching = false
        main.removeCallbacks(giveUp)
        main.removeCallbacks(retry)
        runCatching { manager.removeUpdates(listener) }
    }

    private fun note(l: Location) {
        // Android may begin with one that it still had from before.
        if (l.elapsedRealtimeNanos < since) return
        // A rough fix a street away isn't a move.
        if (last?.let { it.distanceTo(l) < maxOf(STEP_M, if (l.hasAccuracy()) l.accuracy else 0f) } == true) return
        last = l
        onPlace(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null, l.time)
        if (searching) thrifty()
    }

    /** Those that exist and are on, the one that saves the most battery first. */
    private fun providers(): List<String> =
        listOfNotNull(LocationManager.FUSED_PROVIDER.takeIf { Build.VERSION.SDK_INT >= 31 }, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { it in manager.allProviders && manager.isProviderEnabled(it) }

    companion object {
        /** Google Play wants this said, on phone and watch, right before Android asks. */
        const val WHY = "OpenComs notes your location while you record, even when the app is closed or not in use, to show where a recording was made."

        /** Android wants both asked together. The person may give only the rough one. */
        val PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        fun allowed(context: Context) = PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private const val FIRST_EVERY_MS = 1_000L
        private const val RETRY_MS = 30_000L
        /** indoors GPS may never find anything */
        private const val SEARCH_MS = 120_000L
        private const val EVERY_MS = 60_000L
        private const val STEP_M = 50f
        private const val FRESH_NS = 120_000_000_000L
    }
}
