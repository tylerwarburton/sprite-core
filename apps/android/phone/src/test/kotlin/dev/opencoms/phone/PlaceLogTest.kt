package dev.opencoms.phone

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.ui.PlaceLog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class PlaceLogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(LocationManager::class.java)
    private val got = mutableListOf<Double>()
    private val log by lazy { PlaceLog(context) { lat, _, _, _ -> got += lat } }

    private fun at(provider: String, lat: Double, accuracy: Float) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(1))
        shadowOf(manager).simulateLocation(Location(provider).apply {
            latitude = lat; longitude = 0.0; this.accuracy = accuracy
            time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun locationSwitchedOnLaterStillCounts() {
        shadowOf(context as android.app.Application).grantPermissions(*PlaceLog.PERMISSIONS.toTypedArray())
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        log.start()
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        at(LocationManager.GPS_PROVIDER, 40.0, 5f)
        assertEquals(listOf(40.0), got)
        log.stop()
    }

    /** Outdoors without Wi-Fi only GPS answers. It must be asked, and then left alone. */
    @Test fun gpsFindsTheFirstPlaceAndRests() {
        shadowOf(context as android.app.Application).grantPermissions(*PlaceLog.PERMISSIONS.toTypedArray())
        shadowOf(manager).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        log.start()
        at(LocationManager.GPS_PROVIDER, 40.0, 5f)
        assertEquals(listOf(40.0), got)
        at(LocationManager.GPS_PROVIDER, 41.0, 5f)
        assertEquals("GPS is off again", listOf(40.0), got)
        at(LocationManager.NETWORK_PROVIDER, 40.005, 2_000f)
        assertEquals("a rough fix nearby is no move", listOf(40.0), got)
        at(LocationManager.NETWORK_PROVIDER, 40.1, 500f)
        assertEquals(listOf(40.0, 40.1), got)
        log.stop()
    }
}
