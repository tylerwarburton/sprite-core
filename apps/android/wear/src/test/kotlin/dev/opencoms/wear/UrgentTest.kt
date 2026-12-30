package dev.opencoms.wear

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UrgentTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val shade = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Test fun `vibrates until it is answered or put off`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val hub = WatchHub(app)
        hub.ring("pc:claude", "The server is down")
        val n = shade.getNotification(WatchHub.URGENT_ID)
        assertEquals("The server is down", n.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(n.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(listOf("Answer", "Later"), n.actions.map { it.title.toString() })
        assertEquals(WatchHub.ACTION_ANSWER, shadowOf(n.contentIntent).savedIntent.action)
        assertEquals("the call's own screen, where the watch opens it", CallActivity::class.java.name, shadowOf(n.fullScreenIntent).savedIntent.component?.className)
        hub.stopRinging(tellPhone = false)
        assertNull(shade.getNotification(WatchHub.URGENT_ID))
    }

    private val buzzer = shadowOf(app.getSystemService(Vibrator::class.java))

    /** Not every watch repeats a notification's buzz, so the app does it. */
    @Test fun `the watch itself buzzes for the whole call, and stops with it`() {
        val hub = WatchHub(app)
        val later = mutableListOf<() -> Unit>()
        hub.later = { _, then -> later += then }
        hub.ring("pc:claude", "The server is down")
        assertTrue(buzzer.isVibrating)
        val whole = buzzer.pattern.sum()
        assertTrue("$whole ms: almost all of the call, and never longer", whole in WatchHub.RING_MS - WatchHub.RING_PERIOD_MS..WatchHub.RING_MS)
        assertEquals("ends by itself", -1, buzzer.repeat)
        assertEquals("The server is down", hub.ringing.value?.why)

        // Answered on the phone.
        hub.onEnvelope(Envelope.make(Types.URGENT_STOP, EmptyBody(), from = Senders.PHONE))
        assertFalse(buzzer.isVibrating)
        assertNull(hub.ringing.value)
        later.forEach { it() }
        assertFalse("not again after that", buzzer.isVibrating)
    }

    @Test fun `Do Not Disturb wins over a call`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shade.setNotificationPolicyAccessGranted(true)
        app.getSystemService(NotificationManager::class.java).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val hub = WatchHub(app)
        hub.ring("pc:claude", "The server is down")
        assertFalse(buzzer.isVibrating)
        assertNull(hub.ringing.value)
        assertNotNull("it can still be answered", shade.getNotification(WatchHub.URGENT_ID))
    }
}
