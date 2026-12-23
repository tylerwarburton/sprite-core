package dev.opencoms.wear

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material.MaterialTheme
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Galaxy Watch 7, 44 mm. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w225dp-h225dp-small-notlong-round-watch-xhdpi")
class WatchScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val hub get() = ApplicationProvider.getApplicationContext<WatchApp>().hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> force(field: String, value: T, owner: Any = hub) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    @Before fun freeze() {
        rule.mainClock.autoAdvance = false
        force("_contacts", listOf(Contact("pc:claude", "Claude", "claude"), Contact("pc:chatgpt", "ChatGPT", "chatgpt")))
        force("_phone", PhoneLink.CONNECTED)
    }

    private val r = Emotions.reply("<<<happy>>> Two things left today: a dentist visit at 3, and dinner with Sam at 7.")
    private var listening by mutableStateOf(false)
    private var heard by mutableStateOf<String?>(null)
    private val events = mutableListOf<String>()

    private fun claude(st: AgentState) { force("_states", mapOf("pc:claude" to st)); settle() }

    private fun show() {
        rule.setContent {
            MaterialTheme {
                WatchScreen(
                    hub, null, listening, heard, 0.5f, onPageAgent = {},
                    onPressStart = { events += "start $it" }, onPressEnd = { events += "end $it" },
                )
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(300); rule.waitForIdle() } }
    private fun next() { rule.onRoot().performTouchInput { swipeLeft(durationMillis = 100) }; settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/watch-$name.png")
    private fun sees(text: String) = rule.onNodeWithText(text).assertIsDisplayed()

    /** Logo, then your words, then the answer, then the logo again. */
    private fun conversation(prefix: String) {
        show(); sees("Press and hold to talk"); shot("${prefix}1-logo")
        listening = true; settle(); sees("Let go to send")
        heard = "What's left on my calendar today?"; settle(); sees(heard!!); shot("${prefix}2-you")
        listening = false; heard = null
        claude(AgentState(status = "Thinking…", thinking = true))
        sees("What's left on my calendar today?"); sees("Thinking…"); shot("${prefix}3-thinking")
        claude(AgentState(last = r)); sees(r.text); shot("${prefix}4-reply")
        rule.mainClock.advanceTimeBy(30_000); settle()
        rule.onNodeWithText(r.text).assertDoesNotExist()
    }

    @Test fun talk() = conversation("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun talkOnSmallWatch() = conversation("small-")

    /** Who it goes to and the whole text come before the buttons. */
    @Test fun approve() {
        val a = Approval("1", "h", "openclaw:ronnie", "Ronnie", "Send an email", "Email about Saturday's drive", listOf("sam@example.com"), 1,
            "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map.", System.currentTimeMillis() + 290_000, true, "open")
        show()
        force("_approvals", ApprovalsStateBody("a_1", "on", items = listOf(a))); settle()
        sees("Ronnie needs your OK"); sees("Send an email"); shot("approval1-top")
        rule.onNodeWithText("Allow").performScrollTo(); settle(); sees("Deny"); sees("Allow"); shot("approval2-end")
        rule.onNodeWithText("Later").performScrollTo().performClick(); settle()
        rule.onNodeWithText("Allow").assertDoesNotExist(); sees("Press and hold to talk")
        force("_approvals", ApprovalsStateBody("none", "unavailable"))
    }

    /** The words stay up for as long as they're being spoken. */
    @Test fun replyStaysWhileSpoken() {
        show()
        claude(AgentState(last = r))
        force("_playing", Speaker.Playing(Cast.byId("pc:claude").id, "talking", 0), hub.speaker); settle()
        rule.mainClock.advanceTimeBy(60_000); settle()
        sees(r.text)
        force<Speaker.Playing?>("_playing", null, hub.speaker); settle()
        rule.mainClock.advanceTimeBy(30_000); settle()
        rule.onNodeWithText(r.text).assertDoesNotExist()
    }

    @Test fun problem() {
        show()
        claude(AgentState(status = "Can't reach your phone. Is Bluetooth on?", mood = "sad"))
        sees("Can't reach your phone. Is Bluetooth on?"); shot("5-problem")
    }

    @Test fun settingsIsLast() {
        show(); next(); shot("6-next-ai"); next(); shot("7-settings")
        // the only page with the version
        sees("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}"); sees("Phone connected")
    }

    @Test fun holdTalksAndSwipeDoesNot() {
        show(); next()
        assertEquals(emptyList<String>(), events)
        rule.onRoot().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        assertEquals(listOf("start pc:chatgpt"), events)
        rule.onRoot().performTouchInput { moveBy(Offset(-60f, 0f)); up() }
        settle()
        assertEquals(listOf("start pc:chatgpt", "end pc:chatgpt"), events)
    }
}
