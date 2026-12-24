package dev.opencoms.wear

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
        hub.stopRinging(tellPhone = false)
        assertNull(shade.getNotification(WatchHub.URGENT_ID))
    }
}
