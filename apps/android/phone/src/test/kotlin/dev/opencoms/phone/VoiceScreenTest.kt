package dev.opencoms.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.VoiceGetBody
import dev.opencoms.protocol.VoiceInfo
import dev.opencoms.protocol.VoiceStateBody
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class VoiceScreenTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val hub get() = app.hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> force(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    private fun voices(s: VoiceSettings) = force(VoiceCenter.get(app), "_settings", s)

    @Before fun setUp() {
        rule.mainClock.autoAdvance = false
        FakeKeyStore.install()
        // There is no computer here: what the phone asks it goes nowhere, and each test gives the answers itself.
        val nowhere: suspend (VoiceGetBody) -> Boolean = { true }
        val passes = VoiceCenter.get(app).passes
        passes.javaClass.getDeclaredField("send").apply { isAccessible = true }.set(passes, nowhere)
        force(hub.relay, "_state", RelayState.ONLINE)
        force(hub, "_onboarded", true)
        force(hub, "_agents", listOf(
            AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription"),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
        ))
        voices(VoiceSettings())
    }

    @After fun reset() {
        voices(VoiceSettings())
        force<String?>(VoiceCenter.get(app), "_problem", null)
        VoiceCenter.get(app).passes.clear()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    private fun tap(text: String) { rule.onAllNodesWithText(text).onFirst().performScrollTo().performClick(); settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")

    private fun open() {
        rule.setContent { OpenComsTheme { PhoneRoot(hub, null) {} } }
        settle()
        rule.onNodeWithContentDescription("Settings", substring = true).performClick(); settle()
        tap("Voice")
    }

    private fun home() {
        rule.setContent { OpenComsTheme { PhoneRoot(hub, null) {} } }
        settle()
    }

    @Test fun homeSaysWhenTheBuiltInVoiceIsUsed() {
        home(); shot("25-home-built-in-voice")
        rule.onNodeWithText("No AI voice is linked yet.").assertExists()
        rule.onNodeWithText("Fix").performClick(); settle()
        rule.onNodeWithText("Speech accounts").assertExists()
    }

    @Test fun homeIsQuietWhenAVoiceIsLinked() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        home()
        rule.onNodeWithText("Using the built-in voice").assertDoesNotExist()
    }

    @Test fun homeSaysWhyALinkedVoiceFailed() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        force(VoiceCenter.get(app), "_problem", "ChatGPT: 401: wrong key")
        home(); shot("26-home-voice-problem")
        rule.onNodeWithText("ChatGPT: 401: wrong key").assertExists()
    }

    @Test fun aKeyKeptOnTheServerNeedsOneTap() {
        val center = VoiceCenter.get(app)
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, voices = listOf(VoiceInfo("v1", "Darian - Laid-back"))))
        home()
        rule.onNodeWithText("ElevenLabs is ready. Turn it on.").assertExists()
        rule.onNodeWithText("Fix").performClick(); settle()
        rule.onNodeWithText("Ready. The key stays on your server.").performScrollTo(); shot("27-voice-elevenlabs-from-server")
        tap("ElevenLabs")
        rule.onNodeWithText("On for every AI").assertExists()
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
        assertEquals(emptyMap<String, String>(), center.settings.value.keys)
    }

    @Test fun whenTheServerIsAwayTheBuiltInVoiceTakesOver() {
        voices(VoiceSettings(elevenOn = true, elevenFromComputer = true, elevenVoices = listOf(ElevenVoice("v1", "Darian"))))
        val center = VoiceCenter.get(app)
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, note = "Your computer couldn't reach the OpenClaw server."))
        assertNull(center.serviceFor("claude"))
        home(); shot("28-home-server-away")
        rule.onNodeWithText("ElevenLabs: Your computer couldn't reach the OpenClaw server.").assertExists()
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, speak = listOf("p"), expiresIn = 900))
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
    }

    @Test fun openClawAgentsBorrowALinkedVoice() {
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test")))
        force(hub, "_agents", listOf(
            AgentInfo("openclaw", "Claw", "openclaw", "openclaw", true, "openclaw", "local"),
            AgentInfo("openclaw:ronnie", "Ronnie", "openclaw", "openclaw", true, "openclaw", "local"),
        ))
        val center = VoiceCenter.get(app)
        for (id in listOf("pc:openclaw", "pc:openclaw:ronnie")) {
            assertEquals("openclaw", center.aiFor(id))
            assertEquals(GrokSpeech, center.serviceFor(center.aiFor(id)))
            assertNotNull(center.voiceFor(GrokSpeech, center.aiFor(id)))
        }
    }

    @Test fun nothingLinked() {
        open(); shot("20-voice-empty")
        rule.onAllNodesWithText("Phone's built-in voice").onFirst().assertExists()
        tap("ElevenLabs"); shot("21-voice-link-elevenlabs")
        rule.onNodeWithText("Link ElevenLabs").assertExists()
    }

    @Test fun ownVoiceAndBorrowedVoice() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        open(); shot("22-voice-linked")
        rule.onNodeWithText("Marin · ChatGPT").assertExists()
        rule.onNodeWithText("Cedar · ChatGPT").assertExists()
        tap("Claude"); shot("23-voice-pick")
        rule.onNodeWithText("Claude's voice").assertExists()
    }

    @Test fun elevenLabsForEveryone() {
        voices(VoiceSettings(
            keys = mapOf("chatgpt" to "sk-test", "elevenlabs" to "sk_test"), elevenOn = true,
            elevenVoices = listOf(ElevenVoice("a", "Darian", "Laid-back"), ElevenVoice("b", "Talia", "Warm")),
        ))
        open(); shot("24-voice-elevenlabs-on")
        rule.onNodeWithText("Darian · ElevenLabs").assertExists()
        rule.onNodeWithText("Talia · ElevenLabs").assertExists()
    }
}
