package dev.opencoms.phone

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.Protocol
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
        VoiceCenter.get(app).tryService = { _, _ -> VoiceCheck(VoiceCheck.Works, VoiceCheck.Works) }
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
        force(VoiceCenter.get(app), "_checks", emptyMap<String, VoiceCheck>())
        kokoro(Kokoro.State.Missing)
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    /** An agent at the top of the chat that isn't chosen has no words, only its logo. */
    private fun tap(text: String) {
        val all = rule.onAllNodesWithText(text).takeIf { it.fetchSemanticsNodes().isNotEmpty() } ?: rule.onAllNodesWithContentDescription(text)
        rule.bring(all.onFirst()).performClick(); settle()
    }
    // The button sits below the scrolling part.
    private fun unlink() { rule.onNodeWithText("Unlink").performClick(); settle() }
    private fun press(label: String) { rule.onNodeWithContentDescription(label).performClick(); settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")

    private fun open() {
        rule.setContent { OpenComsTheme { PhoneRoot(hub, null) {} } }
        settle()
        press("Menu"); tap("Settings"); tap("Voice")
    }

    private fun home() {
        rule.setContent { OpenComsTheme { PhoneRoot(hub, null) {} } }
        settle()
    }

    /** Nothing is broken when no voice was ever linked, so nothing says so. */
    @Test fun homeIsQuietBeforeAVoiceIsLinked() {
        home(); shot("25-home-built-in-voice")
        rule.onNodeWithText("Using the built-in voice").assertDoesNotExist()
        rule.onNodeWithText("Fix").assertDoesNotExist()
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
        rule.onNodeWithText("Fix").performClick(); settle()
        rule.onNodeWithText("Who sounds like what").assertExists()
    }

    @Test fun aSwitchLeftOnFromTheServerDaysAsksForAKey() {
        // What a phone that used the key on a server still has saved.
        voices(Protocol.json.decodeFromString(VoiceSettings.serializer(), """{"elevenOn":true,"elevenFromComputer":true,"elevenVoices":[{"id":"v1","name":"Darian"}]}"""))
        val center = VoiceCenter.get(app)
        assertNull(center.serviceFor("claude"))
        assertNull(center.listenerFor("claude"))
        home()
        rule.onNodeWithText("No voice is linked yet.").assertExists()
        rule.onNodeWithText("Fix").performClick(); settle()
        rule.onNodeWithText("Connect").assertExists()
    }

    private val three = listOf("claude" to "Claude", "chatgpt" to "ChatGPT", "grok" to "Grok")
        .map { (id, name) -> AgentInfo(id, name, id, id, true, id, "subscription") }

    @Test fun eachAiSaysWhetherItsOwnVoiceWorks() {
        force(hub, "_agents", three)
        voices(VoiceSettings(
            keys = mapOf("grok" to "xai-test", "elevenlabs" to "sk_test"), elevenOn = true, choices = mapOf("grok" to "grok"),
            elevenVoices = listOf(ElevenVoice("a", "Darian", "Laid-back"), ElevenVoice("b", "Talia", "Warm")),
        ))
        force(VoiceCenter.get(app), "_checks", mapOf("grok" to VoiceCheck(VoiceCheck.Works, VoiceCheck.Works)))
        open(); shot("29-voice-own-or-not")
        rule.onNodeWithText("No own voice").assertExists()
        rule.onNodeWithText("Needs API key").assertExists()
        rule.onNodeWithText("Own voice works").assertExists()
        rule.onNodeWithText("Eve · Grok").assertExists()
        rule.onNodeWithText("On, except for Grok").assertExists()
        tap("ChatGPT"); shot("30-voice-own-needs-key")
        // ElevenLabs works for it, so nothing says that ElevenLabs needs a key.
        rule.onNodeWithText("ElevenLabs speaks and listens for ChatGPT").assertExists()
        rule.onNodeWithText("Needs API key").assertDoesNotExist()
        rule.bring(rule.onNodeWithText("OpenAI API key")).performClick(); settle()
        rule.onNodeWithText("Link OpenAI").assertExists()
    }

    @Test fun aKeyIsRemovedOnTheAisOwnPage() {
        force(hub, "_agents", three)
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test")))
        open()
        rule.onNodeWithText("Speech accounts").assertDoesNotExist()
        tap("Grok"); shot("41-voice-own-key")
        rule.onNodeWithText("Added").assertExists()
        tap("Grok API key"); unlink()
        // Back on Grok's page, not on the list.
        rule.onNodeWithText("Grok's voice").assertExists()
        rule.onNodeWithText("Not added").assertExists()
        assertNull(VoiceCenter.get(app).serviceFor("grok"))
    }

    @Test fun aKeyWithoutItsAiIsRemovedUnderSpeechToText() {
        voices(VoiceSettings(keys = mapOf("gemini" to "g-test")))
        open(); tap("Speech to text")
        rule.waitUntil(5_000) { VoiceCenter.get(app).checks.value["gemini"]?.works == true }
        settle(); tap("Change Gemini key"); unlink()
        rule.onNodeWithText("Used on your watch and phone").assertExists()
        assertNull(VoiceCenter.get(app).listenerFor("claude"))
    }

    @Test fun pickingBetweenOwnVoiceAndElevenLabs() {
        force(hub, "_agents", three)
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test", "elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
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

    @Test fun openClawAgentsBorrowALinkedVoice() {
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test")))
        force(hub, "_agents", listOf(
            AgentInfo("openclaw", "Scout", "openclaw", "openclaw", true, "openclaw", "local"),
            AgentInfo("openclaw:mail", "Mail", "openclaw", "openclaw", true, "openclaw", "local"),
        ))
        val center = VoiceCenter.get(app)
        for (id in listOf("pc:openclaw", "pc:openclaw:mail")) {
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

    @Test fun yourOwnKeyIsTested() {
        val center = VoiceCenter.get(app)
        val voices = listOf(ElevenVoice("a", "Darian"))
        open(); tap("ElevenLabs")
        rule.onNodeWithText("Make a key").assertExists()
        rule.onNodeWithContentDescription("Back").performClick(); settle()
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = voices))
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
        rule.bring(rule.onNodeWithText("Free, runs on this phone · 330 MB")).assertExists(); shot("34-voice-kokoro-offer")
        kokoro(Kokoro.State.Downloading(0.42f)); settle()
        rule.bring(rule.onNodeWithText("Downloading 42%")).assertExists(); shot("35-voice-kokoro-downloading")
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
        rule.bring(rule.onNodeWithText("Copy details")).performClick()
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
        rule.onNodeWithText("Change Grok key").assertDoesNotExist()
        rule.onAllNodesWithText("Needs API key").assertCountEquals(2)
    }

    @Test fun theListeningTestUsesOneOfTheUsersOwnAis() {
        force(hub, "_agents", listOf(AgentInfo("grok", "Grok", "grok", "grok", true, "grok", "subscription")))
        voices(VoiceSettings(keys = mapOf("grok" to "xai-test"), voices = mapOf("grok/claude" to GrokSpeech.voices.last().id, "grok/grok" to GrokSpeech.voices.first().id)))
        val center = VoiceCenter.get(app)
        val tried = java.util.concurrent.CopyOnWriteArrayList<String>()
        center.tryService = { _, voice -> tried += voice; VoiceCheck(VoiceCheck.Works, VoiceCheck.Works) }
        open(); tap("Speech to text")
        rule.waitUntil(5_000) { tried.isNotEmpty() }
        assertEquals(listOf(GrokSpeech.voices.first().id), tried.toList())
    }

    /** Says [words] into the chat's microphone, which stays open until Stop or Send. */
    private fun speaks(words: String, answer: () -> String? = { words }) {
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        hub.dictation.mic = { over, sound ->
            sound(ByteArray(3_200))
            while (!over()) kotlinx.coroutines.delay(5)
            true
        }
        hub.dictation.open = { _, onWords ->
            SpeechPress(open = { part, end, fail ->
                object : Listening {
                    override fun audio(pcm: ByteArray) = part(words)
                    override fun finish() = answer().let { if (it == null) fail("no connection") else end(it) }
                    override fun cancel() {}
                }
            }, onPartial = onWords, timeoutMs = 2_000)
        }
    }

    private fun until(what: () -> Boolean) {
        repeat(250) {
            rule.mainClock.advanceTimeBy(50); rule.waitForIdle()
            if (what()) return settle()
            Thread.sleep(20)
        }
        throw AssertionError("it never happened")
    }

    private fun says(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun sent() = hub.items.value.filter { it.fromUser }.map { it.text }
    private val question = "Move my dentist appointment to Friday afternoon, and tell Sam I'll be a bit late"

    @Test fun talkingStaysInTheChat() {
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        speaks(question)
        home(); shot("40-home-microphone")
        press("Talk to Claude"); until { says(question) }
        assertEquals(null, org.robolectric.Shadows.shadowOf(app).nextStartedActivity)
        force(hub.dictation, "_loud", SPOKEN); settle(); shot("41-talking")
        // Stop: the words can be read and changed first.
        press("Stop"); until { hub.dictation.now.value == null }
        rule.onNodeWithContentDescription("Message Claude").assertTextEquals(question); shot("42-talked")
        assertEquals(emptyList<String>(), sent())
        // More words come after the ones that are there, and Send sends all of it.
        speaks("Thanks"); press("Talk to Claude"); until { says("$question Thanks") }
        press("Send"); until { sent().isNotEmpty() }
        assertEquals(listOf("$question Thanks"), sent())
        rule.onNodeWithContentDescription("Message Claude").assertTextEquals("Message Claude", ""); shot("43-talk-sent")
    }

    @Test fun aSpokenMessageSurvivesNoSignal() {
        var signal = false
        speaks("Call me later") { if (signal) "Call me later" else null }
        home(); press("Talk to Claude"); until { says("Call me later") }
        press("Send"); until { says("No signal. Your words are kept: tap to try again.") }; shot("44-talk-no-signal")
        assertEquals(emptyList<String>(), sent())
        signal = true
        tap("No signal. Your words are kept: tap to try again."); until { sent().isNotEmpty() }
        assertEquals(listOf("Call me later"), sent())
    }

    /** The settings open over the chat: the microphone closes, and nothing is lost. */
    @Test fun leavingTheChatStopsTheMicrophone() {
        speaks("Half a thought")
        home(); press("Talk to Claude"); until { says("Half a thought") }
        press("Menu"); tap("Settings"); until { hub.dictation.now.value == null }
        assertEquals("Half a thought", hub.dictation.written.value)
        press("Back"); until { says("Half a thought") }
    }

    @Test fun talkingWithoutAVoiceServiceShowsWhereToSetItUp() {
        speaks("x"); hub.dictation.open = { _, _ -> null }
        home(); press("Talk to Claude"); until { says("Speech to text isn't set up yet. Tap to set it up.") }
    }

    /** A refused key or an empty account: the next words go to whatever still works, and in the end to the device itself. */
    @Test fun aServiceThatTurnsUsAwayMakesRoom() {
        val center = VoiceCenter.get(app)
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test", "grok" to "xai-test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        center.failed(ElevenSpeech, "Failed to connect to /10.0.0.1")
        assertEquals("bad signal passes", ElevenSpeech, center.speakerNow("claude"))
        center.failed(ElevenSpeech, "error 401")
        assertEquals(listOf(GrokSpeech, GrokSpeech), listOf(center.speakerNow("claude"), center.listenerNow("claude")))
        assertEquals("the settings still say what was chosen", ElevenSpeech, center.serviceFor("claude"))
        center.failed(GrokSpeech, "insufficient_quota")
        assertEquals(listOf(null, null), listOf(center.speakerNow("claude"), center.listenerNow("claude")))
        // Whatever the person changes may be just what was wrong.
        center.turnEleven(false)
        assertEquals(GrokSpeech, center.speakerNow("claude"))
        center.turnEleven(true)
        assertEquals(ElevenSpeech, center.speakerNow("claude"))
    }

    /** Switched off, it costs nothing: the device speaks and listens, until ElevenLabs is picked for listening alone. */
    @Test fun elevenLabsOffIsOffForListeningToo() {
        val center = VoiceCenter.get(app)
        voices(VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian")), listener = "elevenlabs"))
        assertEquals(ElevenSpeech, center.listenerNow("claude"))
        center.turnEleven(false)
        assertEquals(listOf(null, null), listOf(center.speakerNow("claude"), center.listenerNow("claude")))
        center.chooseListener(ElevenSpeech)
        assertEquals(listOf(null, ElevenSpeech), listOf(center.speakerNow("claude"), center.listenerNow("claude")))
        open()
        rule.onNodeWithText("Only listens").assertExists()
        center.turnEleven(true)
        assertEquals(listOf(ElevenSpeech, ElevenSpeech), listOf(center.speakerNow("claude"), center.listenerNow("claude")))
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
