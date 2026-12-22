package dev.opencoms.wear

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material.MaterialTheme
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.Emotions
import kotlinx.coroutines.flow.MutableStateFlow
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
    private fun <T> force(field: String, value: T) {
        val f = hub.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(hub) as MutableStateFlow<T>).value = value
    }

    @Before fun freeze() {
        rule.mainClock.autoAdvance = false
        force("_contacts", listOf(Contact("pc:claude", "Claude", "claude"), Contact("pc:chatgpt", "ChatGPT", "chatgpt")))
        force("_phone", PhoneLink.CONNECTED)
    }

    private fun answered() = force("_states", mapOf(
        "pc:claude" to AgentState(last = Emotions.reply("<<<happy>>> Two things left today: a dentist visit at 3, and dinner with Sam at 7.")),
    ))

    private fun show(listening: Boolean = false, heard: String? = null) {
        rule.setContent {
            MaterialTheme {
                WatchScreen(hub, null, listening, heard, 0.5f, onPageAgent = {}, onPressStart = {}, onPressEnd = {}, onQuick = { _, _ -> })
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    private fun next() { rule.onRoot().performTouchInput { swipeLeft(durationMillis = 100) }; settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/watch-$name.png")

    @Test fun pages() {
        show(); shot("1-ready")
        next(); shot("2-next")
        next(); shot("5-last")
        // settings is the last page, and the only one with the version
        rule.onNodeWithText("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}").assertIsDisplayed()
        rule.onNodeWithText("Phone connected").assertIsDisplayed()
    }

    @Test fun reply() { answered(); show(); shot("3-reply") }

    @Test fun quickReplies() {
        show()
        rule.onAllNodes(hasClickAction()).onFirst().performClick(); settle()
        rule.onNodeWithText("Tell me a joke").assertIsDisplayed(); shot("6-quick")
    }

    /** 40 mm watch: the longest reply still leaves the talk button on screen. */
    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun smallWatch() { answered(); show(); shot("7-small") ; rule.onNodeWithContentDescription("Hold to talk").assertIsDisplayed() }

    @Test fun listening() { show(listening = true, heard = "What's left on my calendar today?"); shot("4-listening") }
}
