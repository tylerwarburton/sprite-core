package dev.opencoms.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.Emotions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h960dp-xhdpi")
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val hub get() = ApplicationProvider.getApplicationContext<OpenComsApp>().hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> force(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    @Before fun freeze() { rule.mainClock.autoAdvance = false }

    private fun paired() {
        force(hub.relay, "_state", RelayState.ONLINE)
        force(hub, "_onboarded", true)
        force(hub, "_watch", WatchLink.CONNECTED)
        force(hub, "_agents", listOf(
            AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription"),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
        ))
    }

    private fun show() {
        rule.setContent {
            MaterialTheme(darkColorScheme(background = Color(0xFF0E1116), surface = Color(0xFF0E1116), primary = Color(0xFF7DD3FC))) {
                Surface(color = Color(0xFF0E1116)) { PhoneRoot(hub, null) {} }
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    private fun tap(text: String) { rule.onAllNodesWithText(text).onFirst().performClick(); settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")

    @Test fun onboarding() {
        show(); shot("1-welcome")
        tap("Get started"); tap("Claude"); tap("ChatGPT"); shot("2-pick")
        tap("Continue"); shot("3-first")
        tap("Claude"); shot("4-setup")
        tap("Use my Claude plan"); shot("5-command")
        tap("Done"); tap("I'm signed in"); shot("6-scan")
    }

    @Test fun home() {
        paired(); show(); shot("7-home")
        tap("Connections"); shot("9-connections")
        tap("Watch"); force(hub, "_watch", WatchLink.CONNECTED); rule.mainClock.advanceTimeBy(200); shot("10-watch")
    }

    @Test fun chat() {
        paired()
        val r = Emotions.reply("<<<happy>>> You have two things left today: a dentist visit at 3, and dinner with Sam at 7.")
        force(hub, "_items", listOf(
            ChatItem("a", "pc:claude", true, "What's left on my calendar today?", "watch"),
            ChatItem("b", "pc:claude", false, r.text, "computer", reply = r),
            ChatItem("c", "pc:claude", true, "Remind me an hour before the dentist", "phone"),
        ))
        force(hub, "_busy", setOf("pc:claude"))
        show(); shot("8-chat")
    }
}
