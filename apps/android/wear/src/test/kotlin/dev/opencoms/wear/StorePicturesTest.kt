package dev.opencoms.wear

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material.MaterialTheme
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The watch's screens for the store listing: made-up chats, once with the real logos and once with letters, 900 px. Google Play wants them as they are, without a frame or words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w225dp-h225dp-small-notlong-round-watch-xxxhdpi")
open class StorePicturesTest {
    /** Contests, and stores before a logo's owner said yes, get letters instead. */
    protected open val letters = false
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<WatchApp>()
    private val hub get() = app.hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> force(field: String, value: T, owner: Any = hub) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    private var listening by mutableStateOf(false)
    private var heard by mutableStateOf<String?>(null)

    @Before fun setUp() {
        rule.mainClock.autoAdvance = false
        Brands.lettersOnly = letters
        force("_contacts", listOf(
            Contact("pc:claude", "Claude", "claude"), Contact("pc:chatgpt", "ChatGPT", "chatgpt"),
            Contact("pc:grok-build", "Grok", "grok"), Contact("pc:openclaw", "OpenClaw", "openclaw"),
        ))
        force("_link", PhoneLink.CONNECTED, hub.finder)
        app.getSharedPreferences("opencoms_watch", Context.MODE_PRIVATE).edit().putBoolean(HintMemory.KEY, true).commit()
        hub.open = true
        hub.foreground = true
        hub.say = { _, _, _, _ -> }
    }

    @After fun reset() {
        Brands.lettersOnly = false
        force("_approvals", ApprovalsStateBody("none", "unavailable"))
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(300); rule.waitForIdle() } }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/${if (letters) "letters" else "store"}-watch-$name.png")
    private fun claude(st: AgentState) { force("_states", mapOf("pc:claude" to st)); settle() }
    private fun show() {
        rule.setContent { MaterialTheme { WatchScreen(hub, null, listening, heard, 0.5f, onPageAgent = {}, onPressStart = {}, onPressEnd = {}) } }
        settle()
    }

    @Test fun talk() {
        show(); shot("face-claude")
        listening = true; heard = "What's left on my calendar today?"; settle(); shot("ask")
        listening = false; heard = null
        claude(AgentState(last = Emotions.reply("Two things left today: a dentist visit at 3, and dinner with Sam at 7."))); shot("answer")
        rule.onNodeWithText("Two things left today", substring = true).assertExists()
    }

    @Test fun agents() {
        show()
        for (name in listOf("chatgpt", "grok", "openclaw")) {
            rule.onRoot().performTouchInput { swipeLeft(durationMillis = 100) }; settle(); shot("face-$name")
        }
        rule.onNodeWithText("Hold to talk to OpenClaw").assertExists()
    }

    /** The first page while something waits: who left a message. */
    @Test fun messages() {
        hub.shown = null
        for (name in listOf("openclaw", "chatgpt", "claude")) {
            hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply("It's done."), from = Senders.PHONE, agent = "pc:$name"))
        }
        show(); shot("messages")
        rule.onNodeWithContentDescription("Message from Claude").assertExists()
    }

    @Test fun approval() {
        show()
        force("_approvals", ApprovalsStateBody("a_1", "on", items = listOf(Approval(
            "1", "h", "openclaw", "OpenClaw", "Send an email", "Email about Saturday's drive", listOf("sam@example.com"), 1,
            "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map.", System.currentTimeMillis() + 290_000, true, "open",
        )))); settle(); shot("approval")
        repeat(3) { rule.onRoot().performTouchInput { swipeUp() }; settle() }
        shot("allow")
        rule.onNodeWithText("Allow").assertExists()
    }

    @Test fun recording() {
        val now = RecordingNow(Recording("a", 0, marks = listOf(1_000, 2_000)), 754_000, 0)
        rule.setContent { MaterialTheme { RecordingScreen(now, { 754_000 }, null, false, 0, onMark = {}, onPause = {}, onStop = {}, onDim = {}) } }
        settle(); shot("recording")
        rule.onNodeWithText("12:34").assertExists()
    }
}

/** The same screens with letters. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w225dp-h225dp-small-notlong-round-watch-xxxhdpi")
class StorePicturesWithLettersTest : StorePicturesTest() {
    override val letters = true
}
