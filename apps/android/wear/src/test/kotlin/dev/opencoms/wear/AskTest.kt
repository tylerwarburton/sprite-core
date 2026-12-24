package dev.opencoms.wear

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val shade = shadowOf(manager)
    private val hub = WatchHub(app)
    private val a = Approval("c_1", "h", "claude-code", "Claude", "Run a command", "List files", text = "dir", expiresAt = System.currentTimeMillis() + 290_000, canAllow = true, state = "open")
    private val shown get() = shade.getNotification(a.id.hashCode())

    @Before fun allow() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    private fun open(vararg all: Approval) =
        hub.onEnvelope(Envelope.make(Types.APPROVALS_STATE, ApprovalsStateBody("a_1", "unavailable", items = all.toList()), from = Senders.PHONE))

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun `a request opens itself, and goes away once it is answered anywhere`() {
        open(a)
        assertEquals(WatchHub.ASKS, shown.channelId)
        assertEquals(a.id, shadowOf(shown.contentIntent).savedIntent.getStringExtra(WatchActivity.EXTRA_ASK))
        open()
        assertNull(shown)
    }

    @Test fun `says it again when the watch goes onto the wrist`() {
        open(a)
        manager.cancelAll()
        hub.wrist.moved(false)
        later(5_000)
        assertNull(shown)
        hub.wrist.moved(true)
        later(OnWrist.SETTLE_MS)
        assertNotNull(shown)
        // It was on the wrist already: nothing new to say.
        manager.cancelAll()
        hub.wrist.moved(true)
        later(5_000)
        assertNull(shown)
    }

    @Test fun `nothing is said when it was answered before the watch was put on`() {
        open(a)
        hub.wrist.moved(false)
        hub.wrist.moved(true)
        open()
        later(5_000)
        assertNull(shown)
    }

    @Test fun `Later keeps a way back`() {
        hub.foreground = true
        open(a)
        assertNull(shown)
        hub.later(a)
        assertNotNull(shown)
    }
}
