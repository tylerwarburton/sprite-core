package dev.opencoms.phone

import androidx.compose.ui.test.isToggleable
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
        VoiceCenter.get(app).tryService = { _, _ -> VoiceCheck(VoiceCheck.Works, VoiceCheck.Works) }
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
        force(VoiceCenter.get(app), "_checks", emptyMap<String, VoiceCheck>())
        kokoro(Kokoro.State.Missing)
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
        rule.onNodeWithText("No voice is linked yet.").assertExists()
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
        force(VoiceCenter.get(app), "_problem", "ChatGPT: The key was refused. Paste it again in Settings, Voice.")
        home(); shot("26-home-voice-problem")
        rule.onNodeWithText("ChatGPT: The key was refused. Paste it again in Settings, Voice.").assertExists()
    }

    @Test fun aKeyKeptOnTheServerNeedsOneTap() {
        val center = VoiceCenter.get(app)
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, voices = listOf(VoiceInfo("v1", "Darian - Laid-back"))))
        home()
        rule.onNodeWithText("ElevenLabs is ready. Turn it on.").assertExists()
        rule.onNodeWithText("Fix").performClick(); settle()
        rule.onNodeWithText("Ready, with the key on your server").performScrollTo(); shot("27-voice-elevenlabs-from-server")
        rule.onNode(isToggleable()).performScrollTo().performClick(); settle()
        rule.onNodeWithText("On for every agent").assertExists()
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
        assertEquals(emptyMap<String, String>(), center.settings.value.keys)
    }

    @Test fun whenTheServerIsAwayTheBuiltInVoiceTakesOver() {
        voices(VoiceSettings(elevenOn = true, elevenFromComputer = true, elevenVoices = listOf(ElevenVoice("v1", "Darian"))))
        val center = VoiceCenter.get(app)
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, note = "Your computer couldn't reach the OpenClaw server."))
        assertNull(center.serviceFor("claude"))
        // The next reply still tries it: by then it may be back.
        assertEquals(ElevenSpeech, center.serviceToTry("claude"))
        home(); shot("28-home-server-away")
        rule.onNodeWithText("ElevenLabs: Your computer couldn't reach the OpenClaw server.").assertExists()
        center.onVoiceState(VoiceStateBody(ref = "r", available = true, speak = listOf("p"), expiresIn = 900))
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
    }

    private val three = listOf("claude" to "Claude", "chatgpt" to "ChatGPT", "grok" to "Grok")
        .map { (id, name) -> AgentInfo(id, name, id, id, true, id, "subscription") }

    @Test fun eachAiSaysWhetherItsOwnVoiceWorks() {
        force(hub, "_agents", three)
        voices(VoiceSettings(
            keys = mapOf("grok" to "xai-test"), elevenOn = true, elevenFromComputer = true, choices = mapOf("grok" to "grok"),
            elevenVoices = listOf(ElevenVoice("a", "Darian", "Laid-back"), ElevenVoice("b", "Talia", "Warm")),
        ))
        force(VoiceCenter.get(app), "_checks", mapOf("grok" to VoiceCheck(VoiceCheck.Works, VoiceCheck.Works)))
        open(); shot("29-voice-own-or-not")
        rule.onNodeWithText("No own voice").assertExists()
        rule.onNodeWithText("Own voice needs an OpenAI key").assertExists()
        rule.onNodeWithText("Own voice works").assertExists()
        rule.onNodeWithText("Eve · Grok").assertExists()
        rule.onNodeWithText("On, except for Grok").assertExists()
        tap("ChatGPT"); shot("30-voice-own-needs-key")
        // ElevenLabs works for it, so nothing says that ElevenLabs needs a key.
        rule.onNodeWithText("ElevenLabs speaks and listens for ChatGPT").assertExists()
        rule.onNodeWithText("Needs a key").assertDoesNotExist()
        rule.onNodeWithText("Add OpenAI key").performScrollTo().performClick(); settle()
        rule.onNodeWithText("Link OpenAI").assertExists()
    }

    @Test fun pickingBetweenOwnVoiceAndElevenLabs() {
        force(hub, "_agents", three)
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test"), elevenOn = true, elevenFromComputer = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        val center = VoiceCenter.get(app)
        val deaf = VoiceCheck(VoiceCheck.Works, VoiceCheck.Failed("error 403"))
        center.tryService = { _, _ -> deaf }
        assertEquals(ElevenSpeech, center.serviceFor("grok"))
        open(); tap("Grok")
        rule.waitUntil(5_000) { center.checks.value["grok"] == deaf }
        settle(); shot("31-voice-own-failed")
        rule.onNodeWithText("error 403").assertExists()
        tap("Its own voice")
        assertEquals(GrokSpeech, center.serviceFor("grok"))
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
        rule.onNodeWithText("Grok voices").assertExists()
        tap("ElevenLabs")
        assertEquals(ElevenSpeech, center.serviceFor("grok"))
    }

    @Test fun aFailedTestIsRepeatedWhenThePageOpensAgain() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        val center = VoiceCenter.get(app)
        force(center, "_checks", mapOf("chatgpt" to VoiceCheck(VoiceCheck.Failed("Your computer isn't connected."))))
        open(); tap("ChatGPT")
        rule.waitUntil(5_000) { center.checks.value["chatgpt"]?.works == true }
    }

    @Test fun anAiWithoutAVoiceShowsWhoStandsIn() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        force(VoiceCenter.get(app), "_checks", mapOf("chatgpt" to VoiceCheck(VoiceCheck.Works, VoiceCheck.Works)))
        open(); tap("Claude"); shot("32-voice-borrowed")
        rule.onNodeWithText("Claude has no voice for other apps").assertExists()
        rule.onNodeWithText("ChatGPT speaks and listens for it.").assertExists()
    }

    @Test fun aServerThatIsAwayNeverAsksForAKey() {
        voices(VoiceSettings(elevenOn = true, elevenFromComputer = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        VoiceCenter.get(app).passes.failed("Your computer isn't connected.")
        open(); tap("Claude"); shot("33-voice-server-away")
        rule.onNodeWithText("ElevenLabs can't be used right now: Your computer isn't connected.").assertExists()
        rule.onNodeWithText("Needs a key").assertDoesNotExist()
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
        tap("ElevenLabs"); shot("21-elevenlabs-make-key")
        rule.onNodeWithText("Make a key").assertExists()
        rule.onNodeWithText("I have a key").performClick(); settle(); shot("34-elevenlabs-paste-key")
        // Nothing was copied yet.
        rule.onNodeWithText("Paste key").performClick(); settle()
        rule.onNodeWithText("Copy the key in ElevenLabs first.").assertExists()
    }

    @Test fun yourOwnKeyIsTestedAndCanReplaceTheServersKey() {
        val center = VoiceCenter.get(app)
        val voices = listOf(ElevenVoice("a", "Darian"))
        voices(VoiceSettings(elevenOn = true, elevenFromComputer = true, elevenVoices = voices))
        open(); tap("ElevenLabs")
        rule.onNodeWithText("Make a key").assertExists()
        rule.onNodeWithContentDescription("Back").performClick(); settle()
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenFromComputer = true, elevenVoices = voices))
        settle(); tap("ElevenLabs")
        rule.waitUntil(5_000) { center.checks.value["elevenlabs"]?.works == true }
        settle(); shot("35-elevenlabs-works")
        rule.onNodeWithText("ElevenLabs works").assertExists()
        rule.onNodeWithText("Hear it").assertExists()
    }

    @Test fun aKeyWithoutListeningSaysWhatToTurnOn() {
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        val center = VoiceCenter.get(app)
        center.tryService = { _, _ -> VoiceCheck(VoiceCheck.Works, VoiceCheck.Failed("error 401")) }
        open(); tap("ElevenLabs")
        rule.waitUntil(5_000) { center.checks.value["elevenlabs"]?.failed == true }
        settle(); shot("36-elevenlabs-no-listening")
        rule.onNodeWithText("Check in ElevenLabs that this key allows Speech to Text.").assertExists()
    }

    @Test fun ownVoiceAndBorrowedVoice() {
        voices(VoiceSettings(keys = mapOf("chatgpt" to "sk-test")))
        open(); shot("22-voice-linked")
        rule.onNodeWithText("Marin · ChatGPT").assertExists()
        rule.onNodeWithText("Cedar · borrowed from ChatGPT").assertExists()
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

    private fun tune(t: Kokoro.Tuning?) = force(VoiceCenter.get(app).kokoro, "_tuning", t)
    private fun kokoro(s: Kokoro.State) = force<Kokoro.State>(VoiceCenter.get(app).kokoro, "_state", s)

    @Test fun kokoroFromDownloadToVoices() {
        open()
        rule.onNodeWithText("Free, runs on this phone · 330 MB").performScrollTo().assertExists(); shot("34-voice-kokoro-offer")
        kokoro(Kokoro.State.Downloading(0.42f)); settle()
        rule.onNodeWithText("Downloading 42%").performScrollTo().assertExists(); shot("35-voice-kokoro-downloading")
        kokoro(Kokoro.State.Ready); voices(VoiceSettings(kokoro = true)); settle()
        rule.onNodeWithText("Heart · Kokoro").assertExists()
        tune(Kokoro.Tuning(2, 6)); tap("Kokoro"); shot("36-voice-kokoro-voices")
        rule.onNodeWithText("Finding the fastest setting, 2 of 6").assertExists()
        force(VoiceCenter.get(app), "_sampling", VoiceCenter.Sample("af_heart")); settle()
        rule.onNodeWithText("Getting ready…").assertExists()
        force(VoiceCenter.get(app), "_sampling", VoiceCenter.Sample("af_heart", sounding = true, muted = true))
        tune(Kokoro.Tuning(1, 0, listOf(Kokoro.Setup(Kokoro.MODEL, 4) to 1.4f))); settle(); shot("38-voice-kokoro-slow")
        rule.onNodeWithText("Playing, but the volume is off").assertExists()
        rule.onNodeWithText("Too slow on this phone").assertExists()
        rule.onNodeWithText("Copy details").performScrollTo().performClick()
        tune(Kokoro.Tuning(1, 0, listOf(Kokoro.Setup(Kokoro.MODEL, 4) to 0.6f))); settle()
        rule.onNodeWithText("Fast enough on this phone").assertExists()
        force<VoiceCenter.Sample?>(VoiceCenter.get(app), "_sampling", null)
        tune(null)
        rule.onNodeWithText("Heart").assertExists()
    }

    @Test fun speechToTextIsEasyToFind() {
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test", "grok" to "xai-test"), elevenOn = false, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        val center = VoiceCenter.get(app)
        open(); shot("38-voice-speech-to-text")
        rule.onNodeWithText("With Grok").assertExists()
        tap("Speech to text")
        rule.waitUntil(5_000) { center.checks.value["grok"]?.works == true }
        tap("ElevenLabs")
        assertEquals(ElevenSpeech, center.listenerFor("claude"))
        assertEquals(GrokSpeech, center.serviceFor("claude"))
        rule.waitUntil(5_000) { center.checks.value["elevenlabs"]?.works == true }
        settle(); shot("39-speech-to-text-page")
        rule.onNodeWithText("Needs an OpenAI key").assertExists()
    }

    @Test fun theChatOffersToTalk() {
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        home(); shot("40-home-microphone")
        rule.onNodeWithContentDescription("Talk to Claude").performClick(); settle()
        val opened = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        assertEquals(TalkActivity::class.java.name, opened.component?.className)
    }

    @Test fun kokoroSpeaksWhileElevenLabsListens() {
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian")), kokoro = true))
        val center = VoiceCenter.get(app)
        center.tryService = { _, _ -> VoiceCheck(VoiceCheck.Works, VoiceCheck.Unused) }
        assertEquals(ElevenSpeech, center.serviceFor("claude"))
        open(); tap("Claude"); tap("On this phone")
        assertEquals(KokoroSpeech, center.serviceFor("claude"))
        assertEquals(ElevenSpeech, center.listenerFor("claude"))
        assertEquals(ElevenSpeech, center.serviceFor("chatgpt"))
        rule.waitUntil(5_000) { center.checks.value["kokoro"]?.works == true }
        settle(); shot("37-voice-kokoro-for-claude")
        rule.onNodeWithText("Kokoro speaks, ElevenLabs listens for it.").assertExists()
        rule.onNodeWithText("Listening").assertDoesNotExist()
    }
}
