package dev.opencoms.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** Notes where a recording is made: the first fix, then every move of [STEP_M] meters, at most once a minute. */
class PlaceLog(private val context: Context, private val onPlace: (lat: Double, lon: Double, accuracy: Float?, time: Long) -> Unit) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var last: Location? = null
    private var since = 0L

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
        try {
            val from = provider() ?: return
            if (old) manager.getLastKnownLocation(from)?.let(::note)
            // Test branch: does asking for exact places get one from GPS alone?
            if (Build.VERSION.SDK_INT >= 31) manager.requestLocationUpdates(
                from, android.location.LocationRequest.Builder(EVERY_MS).setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY).setMinUpdateDistanceMeters(STEP_M).build(), context.mainExecutor, listener,
            ) else
            manager.requestLocationUpdates(from, EVERY_MS, STEP_M, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            Log.w(RecorderCore.TAG, "can't tell where", e)
        }
    }

    fun stop() { runCatching { manager.removeUpdates(listener) } }

    private fun note(l: Location) {
        // Android may begin with one that it still had from before.
        if (l.elapsedRealtimeNanos < since) return
        if (last?.let { it.distanceTo(l) < STEP_M } == true) return
        last = l
        onPlace(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null, l.time)
    }

    /** The one that saves the most battery, among those that exist and are on. */
    private fun provider(): String? =
        listOfNotNull(LocationManager.FUSED_PROVIDER.takeIf { Build.VERSION.SDK_INT >= 31 }, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { it in manager.allProviders && manager.isProviderEnabled(it) }

    companion object {
        /** Google Play wants this said, on phone and watch, right before Android asks. */
        const val WHY = "OpenComs notes your location while you record, even when the app is closed or not in use, to show where a recording was made."

        /** Android wants both asked together. The person may give only the rough one. */
        val PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        fun allowed(context: Context) = PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private const val EVERY_MS = 60_000L
        private const val STEP_M = 50f
        private const val FRESH_NS = 120_000_000_000L
    }
}
