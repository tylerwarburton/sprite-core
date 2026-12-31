package dev.opencoms.phone

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import dev.opencoms.ui.DeviceHands
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceUseTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val offered = mutableListOf<Pair<String, Intent>>()
    private var canOffer = true
    private val hands = DeviceHands(app, "phone", connect = { id, agent, d -> Intent("connect").putExtra("agent", agent).putExtra("id", id).putExtra("url", d.url) }, screen = { "Chat with Claude" }) { title, open -> canOffer.also { if (it) offered += title to open } }
    private fun act(d: DeviceDoBody) = hands.act("id", "claude-code", d)
    private fun ask(action: String) = DeviceDoBody("m", action)

    private fun onScreen(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test fun `does it at once while the app is on screen`() {
        val screen = onScreen()
        assertEquals(DeviceDidBody("id", "done"), act(ask("timer").copy(seconds = 600, label = "Pasta")))
        val timer = shadowOf(screen).nextStartedActivity
        assertEquals(AlarmClock.ACTION_SET_TIMER, timer.action)
        assertEquals(600, timer.getIntExtra(AlarmClock.EXTRA_LENGTH, 0))
        assertEquals("Pasta", timer.getStringExtra(AlarmClock.EXTRA_MESSAGE))
        assertEquals("done", act(ask("alarm").copy(time = "07:30")).state)
        assertEquals(listOf(7, 30), shadowOf(screen).nextStartedActivity.let { listOf(it.getIntExtra(AlarmClock.EXTRA_HOUR, 0), it.getIntExtra(AlarmClock.EXTRA_MINUTES, 0)) })
        act(ask("open").copy(page = "bluetooth"))
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, shadowOf(screen).nextStartedActivity.action)
        act(ask("open").copy(page = "connect"))
        assertEquals("claude-code", shadowOf(screen).nextStartedActivity.getStringExtra("agent"))
        act(ask("navigate").copy(to = "Main St & 5th"))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=Main%20St%20%26%205th", shadowOf(screen).nextStartedActivity.dataString)
        assertTrue(offered.isEmpty())
    }

    @Test fun `the page for a connection comes filled in, and the person adds it`() {
        val screen = onScreen()
        val page = ask("open").copy(page = "connect", url = "https://mcp.example.com/mcp", name = "notes", header = "X-API-Key")
        assertEquals("waiting", act(page).state)
        assertEquals("https://mcp.example.com/mcp", shadowOf(screen).nextStartedActivity.getStringExtra("url"))
        for (d in listOf(page.copy(url = "file:///bin/sh"), page.copy(url = null), page.copy(name = "my notes"), page.copy(header = "a: b"))) assertEquals("$d", "cant", act(d).state)
        assertNull(shadowOf(screen).nextStartedActivity)
    }

    @Test fun `the person saves and sends`() {
        val screen = onScreen()
        assertEquals("waiting", act(ask("text").copy(to = "+1 555 0100", text = "Running late")).state)
        val text = shadowOf(screen).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, text.action)
        assertEquals("Running late", text.getStringExtra("sms_body"))
        assertEquals("waiting", act(ask("event").copy(title = "Dinner", start = "2027-01-05T19:00", end = "2027-01-05T21:00")).state)
        val event = shadowOf(screen).nextStartedActivity
        assertEquals(Intent.ACTION_INSERT, event.action)
        val at = LocalDateTime.of(2027, 1, 5, 19, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(at, event.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
        assertEquals(at + 2 * 3_600_000, event.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0))
        act(ask("event").copy(title = "Trip", start = "2027-01-05", end = "2027-01-06"))
        val trip = shadowOf(screen).nextStartedActivity
        assertTrue(trip.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertEquals(2 * 86_400_000L, trip.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0) - trip.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
    }

    /** Android opens nothing then and doesn't say so, so the agent must not hear "done". */
    @Test fun `waits for a tap while the app isn't on screen`() {
        assertEquals("waiting", act(ask("timer").copy(seconds = 600, label = "Pasta")).state)
        assertEquals("Start the Pasta timer", offered.single().first)
        assertNull(shadowOf(app).nextStartedActivity)
        canOffer = false
        assertEquals("cant", act(ask("timer").copy(seconds = 600)).state)
    }

    @Test fun `nothing that isn't in the list`() {
        val screen = onScreen()
        val wrong = listOf(
            ask("unpair"), ask("timer"), ask("timer").copy(seconds = 0), ask("alarm").copy(time = "7 PM"), ask("open").copy(page = "https://example.com"),
            ask("text").copy(to = "*#06#", text = "hi"), ask("event").copy(title = "x", start = "tomorrow"), ask("navigate"),
        )
        for (d in wrong) assertEquals("$d", "cant", act(d).state)
        assertNull(shadowOf(screen).nextStartedActivity)
        assertTrue(offered.isEmpty())
    }

    @Test fun `tells what it knows about itself`() {
        assertNull("nothing of OpenComs is open", act(ask("look")).look!!.screen)
        onScreen()
        val look = act(ask("look")).look!!
        assertEquals("phone", look.device)
        assertEquals("Chat with Claude", look.screen)
        assertTrue(look.volume in 0..100)
    }

    private val now = 1_800_000_000_000L
    private fun env(age: Long = 0) = Envelope.make(Types.DEVICE_DO, ask("timer"), from = Senders.BRIDGE).copy(ts = now - age)

    @Test fun `only for an agent that may, while it answers, and in time`() {
        val gate = DeviceGate { now }
        fun state(asked: Boolean = true, on: Boolean = true, age: Long = 0, action: String = "timer") = gate.refusal(env(age), ask(action), asked, on)
        assertNull(state())
        assertEquals("off", state(on = false))
        assertEquals("late", state(asked = false))
        assertEquals("late", state(age = 61_000))
        assertEquals("cant", state(action = "unpair"))
        assertTrue(gate.first("a"))
        assertFalse("the relay may bring it twice", gate.first("a"))
    }

    @Test fun `a watch that answers late starts nothing on the phone`() {
        var time = now
        val gate = DeviceGate { time }
        val a = env()
        gate.toWatch(a)
        assertEquals(a, gate.fromWatch(a.id))
        assertNull("only once", gate.fromWatch(a.id))
        gate.toWatch(a)
        time += 61_000
        assertNull(gate.fromWatch(a.id))
    }

    @Test fun `the computer hears of it only when it's on`() {
        // Whatever a watch says about it, the phone decides.
        val body = Protocol.json.encodeToJsonElement(MsgUserBody.serializer(), MsgUserBody("hi", can = listOf("timer"))).jsonObject
        fun can(on: Boolean) = Protocol.json.decodeFromJsonElement(MsgUserBody.serializer(), Hub.withSetting(body, true, "", false, on)).can
        assertNull(can(false))
        assertEquals(DeviceDoBody.ACTIONS, can(true))
    }
}
