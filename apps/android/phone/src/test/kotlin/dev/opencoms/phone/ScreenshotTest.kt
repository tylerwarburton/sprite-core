package dev.opencoms.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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

    private fun show(fontScale: Float = 1f) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                OpenComsTheme { PhoneRoot(hub, null) {} }
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    private fun tap(text: String) { rule.onAllNodesWithText(text).onFirst().performClick(); settle() }
    private fun press(label: String) { rule.onNodeWithContentDescription(label, substring = true).performClick(); settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")

    private fun chatting() {
        paired()
        val r = Emotions.reply("<<<happy>>> You have two things left today: a dentist visit at 3, and dinner with Sam at 7.")
        force(hub, "_items", listOf(
            ChatItem("a", "pc:claude", true, "What's left on my calendar today?", "watch"),
            ChatItem("b", "pc:claude", false, r.text, "computer", reply = r),
            ChatItem("c", "pc:claude", true, "Remind me an hour before the dentist", "phone"),
        ))
        force(hub, "_busy", setOf("pc:claude"))
    }

    @Test fun onboarding() {
        show(); shot("1-welcome")
        tap("Get started"); tap("Claude"); tap("ChatGPT"); shot("2-pick")
        tap("Continue"); shot("3-first")
        tap("Claude"); shot("4-setup")
        tap("Use my Claude plan"); shot("5-command")
        tap("Done"); tap("I'm signed in"); shot("6-scan")
        // Back walks the setup steps one at a time instead of leaving the setup.
        press("Back"); rule.onNodeWithText("Sign in to Claude").assertExists()
        press("Back"); rule.onNodeWithText("Run this on your computer").assertExists()
        press("Back"); rule.onNodeWithText("Use my Claude plan").assertExists()
    }

    @Test fun home() {
        paired(); show()
        rule.onNodeWithText("OpenComs").assertExists()
        rule.onNodeWithText(versionLabel, substring = true).assertDoesNotExist()
        shot("7-home")
        press("Settings"); shot("9-settings")
        rule.onNodeWithText("Version $versionLabel").assertExists()
        tap("Watch"); force(hub, "_watch", WatchLink.CONNECTED); settle(); shot("10-watch")
        press("Back"); rule.onNodeWithText("Run setup again").assertExists()
        tap("Claude"); shot("11-connected")
    }

    @Test fun chat() {
        chatting(); show(); shot("8-chat")
        tap("ChatGPT")
        rule.onNodeWithText("What's left on my calendar today?").assertDoesNotExist()
    }

    /** Samsung's larger text setting on a narrow phone. */
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    @Test fun largeText() {
        chatting(); show(1.4f); shot("large-chat")
        press("Settings"); shot("large-settings")
    }
}
