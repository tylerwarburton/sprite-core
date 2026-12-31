package dev.opencoms.wear

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.provider.AlarmClock
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceHandsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val shade = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val timer = Envelope.make(Types.DEVICE_DO, DeviceDoBody("m", "timer", seconds = 600, label = "Pasta"), from = Senders.PHONE, agent = "pc:claude")

    @Test fun `starts the timer on the watch while the app is on screen`() {
        val hub = WatchHub(app)
        val screen = Robolectric.buildActivity(Activity::class.java).setup().get()
        hub.onEnvelope(timer)
        val started = shadowOf(screen).nextStartedActivity
        assertEquals(AlarmClock.ACTION_SET_TIMER, started.action)
        assertEquals(600, started.getIntExtra(AlarmClock.EXTRA_LENGTH, 0))
    }

    @Test fun `offers it for a tap once the watch went dark`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchHub(app).onEnvelope(timer)
        assertNull(shadowOf(app).nextStartedActivity)
        val n = shade.allNotifications.single { it.extras.getString(Notification.EXTRA_TITLE) == "Start the Pasta timer" }
        assertEquals(AlarmClock.ACTION_SET_TIMER, shadowOf(n.contentIntent).savedIntent.action)
    }
}
