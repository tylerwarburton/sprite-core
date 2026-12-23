package dev.opencoms.phone

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApprovalAlertsTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val shade = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val alerts by lazy { ApprovalAlerts(app, Notifier(app)) }

    private fun ask(id: String) = Approval(id, "seen-$id", "claude", "Claude", "Run a command", "Delete old logs", listOf("sam@example.com"), 1, "rm -r logs", System.currentTimeMillis() + 60_000, true, "open")
    private fun shown(id: String): Notification? = shade.getNotification(ApprovalAlerts.PREFIX + id, 0)

    @Before fun allowNotifications() = shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    @After fun clear() = app.hub.approvals.clear()

    @Test fun `says who asks, and nothing the lock screen shouldn't show`() {
        alerts.onOpen(listOf(ask("1")))
        val n = shown("1")!!
        assertEquals("Claude needs your OK", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Open to read it", n.extras.getString(Notification.EXTRA_TEXT))
        assertNull("no buttons", n.actions)
        assertEquals(Notifier.Channel.APPROVALS.id, n.channelId)
        assertEquals("1", shadowOf(n.contentIntent).savedIntent.getStringExtra(Notifier.EXTRA_ASK))
    }

    @Test fun `each request rings once, also when the same list comes again`() {
        alerts.onOpen(listOf(ask("1")))
        Notifier(app).cancel(ApprovalAlerts.PREFIX + "1") // swiped away
        alerts.onOpen(listOf(ask("1")))
        assertEquals(0, shade.size())
        alerts.onOpen(listOf(ask("1"), ask("2")))
        assertNull(shown("1"))
        assertEquals("Claude needs your OK", shown("2")!!.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test fun `goes away once it's answered, and leaves messages alone`() {
        Notifier(app).notify("pc:claude", "Claude", "Done.", Notifier.openChat(app, "pc:claude"))
        alerts.onOpen(listOf(ask("1"), ask("2")))
        alerts.onOpen(listOf(ask("2")))
        assertNull(shown("1"))
        // The app was restarted, and the request was answered in the meantime.
        ApprovalAlerts(app, Notifier(app)).onOpen(emptyList())
        assertNull(shown("2"))
        assertEquals("the message stays", 1, shade.size())
    }

    @Test fun `quiet about what is on screen`() {
        alerts.onShown(null)
        alerts.onOpen(listOf(ask("1")))
        assertEquals(0, shade.size())
        alerts.onShown("1")
        alerts.onOpen(listOf(ask("1"), ask("2")))
        assertEquals("another one came while reading the first", 1, shade.size())
        alerts.onShown(null)
        assertEquals(0, shade.size())
        alerts.onHidden()
        alerts.onOpen(listOf(ask("1"), ask("2"), ask("3")))
        assertEquals(1, shade.size())
    }

    @Test fun `a tap opens the request itself`() {
        app.hub.setOnboarded(true)
        rule.mainClock.autoAdvance = false
        rule.setContent { OpenComsTheme { PhoneRoot(app.hub, null, openAsk = "1") {} } }
        rule.mainClock.advanceTimeBy(1_000)
        // Right after a start the computer's list comes a moment later.
        app.hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", items = listOf(ask("1"))))
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("rm -r logs").assertExists()
    }
}
