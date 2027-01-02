package dev.opencoms.wear

import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.SystemClock
import android.view.View
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.wear.compose.material.MaterialTheme
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.FilePartBody
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.OpenRequest
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.Segment
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.short
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
        force("_link", PhoneLink.CONNECTED, hub.finder)
        hintSeen(true)
        hub.open = true
        hub.foreground = true
        hub.say = { _, _, _, _ -> }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    }

    private val app get() = ApplicationProvider.getApplicationContext<WatchApp>()
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val loud get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private fun hintSeen(seen: Boolean) =
        app.getSharedPreferences("opencoms_watch", Context.MODE_PRIVATE).edit().putBoolean(HintMemory.KEY, seen).commit()

    private val r = Emotions.reply("<<<happy>>> Two things left today: a dentist visit at 3, and dinner with Sam at 7.")
    private var byButton by mutableStateOf(false)
    private val turns = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private var listening by mutableStateOf(false)
    private var released by mutableStateOf(false)
    private var live by mutableStateOf(true)
    private var heard by mutableStateOf<String?>(null)
    private val events = mutableListOf<String>()

    private fun claude(st: AgentState) { force("_states", mapOf("pc:claude" to st)); settle() }

    private var entered by mutableStateOf(0)

    /** The system's letter size. 1.24 is the largest a Wear OS watch offers. */
    private var letters = 1f

    private fun show() {
        rule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, letters)) {
                MaterialTheme {
                    WatchScreen(
                        hub, null, listening, heard, 0.5f, onPageAgent = {}, onSettings = { events += "settings" },
                        onPressStart = { events += "start $it" }, onPressEnd = { events += "end $it" }, byButton = byButton, turns = turns, entered = entered, released = released, live = live,
                    )
                }
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(300); rule.waitForIdle() } }
    private fun next() { rule.onRoot().performTouchInput { swipeLeft(durationMillis = 100) }; settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/watch-$name.png")
    private fun sees(text: String) = rule.onNodeWithText(text).assertIsDisplayed()

    /** Without a phone or a signal you can go on talking, and the screen says that nothing is lost. */
    @Test fun weakSignal() {
        show()
        claude(AgentState()); live = false; listening = true; settle(); sees("Recording. Let go to send"); shot("weak-recording")
        released = true; settle(); sees("Weak signal, sending…"); shot("weak-sending")
        listening = false; released = false; live = true
        claude(AgentState()); hub.hint("pc:claude", Unsent.SAVED); settle(); sees(Unsent.SAVED); shot("weak-saved")
        claude(AgentState()); force("_waiting", listOf(UnsentMessage("1", "pc:claude", 0)), hub.unsent); settle()
        sees("Waiting to send"); sees("1"); shot("weak-waiting")
        force("_waiting", List(2) { UnsentMessage("$it", "pc:claude", 0) }, hub.unsent); settle(); sees("2"); shot("weak-waiting-2")
        next(); next(); sees("Waiting to send"); shot("weak-waiting-settings")
        force("_waiting", emptyList<UnsentMessage>(), hub.unsent)
    }

    /** A card of its own, with one thing to do, and nothing of the raw error. */
    @Test fun errors() {
        show()
        fun error(p: dev.opencoms.protocol.Problem, replyTo: String? = null) { claude(AgentState()); claude(AgentState(last = p.reply(replyTo), mood = "sad")) }
        error(dev.opencoms.protocol.Problems.of("copilot", "Copilot", "Error: Access denied by policy settings"))
        sees("GitHub is blocking Copilot for this account."); sees("Fix on phone"); shot("error-link")
        rule.onNodeWithText("Check that", substring = true).assertDoesNotExist()
        rule.onNodeWithText("More").assertDoesNotExist()
        error(dev.opencoms.protocol.Problems.of("kimi", "Kimi Code", "Your current subscription does not have access to Kimi Code right now. Upgrade your plan"))
        sees("Your Kimi Code plan doesn't include this."); sees("Fix on phone"); shot("error-plan")
        force("_states", mapOf("pc:claude" to AgentState()))
        hub.javaClass.getDeclaredField("asked").apply { isAccessible = true }.let { @Suppress("UNCHECKED_CAST") (it.get(hub) as MutableMap<String, Pair<String, String>>)["pc:claude"] = "q" to "Hi" }
        error(dev.opencoms.protocol.Problems.of("claude", "Claude", "Claude returned 429"), "q")
        sees("Claude is getting too many messages."); sees("Wait a minute."); sees("Try again"); shot("error-again")
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun errorOnSmallWatch() {
        show()
        claude(AgentState(last = dev.opencoms.protocol.Problems.of("copilot", "Copilot", "Error: Access denied by policy settings").reply(), mood = "sad"))
        sees("Fix on phone"); shot("small-error")
    }

    /** An answer from an agent you turned away from waits, and never pulls you back. */
    @Test fun replyFromAnotherAgent() {
        show()
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, r, from = Senders.PHONE, agent = "pc:chatgpt")); settle()
        sees("ChatGPT replied"); sees("Hold to talk to Claude"); shot("23-reply-waiting")
        rule.onNodeWithText("ChatGPT replied").performClick(); settle()
        rule.onNodeWithText("ChatGPT replied").assertDoesNotExist()
        assertEquals("pc:chatgpt", hub.shown)
        assertEquals(emptyList<String>(), events)
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun replyFromAnotherAgentOnSmallWatch() {
        show(); claude(AgentState(last = r)); sees(r.text)
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, r, from = Senders.PHONE, agent = "pc:chatgpt")); settle()
        rule.onNodeWithContentDescription("1 message").assertIsDisplayed(); shot("small-23-reply-waiting")
        rule.onNodeWithContentDescription("1 message").performClick(); settle()
        assertEquals("pc:chatgpt", hub.shown)
    }

    private fun says(agent: String, text: String = r.text) {
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply(text), from = Senders.PHONE, agent = agent)); settle()
    }
    private fun logo(name: String) = rule.onNodeWithContentDescription("Message from $name")
    private fun manyAgents() = force("_contacts", listOf("Claude", "ChatGPT", "Grok", "Gemini", "OpenClaw", "Copilot", "Hermes").map { Contact("pc:${it.lowercase()}", it, it.lowercase()) })

    /** The first page is there only while something waits. Opening one leaves the others. */
    @Test fun messagesComeFirst() {
        hub.shown = null
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, r, from = Senders.PHONE, agent = "pc:claude"))
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply("Your table is booked."), from = Senders.PHONE, agent = "pc:chatgpt"))
        show()
        logo("Claude").assertIsDisplayed(); logo("ChatGPT").assertIsDisplayed(); shot("25-messages-2")
        rule.onNodeWithContentDescription("2 messages").assertDoesNotExist()
        logo("ChatGPT").performClick(); settle()
        assertEquals("pc:chatgpt", hub.shown); sees("Your table is booked."); shot("25-messages-opened")
        assertEquals(listOf("pc:claude"), hub.messages.value.map { it.agent })
        rule.onNodeWithContentDescription("1 message").performClick(); settle()
        assertEquals("pc:claude", hub.shown); sees(r.text)
        // nothing left: Claude is the first page again
        settle()
        rule.onRoot().performTouchInput { swipeRight(durationMillis = 100) }; settle()
        assertEquals("pc:claude", hub.shown)
        assertTrue(hub.messages.value.isEmpty())
    }

    /** Opened from the icon or the list of apps: a message that reaches the screen a moment later still comes first. */
    @Test fun openingShowsWhatWaits() {
        manyAgents()
        show(); next(); assertEquals("pc:chatgpt", hub.shown)
        entered++
        says("pc:grok")
        logo("Grok").assertIsDisplayed()
        assertEquals(null, hub.shown)
    }

    /** The page you're on stays put when the messages page appears in front of it. */
    @Test fun messagePageNeverMovesYou() {
        manyAgents()
        show(); next(); assertEquals("pc:chatgpt", hub.shown)
        says("pc:grok"); assertEquals("pc:chatgpt", hub.shown); sees("Grok replied")
        says("pc:claude"); sees("Claude replied")
        rule.mainClock.advanceTimeBy(8_000); settle()
        rule.onNodeWithText("Claude replied").assertDoesNotExist(); shot("26-count")
        rule.onNodeWithContentDescription("2 messages").performClick(); rule.mainClock.advanceTimeBy(1_000); settle()
        logo("Grok").assertIsDisplayed(); logo("Claude").assertIsDisplayed()
        assertEquals(null, hub.shown)
    }

    private fun everyone(n: Int, name: String) {
        manyAgents(); hub.shown = null
        hub.contacts.value.take(n).forEach { hub.onEnvelope(Envelope.make(Types.MSG_AGENT, r, from = Senders.PHONE, agent = it.id)) }
        show(); logo("Claude").assertIsDisplayed(); shot(name)
    }
    @Test fun messagesFromOne() = everyone(1, "25-messages-1")
    @Test fun messagesFromThree() = everyone(3, "25-messages-3")
    @Test fun messagesFromSeven() = everyone(7, "25-messages-7")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun messagesFromFourOnSmallWatch() = everyone(4, "small-25-messages-4")

    /** The wrist is turned away: the app is still there, and nearly black. */
    @Test fun resting() {
        var resting by mutableStateOf(false)
        rule.setContent { MaterialTheme { WatchScreen(hub, null, false, null, 0f, onPageAgent = {}, onPressStart = { events += "start" }, onPressEnd = {}, resting = resting) } }
        settle(); next()
        resting = true; settle(); shot("24-resting")
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, r, from = Senders.PHONE, agent = "pc:claude")); settle(); shot("24-resting-reply")
        rule.onNodeWithText("Claude replied", useUnmergedTree = true).assertExists()
        // back on the same agent as before
        resting = false; settle(); sees("Hold to talk to ChatGPT")
    }

    /** The screen is the watch's biggest use of battery: lit in use, and not much longer. */
    @Test fun screenStaysOnOnlyInUse() {
        var resting by mutableStateOf(false)
        var front by mutableStateOf(true)
        lateinit var view: View
        rule.setContent {
            view = LocalView.current
            MaterialTheme { WatchScreen(hub, null, listening, null, 0f, onPageAgent = {}, onPressStart = {}, onPressEnd = {}, resting = resting, front = front) }
        }
        fun wait(seconds: Int) { rule.mainClock.advanceTimeBy(seconds * 1_000L); settle() }
        fun lit(why: String) = assertTrue(why, view.keepScreenOn)
        fun dark(why: String) = assertFalse(why, view.keepScreenOn)
        settle(); lit("just opened")
        wait(21); dark("nobody touched it")
        next(); lit("a swipe"); wait(12); lit("still"); wait(10); dark("the swipe is long over")
        rule.onRoot().performTouchInput { swipeRight(durationMillis = 100) }; settle(); wait(21); dark("back on Claude")

        listening = true; settle(); wait(100); lit("while talking")
        listening = false; claude(AgentState(thinking = true)); wait(50); lit("while waiting")
        wait(15); dark("a slow answer comes with a buzz")

        val long = "It rains until noon, then the sun comes out. ".repeat(14)
        claude(AgentState(last = Emotions.reply(long), lastId = "a")); wait(30); lit("reading a long answer")
        wait(20); dark("read by now")
        rule.onRoot().performTouchInput { click(center) }; settle(); wait(30); lit("a touch means still reading")
        front = false; settle(); dark("something else is on top")
        front = true; settle(); dark("coming back is no touch")

        force("_playing", Speaker.Playing("pc:claude", "talking", 0), hub.speaker); settle(); wait(120); lit("while it speaks")
        resting = true; settle(); dark("the wrist is turned away")
        resting = false; settle(); lit("it still speaks")
        force<Speaker.Playing?>("_playing", null, hub.speaker); settle(); wait(12); lit("just after the last word")
        wait(60); dark("over")
        claude(AgentState())
        claude(AgentState(last = Emotions.reply("Yes."), lastId = "b")); wait(8); dark("a short one that nobody asked for")
    }

    /** Off, there is no recorder. On, it's the last page before settings. */
    @Test fun recorderPage() {
        show(); next(); next()
        sees("Settings")
        force("_on", true, hub.recorder); settle()
        // It comes in before this page, and the page on screen stays.
        sees("Settings")
        rule.onRoot().performTouchInput { swipeRight(durationMillis = 100) }; settle()
        sees("Record"); shot("recorder")
        next(); sees("Settings")
    }

    @Test fun recorderAsksForThePlace() {
        val said = mutableListOf<Boolean>()
        rule.setContent { MaterialTheme { PlacesNotice { said += it } } }
        settle(); shot("recorder-location")
        rule.onNodeWithText("Not now").performClick(); rule.onNodeWithText("Continue").performClick(); settle()
        assertEquals(listOf(false, true), said)
    }

    private fun recordingScreens(prefix: String) {
        var marks = 0
        var stops = 0
        val pauses = mutableListOf<Boolean>()
        var now by mutableStateOf(RecordingNow(Recording("a", 0), 754_000, 0))
        var ambient by mutableStateOf(false)
        var problem by mutableStateOf<String?>(null)
        val dims = mutableListOf<Boolean>()
        rule.setContent {
            MaterialTheme { RecordingScreen(now, { 754_000 }, problem, ambient, 0, onMark = { marks++ }, onPause = { pauses += it; now = now.copy(paused = it) }, onStop = { stops++ }, onDim = { dims += it }) }
        }
        fun touch(y: Float) { rule.onRoot().performTouchInput { click(Offset(centerX, height * y)) }; settle() }
        fun tap(text: String) { rule.onNodeWithText(text).performClick(); settle() }
        settle(); sees("12:34"); shot("${prefix}recording")
        touch(0.25f); assertEquals("only the button marks", 0, marks)
        tap("Highlight"); assertEquals(1, marks)
        now = now.copy(recording = Recording("a", 0, marks = listOf(1_000, 2_000))); settle(); sees("Highlight · 2")
        tap("Pause"); sees("Paused"); shot("${prefix}recording-paused")
        tap("Resume"); assertEquals(listOf(true, false), pauses)
        tap("Stop"); sees("Stop recording?"); shot("${prefix}recording-stop"); assertEquals(0, stops)
        tap("Cancel"); sees("Highlight · 2")
        problem = "Can't hear. Is the microphone off?"; settle(); shot("${prefix}recording-deaf"); problem = null

        rule.mainClock.advanceTimeBy(9_000); settle()
        assertEquals(true, dims.last()); sees("Tap for buttons"); shot("${prefix}recording-dim")
        touch(0.6f) // right where the button was
        assertEquals("the first touch only wakes", 1, marks); assertEquals(false, dims.last())
        tap("Highlight · 2"); assertEquals(2, marks)

        ambient = true; settle(); sees("12 min"); shot("${prefix}recording-always-on")
        touch(0.6f); assertEquals(2, marks)
        ambient = false; rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame()
        rule.onRoot().performTouchInput { click(Offset(centerX, height * 0.6f)) }
        assertEquals("the touch that woke it may come late", 2, marks)
        rule.mainClock.advanceTimeBy(1_000); settle()
        tap("Stop"); tap("Stop"); assertEquals(1, stops)
    }

    @Test fun recording() = recordingScreens("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun recordingOnSmallWatch() = recordingScreens("small-")

    /** Logo, then your words, then the answer, then the logo again. */
    private fun conversation(prefix: String) {
        show(); sees("Hold to talk to Claude"); shot("${prefix}1-logo")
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

    /** Galaxy Watch 8 Classic, 46 mm: 438 px. */
    @Config(qualifiers = "w219dp-h219dp-small-notlong-round-watch-xhdpi")
    @Test fun talkOnClassic() {
        conversation("classic-")
        drag(0.15f, 0.7f, -0.2f); settle(); shot("classic-5-volume"); touch { up() }
    }

    /** The rings around the big logo stay clear of the line below it. */
    @Test fun logoStates() {
        show()
        claude(AgentState(status = "Thinking…", thinking = true)); sees("Thinking…"); shot("15-logo-thinking")
        claude(AgentState(status = "searching the web", thinking = true, asked = SystemClock.elapsedRealtime() - 83_000))
        rule.onNodeWithText("Searching the web 1:2", substring = true).assertIsDisplayed(); shot("15-logo-long-wait")
        claude(AgentState()); listening = true; settle(); sees("Let go to send"); shot("16-logo-listening")
    }

    private fun asks(a: Approval) { force("_approvals", ApprovalsStateBody("a_1", "on", items = listOf(a))); settle() }

    private fun email(text: String, vararg to: String = arrayOf("sam@example.com"), count: Int = to.size, canAllow: Boolean = true) =
        Approval("1", text, "openclaw:mail", "Mail", "Send an email", "Email about Saturday's drive", to.toList(), count, text, System.currentTimeMillis() + 290_000, canAllow, "open")

    private fun command(text: String, about: String) =
        Approval("2", text, "claude-code", "Claude", "Run a command", about, text = text, expiresAt = System.currentTimeMillis() + 290_000, canAllow = true, state = "open")

    /** Both answers are whole and on the round part of the screen, without a swipe. */
    private fun answersInReach() {
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val r = root.width / 2
        for (word in listOf("Deny", "Allow")) {
            val b = rule.onNodeWithText(word).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            // the corners are round, so the middle of each side counts
            for ((x, y) in listOf(b.left to b.center.y, b.right to b.center.y, b.center.x to b.top, b.center.x to b.bottom)) {
                assertTrue("$word reaches past the edge", kotlin.math.hypot(x - root.center.x, y - root.center.y) <= r)
            }
        }
    }

    private fun approvals(size: String) {
        show()
        val long = (1..40).joinToString("\n") { "Line $it of the email Mail wants to send." }
        asks(command("dir", "List files")); answersInReach(); sees("Run a command"); shot("approval1-command$size")
        rule.onNodeWithText("Read all", substring = true).assertDoesNotExist()
        asks(command("Get-ChildItem -Path C:\\Users\\me\\Documents -Recurse -Filter *.pdf | Where-Object { \$_.LastWriteTime -gt (Get-Date).AddDays(-30) } | Copy-Item -Destination D:\\Backup", "Copy last month's PDFs to the backup drive"))
        answersInReach(); shot("approval2-long-command$size")
        asks(email("Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map.")); answersInReach(); shot("approval3-email$size")
        asks(email(long, "a.very.long.name.indeed@example.com", "sam@example.com", count = 12)); answersInReach(); shot("approval4-long-email$size")
        rule.onNodeWithText("and 11 more", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Read all", substring = true).performClick(); settle()
        answersInReach(); shot("approval5-read-all$size")
        repeat(12) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.55f, endY = height * 0.05f) }; settle() }
        answersInReach(); shot("approval6-read-all-end$size")
    }

    /** Who, what and both answers are on one screen. All of a long one is a tap away. */
    @Test fun approve() {
        approvals("")
        rule.onNodeWithText("Back").performClick(); settle(); sees("Later")
        asks(email("Hi Sam"))
        rule.onNodeWithContentDescription("Mail needs your OK", substring = true).performClick(); settle()
        rule.onNodeWithContentDescription("Open on phone").performClick(); settle()
        assertEquals("1", hub.opener.state.value?.request?.ask)
        hub.opener.close(); settle()
        rule.onNodeWithText("Back").performClick(); settle()
        asks(email("Hi all", canAllow = false)); sees("Deny"); rule.onNodeWithText("Allow").assertDoesNotExist(); shot("approval7-deny-only")
        rule.onNodeWithText("Later").performClick(); settle()
        rule.onNodeWithText("Deny").assertDoesNotExist(); sees("Hold to talk to Claude")
        force("_approvals", ApprovalsStateBody("none", "unavailable"))
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun approveOnSmallWatch() = approvals("-small").also { force("_approvals", ApprovalsStateBody("none", "unavailable")) }

    /** None of these covers another, and all of them are on the round part of the screen. [words] by how they start, [buttons] with all that can be pressed. */
    private fun apart(vararg words: String, buttons: List<String> = emptyList()) {
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        // A page that can be tapped counts as one piece with its words, so those are looked up by themselves.
        fun begins(w: String) = SemanticsMatcher("begins with $w") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith(w) } == true }
        val all = words.map { it to rule.onNode(begins(it), useUnmergedTree = true) }.plus(buttons.map { it to rule.onNodeWithText(it) })
            .map { (w, node) -> w to node.assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        for ((w, b) in all) {
            for ((x, y) in listOf(b.left to b.center.y, b.right to b.center.y, b.center.x to b.top, b.center.x to b.bottom)) {
                assertTrue("$w reaches past the edge", kotlin.math.hypot(x - root.center.x, y - root.center.y) <= root.width / 2 + 1)
            }
            for ((other, o) in all) assertTrue("$w covers $other: $b $o", w == other || !b.deflate(1f).overlaps(o))
        }
    }

    private fun bigEnough(vararg words: String) {
        val dp = app.resources.displayMetrics.density
        for (w in words) {
            val b = rule.onNodeWithText(w).fetchSemanticsNode().boundsInRoot
            assertTrue("$w is too small for a finger: $b", b.width >= 48 * dp - 1 && b.height >= 48 * dp - 1)
        }
    }

    /** Google Play looks at this: the largest letters on the smallest round watch. */
    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun largestLettersOnSmallWatch() {
        letters = 1.24f
        show()
        asks(command("dir", "List files")); answersInReach(); apart("Run a command", "dir", buttons = listOf("Deny", "Allow", "Later")); bigEnough("Deny", "Allow", "Later"); shot("large-approval")
        asks(email("Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map."))
        answersInReach(); apart("Send an email", "Read all", buttons = listOf("Deny", "Allow", "Later")); shot("large-approval-email")
        rule.onNodeWithText("Read all").performClick(); settle()
        answersInReach(); bigEnough("Deny", "Allow", "Back"); shot("large-approval-read")
        force("_approvals", ApprovalsStateBody("none", "unavailable")); settle()

        val now = SystemClock.elapsedRealtime()
        force("_ringing", WatchHub.Call("pc:claude", "Claude", "claude", "The server is down and two backups failed", now + 60_000)); settle()
        apart("Claude", "The server is down", buttons = listOf("Later", "Answer")); bigEnough("Answer", "Later"); shot("large-call")
        rule.onNodeWithText("Later").performClick(); settle()

        claude(AgentState(last = dev.opencoms.protocol.Problems.of("copilot", "Copilot", "Error: Access denied by policy settings").reply(), mood = "sad"))
        apart("GitHub is blocking", "Fix on phone"); shot("large-error")
        claude(AgentState())
        claude(AgentState(last = r)); apart(r.text); shot("large-reply")
        claude(AgentState())
        claude(AgentState(last = Emotions.reply("It rains until noon, then the sun comes out. ".repeat(8)))); shot("large-reply-long")
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.3f) }; rule.mainClock.advanceTimeBy(100); shot("large-reply-scrolled")
    }

    private fun setup(prefix: String) {
        force("_contacts", listOf(Contact.NOBODY))
        force("_link", PhoneLink.UNKNOWN, hub.finder)
        assertFalse(hub.hasAgent)
        show(); sees("Looking for your phone…"); rule.onNodeWithText("Hold to talk", substring = true).assertDoesNotExist()
        force("_link", PhoneLink.NONE, hub.finder); settle()
        apart("OpenComs needs the app", buttons = listOf("Get the app")); bigEnough("Get the app"); shot("${prefix}setup-no-app")
        force("_link", PhoneLink.UNKNOWN, hub.finder); settle(); sees("Get the app")
        rule.onNodeWithText("Get the app").performClick(); settle()
        assertEquals(PhoneOpener.GET_APP, hub.opener.state.value?.request?.url)
        hub.opener.close()
        force("_link", PhoneLink.CONNECTED, hub.finder); settle()
        apart("Add an agent", buttons = listOf("Open app")); bigEnough("Open app"); shot("${prefix}setup-no-agent")
        rule.onNodeWithText("Open app").performClick(); settle()
        assertEquals(Contact.NOBODY.id, hub.opener.state.value?.request?.chat)
        hub.opener.close()
        force("_contacts", listOf(Contact("pc:claude", "Claude", "claude"))); settle(); sees("Hold to talk to Claude")
    }

    /** Nobody to talk to: the watch says what is missing, and makes nothing up. */
    @Test fun withoutAnAgent() = setup("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun withoutAnAgentOnSmallWatch() {
        letters = 1.24f
        setup("large-")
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

    @Test fun formattedReply() {
        show()
        val md = "## Two good ones\n- **Pixel Buds** last longer\n- Galaxy Buds fit better\n\n| Model | Price |\n|---|---|\n| Pixel Buds | $229 |\n| Galaxy Buds | $249 |"
        val body = MsgAgentBody(md, listOf(Segment("Two good ones.")), listOf(Attachment("file", id = ID, name = "compare.md", size = 900)), "Two good ones.")
        claude(AgentState(last = body)); sees("Two good ones."); shot("8-formatted-short")
        more(); sees("Two good ones"); shot("8-formatted")
        repeat(3) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.1f, durationMillis = 100) }; settle() }
        sees("compare.md"); assertEquals(emptyList<String>(), events); shot("9-table-and-file")
        rule.onNodeWithText("Open on phone", useUnmergedTree = true).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        assertEquals("a finger on a button isn't talking", emptyList<String>(), events)
        touch { up() }; settle()
        assertEquals("pc:claude", hub.opener.state.value?.request?.chat)
        hub.opener.close()
    }

    private fun onPhone(phase: OnPhone.Phase, app: String? = null, request: OpenRequest = OpenRequest("1", chat = "pc:claude")) {
        force<OnPhone?>("_state", OnPhone(request, phase, app), hub.opener); settle()
    }

    @Test fun opensOnPhone() {
        show()
        claude(AgentState(last = r)); shot("19-reply-phone-button")
        rule.onNodeWithContentDescription("Open on phone").performClick(); settle()
        assertEquals("pc:claude", hub.opener.state.value?.request?.chat); assertEquals(emptyList<String>(), events)
        onPhone(OnPhone.Phase.OPENING); sees("Opening…")
        onPhone(OnPhone.Phase.LOCKED, "Claude"); sees("Unlock your phone"); shot("20-phone-locked")
        onPhone(OnPhone.Phase.OPEN, "Claude"); sees("On your phone"); shot("21-on-phone")
        rule.onNodeWithText("Claude app").performClick(); settle()
        assertEquals(true, hub.opener.state.value?.request?.app)
        onPhone(OnPhone.Phase.SILENT); sees("Your phone didn't answer"); shot("22-phone-silent")
        rule.mainClock.advanceTimeBy(5_000); settle()
        rule.onNodeWithText("Your phone didn't answer").assertDoesNotExist(); page("Claude")
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun opensOnPhoneFromSmallWatch() {
        show(); onPhone(OnPhone.Phase.LOCKED, "ChatGPT", OpenRequest("1", chat = "pc:chatgpt")); sees("Unlock your phone"); sees("ChatGPT app"); shot("small-20-phone-locked")
        hub.opener.close()
    }

    private fun more() { rule.onNodeWithText("More").performClick(); settle() }

    private val long = "The dentist moved you to 3. That clashes with your call with Sam. Want me to move the call to 4? " +
        "The dentist's office wrote at 9 this morning. Their other free times are Monday at 10 and Tuesday at 2. " +
        "Sam's calendar is open from 4 to 6 today, and all of tomorrow morning."

    /** Only the first sentences are shown and spoken. The rest is behind "More", and then the logo returns. */
    @Test fun longAnswerStartsShort() {
        show()
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply(long), from = Senders.PHONE, agent = "pc:claude")); settle()
        val short = "The dentist moved you to 3. That clashes with your call with Sam. Want me to move the call to 4?"
        assertEquals(3, hub.states.value["pc:claude"]!!.last!!.segments.size)
        sees(short); shot("15-short")
        // the button takes the touch: no talking, however long it's held
        touch { down(Offset(width * 0.4f, height * 0.85f)) }
        rule.mainClock.advanceTimeBy(400); touch { up() }; settle()
        assertEquals(emptyList<String>(), events)
        sees(long); rule.onNodeWithText("More").assertDoesNotExist(); shot("16-more")
        // holding anywhere else still talks
        touch { down(center) }; rule.mainClock.advanceTimeBy(400); touch { up() }; settle()
        assertEquals(listOf("start pc:claude", "end pc:claude"), events)
        rule.mainClock.advanceTimeBy(90_000); settle()
        rule.onNodeWithText(long).assertDoesNotExist()
        // next time it starts short again
        touch { down(center); up() }; settle(); sees(short)
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun shortAnswerOnSmallWatch() {
        show(); claude(AgentState(last = Emotions.reply(long).short())); sees("More"); shot("small-15-short")
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun bothButtonsFitASmallWatch() {
        val pressed = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                TalkPage(
                    Contact("pc:claude", "Claude", "claude"), AgentState(last = Emotions.reply(long).short()), "idle", Speaker.Playing("pc:claude", "talking", 0),
                    false, null, 0f, false, emptyList(), { events += "start" }, { events += "end" }, { events += "tap" }, onPhone = { pressed += "phone" },
                )
            }
        }
        settle(); sees("More"); shot("small-17-both")
        rule.onNodeWithContentDescription("Open on phone").performClick(); settle()
        assertEquals(listOf("phone"), pressed); assertEquals(emptyList<String>(), events)
        more()
        // still there at the end of the whole answer
        repeat(2) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.1f, durationMillis = 100) }; settle() }
        rule.onNodeWithContentDescription("Open on phone").assertIsDisplayed()
    }

    private fun call(prefix: String) {
        show(); claude(AgentState(last = r))
        val now = android.os.SystemClock.elapsedRealtime()
        force("_ringing", WatchHub.Call("pc:claude", "Claude", "claude", "The server is down and two backups failed", now + 60_000)); settle()
        sees("Claude"); sees("Answer"); sees("Later"); shot("${prefix}30-call")
        rule.onNodeWithText("Answer").performClick(); settle()
        rule.onNodeWithText("Later").assertDoesNotExist()
        assertEquals(null, hub.ringing.value)
    }

    private fun takeOver(prefix: String) {
        var done = ""
        rule.setContent {
            MaterialTheme { TakeOver(dev.opencoms.protocol.Brands.of("claude"), "Claude", "The report is ready. Two numbers look wrong, do you want to see them before I send it to Sam?", "Open", { done = "open" }, { done = "later" }) }
        }
        settle(); sees("Claude"); sees("Later"); shot("${prefix}31-message")
        rule.onNodeWithText("Open").performClick(); settle()
        assertEquals("open", done)
    }

    /** With the app closed a message has the whole screen, too. */
    @Test fun messageTakesOver() = takeOver("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun messageTakesOverSmallWatch() = takeOver("small-")

    /** With the app open a call takes the whole screen. */
    @Test fun ringing() = call("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun ringingOnSmallWatch() = call("small-")

    /** From outside this chat: what you say goes to the computer's agent, unless you tap Reply first. */
    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun replyToAMessageFromOutside() {
        var replying by androidx.compose.runtime.mutableStateOf(false)
        val body = Emotions.reply("Two of your meetings on Friday clash. Shall I move one?").copy(via = "outside this chat")
        rule.setContent {
            MaterialTheme {
                TalkPage(
                    Contact("pc:claude", "Claude", "claude"), AgentState(last = body), "idle", Speaker.Playing("pc:claude", "talking", 0),
                    false, null, 0f, false, emptyList(), {}, {}, {}, onPhone = {}, replying = replying, onReply = { replying = !replying },
                )
            }
        }
        settle(); sees("Outside this chat"); shot("small-28-outside")
        rule.onNodeWithText("Reply").performClick(); settle(); sees("Hold to reply"); shot("small-29-replying")
        rule.onNodeWithContentDescription("Don't reply to it").performClick(); settle(); sees("Reply")
    }

    /** The message comes first and its picture right after. */
    @Test fun pictureReply() {
        show()
        val b = Bitmap.createBitmap(450, 360, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFFE58F65.toInt())
        p.color = 0xFFFFE0A3.toInt(); c.drawCircle(300f, 160f, 44f, p)
        p.color = 0xFF2B4441.toInt(); c.drawCircle(120f, 470f, 260f, p)
        val jpg = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val body = MsgAgentBody("", emptyList(), listOf(Attachment("image", id = ID, name = "a.jpg", size = 5000)), "Sent a picture")
        claude(AgentState(last = body)); sees("Sent a picture")
        hub.onEnvelope(Envelope.make(Types.FILE_PART, FilePartBody(ID, 0, 1, java.util.Base64.getEncoder().encodeToString(jpg)), from = Senders.PHONE))
        settle(); rule.onNodeWithContentDescription("Picture 1").assertIsDisplayed(); shot("10-picture")
        rule.mainClock.advanceTimeBy(60_000); settle()
        rule.onNodeWithContentDescription("Picture 1").assertDoesNotExist()
        // a tap brings it back, though there is nothing to play
        rule.onRoot().performTouchInput { down(center); up() }; settle()
        rule.onNodeWithContentDescription("Picture 1").assertIsDisplayed()
    }

    private fun photo(w: Int, h: Int): String {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFF6FA8DC.toInt())
        p.color = 0xFFFFE0A3.toInt(); c.drawCircle(w * 0.8f, h * 0.3f, h * 0.12f, p)
        p.color = 0xFF2B4441.toInt(); c.drawCircle(w * 0.3f, h * 1.2f, h * 0.7f, p)
        val out = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        return java.util.Base64.getEncoder().encodeToString(out)
    }

    /** A short video plays here after a tap. One that the phone has no copy of offers the phone. */
    @Test fun videoReply() {
        hub.getFilm = { _, _ -> throw PhoneAway() }
        show()
        val body = MsgAgentBody("The door just now.", listOf(Segment("The door just now.")), listOf(Attachment("video", id = ID, name = "door.mp4", size = 5000)), "The door just now.")
        claude(AgentState(last = body)); more(); sees("door.mp4")
        hub.onEnvelope(Envelope.make(Types.FILE_PART, FilePartBody(ID, 0, 1, photo(450, 253)), from = Senders.PHONE))
        settle(); rule.onNodeWithContentDescription("Play video").assertIsDisplayed(); shot("28-video")
        rule.onNodeWithText("door.mp4").assertDoesNotExist()
        touch { down(center); up() }; settle(); sees("Can't play here")
        // the answer underneath has one too
        rule.onAllNodesWithContentDescription("Open on phone").onLast().assertIsDisplayed(); shot("29-video-phone")
        touch { down(center); up() }; settle()
        rule.onNodeWithText("Can't play here").assertDoesNotExist(); rule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        assertEquals(emptyList<String>(), events)
    }

    /** Getting it can take a while, so the answer stays up as long as it does and while it plays. */
    @Test fun videoWhileItComes() {
        val onPart = mutableListOf<(Float) -> Unit>()
        val still = photo(450, 253).let { java.util.Base64.getDecoder().decode(it) }.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.asImageBitmap()
        rule.setContent {
            MaterialTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalGetFilm provides { _, part -> onPart += part; kotlinx.coroutines.awaitCancellation() }) {
                    TalkPage(
                        Contact("pc:claude", "Claude", "claude"), AgentState(last = Emotions.reply("Here it is.")), "idle", null,
                        false, null, 0f, false, listOf(Shown(still, ID)), {}, {}, {},
                    )
                }
            }
        }
        // the first tap brings the answer back, the second plays
        settle(); touch { down(center); up() }; settle(); touch { down(center); up() }; settle()
        rule.onNodeWithContentDescription("Getting the video").assertIsDisplayed()
        onPart.single()(0.6f); settle(); shot("30-video-coming")
        rule.mainClock.advanceTimeBy(200_000); settle()
        rule.onNodeWithContentDescription("Getting the video").assertIsDisplayed()
        touch { down(center); up() }; settle()
        rule.onNodeWithContentDescription("Getting the video").assertDoesNotExist()
    }

    /** The dial scrolls an open answer and zooms a picture; the agent stays the same. */
    @Test fun picturesComeCloser() {
        show()
        val ids = listOf(ID, ID.dropLast(1) + "1")
        claude(AgentState(last = MsgAgentBody("Two from the garden.", listOf(Segment("Two from the garden.")), ids.map { Attachment("image", id = it, name = "a.jpg", size = 5000) }, "Two from the garden.")))
        ids.forEachIndexed { i, id -> hub.onEnvelope(Envelope.make(Types.FILE_PART, FilePartBody(id, 0, 1, photo(450, if (i == 0) 338 else 450)), from = Senders.PHONE)) }
        settle(); rule.onNodeWithContentDescription("Picture 1").assertIsDisplayed()
        touch { down(center); up() }; settle()
        rule.onNodeWithContentDescription("Picture, larger").assertIsDisplayed(); shot("17-picture-whole")
        turn(4); settle(); shot("18-picture-zoomed")
        page("Claude"); assertEquals(5, loud)
        touch { down(center); up() }; settle()
        rule.onNodeWithContentDescription("Picture, larger").assertDoesNotExist()
        turn(8); settle()
        rule.onNodeWithContentDescription("Picture 2").assertIsDisplayed(); page("Claude")
        assertEquals(emptyList<String>(), events)
    }

    @Test fun linksAndNumbers() {
        show()
        val md = "Sales are up.\n\n| Day | Sales |\n|---|---|\n| Monday | \$420 |\n| Tuesday | \$630 |\n| Wednesday | \$1,002 |\n\n[How we counted](https://www.example.com/a/b?c=1)"
        claude(AgentState(last = MsgAgentBody(md, listOf(Segment("Sales are up.")), null, "Sales are up.")))
        more(); sees("Wednesday"); shot("23-numbers")
        turn(10); settle(); page("Claude"); shot("24-link")
        rule.onNodeWithContentDescription("How we counted. example.com. Open on phone").assertIsDisplayed().performClick(); settle()
        assertEquals("https://www.example.com/a/b?c=1", hub.opener.state.value?.request?.url)
        hub.opener.close(); settle()
        // a tap goes back to the short answer
        touch { down(Offset(width * 0.5f, height * 0.1f)); up() }; settle()
        sees("More"); assertEquals(emptyList<String>(), events)
    }

    private val which = MsgAgentBody("The dentist has 3:00 or 4:30 on Friday. Which one?\n\n[3:00](reply:) [4:30](reply:)", listOf(Segment("The dentist has 3:00 or 4:30 on Friday."), Segment("Which one?")), null, "Which one?")

    @Test fun choicesUnderAnAnswer() {
        show(); claude(AgentState(last = which)); sees("3:00"); sees("4:30"); shot("25-choices")
        rule.onNodeWithText("More").assertDoesNotExist()
        rule.onNodeWithText("4:30").performClick(); settle()
        assertEquals("“4:30”", hub.states.value["pc:claude"]!!.status); assertEquals(emptyList<String>(), events)
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun choicesOnSmallWatch() { show(); claude(AgentState(last = which)); sees("3:00"); sees("4:30"); shot("small-25-choices") }

    @Test fun buttonsOpenApps() {
        show()
        val md = "Here is all you need.\n\n[Pasta](timer:600)\n[Corner Bakery](geo:0,0?q=Corner%20Bakery%2C%20Main%20St)\n[Dr. Lee](tel:+15550100)"
        claude(AgentState(last = MsgAgentBody(md, listOf(Segment("Here is all you need.")), null, "Here is all you need.")))
        more(); shot("26-buttons")
        rule.onNodeWithContentDescription("Pasta. 10 min. Start timer").performClick(); settle()
        val timer = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        assertEquals("android.intent.action.SET_TIMER", timer.action); assertEquals(600, timer.getIntExtra("android.intent.extra.alarm.LENGTH", 0))
        turn(6); settle(); sees("+15550100"); shot("27-buttons-end")
        rule.onNodeWithContentDescription("Dr. Lee. +15550100. Call").performClick(); settle()
        assertEquals("tel:+15550100", org.robolectric.Shadows.shadowOf(app).nextStartedActivity.dataString)
        assertEquals(emptyList<String>(), events)
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun linkAloneOnSmallWatch() {
        show()
        claude(AgentState(last = MsgAgentBody("[Best budget earbuds of the year](https://www.rtings.com/a)", listOf(Segment("Best budget earbuds of the year")), null, "x")))
        more(); shot("small-24-link")
    }

    private val ID = "01JFAAAAAAAAAAAAAAAAAAAAG0"

    @Test fun problem() {
        show()
        claude(AgentState(status = "Can't reach your phone. Is Bluetooth on?", mood = "sad"))
        sees("Can't reach your phone. Is Bluetooth on?"); shot("5-problem")
    }

    @Test fun saysWhenItUsesItsOwnVoice() {
        show()
        claude(AgentState(last = r))
        force("_playing", Speaker.Playing("pc:claude", "happy", 0), hub.speaker)
        force<String?>("_fallback", "ElevenLabs: your computer isn't connected.", hub.speaker)
        settle(); sees("Watch's own voice"); shot("8-own-voice")
        force<Speaker.Playing?>("_playing", null, hub.speaker)
        next(); next(); shot("9-own-voice-reason")
        sees("Using the watch's voice: ElevenLabs: your computer isn't connected.")
        force<String?>("_fallback", null, hub.speaker)
    }

    @Test fun settingsIsLast() {
        show(); next(); shot("6-next-ai"); next(); shot("7-settings")
        // the only page with the version
        sees("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}"); sees("Connected")
        force("_link", PhoneLink.NONE, hub.finder); settle(); sees("Not connected"); shot("7-settings-no-phone")
        force("_link", PhoneLink.UNKNOWN, hub.finder); settle(); shot("7-settings-looking")
        rule.onNodeWithContentDescription("Looking for the phone").assertIsDisplayed()
    }

    @Test fun updatesFromTheSettingsPage() {
        val file = AppFile("https://example.invalid/app.apk", "a".repeat(64), 1)
        force<AppRelease?>("_release", AppRelease("9.9.9", Int.MAX_VALUE, file, file), hub.updates)
        try {
            show(); next(); assertFalse("settings" in events); next(); assertTrue("settings" in events); sees("Update to 9.9.9"); shot("40-update")
            force<UpdateStep>("_step", UpdateStep.Downloading(0.42f), hub.updates); settle(); sees("Downloading 42%"); shot("41-updating")
            force<UpdateStep>("_step", UpdateStep.Failed("A computer has to allow this once. See the install guide."), hub.updates); settle()
            sees("Update to 9.9.9"); shot("42-update-problem")
        } finally {
            force<AppRelease?>("_release", null, hub.updates)
            force<UpdateStep>("_step", UpdateStep.Idle, hub.updates)
        }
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

    private fun touch(f: TouchInjectionScope.() -> Unit) = rule.onRoot().performTouchInput(f)
    private fun page(name: String) = rule.onNodeWithContentDescription("$name. Press and hold to talk").assertIsDisplayed()

    /** From (x, y) by dy, all parts of the screen, without letting go. */
    private fun drag(x: Float, y: Float, dy: Float) = touch {
        down(Offset(width * x, height * y))
        repeat(10) { moveBy(Offset(0f, height * dy / 10), delayMillis = 10) }
    }

    @Test fun leftSideIsVolume() {
        show()
        drag(0.15f, 0.7f, -0.4f); settle()
        assertTrue("louder than 5: $loud", loud > 5); shot("11-volume")
        val high = loud
        touch { repeat(10) { moveBy(Offset(0f, height * 0.05f), delayMillis = 10) }; up() }; settle()
        assertTrue("quieter than $high: $loud", loud < high)
        rule.mainClock.advanceTimeBy(2_000); settle()
        rule.onNodeWithContentDescription("Volume", substring = true).assertDoesNotExist()
        page("Claude"); assertEquals(emptyList<String>(), events)
    }

    @Test fun rightSideIsTheAi() {
        show()
        drag(0.85f, 0.4f, 0.25f); touch { up() }; settle(); page("ChatGPT")
        drag(0.85f, 0.6f, -0.25f); touch { up() }; settle(); page("Claude")
        assertEquals(5, loud); assertEquals(emptyList<String>(), events)
    }

    @Test fun middleDoesNeither() {
        show()
        drag(0.5f, 0.7f, -0.4f); touch { up() }; settle(); page("Claude")
        assertEquals(5, loud); assertEquals(emptyList<String>(), events)
    }

    /** A finger that sets off slowly is still a drag, and one that holds first is talking. */
    @Test fun slowDragIsNotTalking() {
        show()
        touch { down(Offset(width * 0.15f, height * 0.7f)); moveBy(Offset(0f, -viewConfiguration.touchSlop / 2)) }
        rule.mainClock.advanceTimeBy(100)
        assertEquals("before the hold", emptyList<String>(), events)
        rule.mainClock.advanceTimeBy(150)
        assertEquals("after the hold time", emptyList<String>(), events)
        touch { repeat(10) { moveBy(Offset(0f, -height * 0.04f)) } }
        assertEquals("while dragging", emptyList<String>(), events)
        touch { up() }; settle()
        assertEquals("after letting go", emptyList<String>(), events)
        assertTrue("louder than 5: $loud", loud > 5)
        val before = loud
        touch { down(Offset(width * 0.15f, height * 0.7f)) }
        rule.mainClock.advanceTimeBy(400)
        touch { repeat(10) { moveBy(Offset(0f, height * 0.04f)) }; up() }; settle()
        assertEquals(before, loud); assertEquals(listOf("start pc:claude", "end pc:claude"), events)
    }

    /** On a long answer the right side still scrolls the text, and the left side is still the volume. */
    @Test fun longReplyScrolls() {
        show()
        claude(AgentState(last = MsgAgentBody((1..12).joinToString("\n") { "- Point number $it" }, listOf(Segment("Points.")), emptyList(), "Points")))
        more()
        repeat(6) { drag(0.85f, 0.7f, -0.5f); touch { up() }; settle() }
        page("Claude"); sees("Point number 12"); assertEquals(5, loud)
        drag(0.85f, 0.3f, 0.4f); touch { up() }; settle(); page("Claude")
        drag(0.15f, 0.7f, -0.4f); touch { up() }; settle()
        assertTrue(loud > 5); page("Claude")
    }

    @Test fun sideButtons() {
        show()
        turns.tryEmit(1); settle(); page("ChatGPT")
        turns.tryEmit(-1); settle(); page("Claude")
        byButton = true; listening = true; settle(); sees("Press again to send"); shot("17-talking-by-button")
        touch { down(center); up() }; settle()
        assertEquals("a tap sends too", listOf("end pc:claude"), events)
    }

    @Test fun hintShowsOnce() {
        hintSeen(false)
        show(); hint().assertIsDisplayed(); shot("12-hint")
        SystemClock.sleep(HintMemory.READ_MS + 100)
        touch { down(center); up() }; settle()
        hint().assertDoesNotExist()
        assertFalse(HintMemory(app).needed)
    }

    @Test fun hintComesBackWhenTouchedTooSoon() {
        hintSeen(false)
        show()
        touch { down(center); up() }; settle()
        hint().assertDoesNotExist()
        assertTrue(HintMemory(app).needed)
    }

    private fun hint() = rule.onNodeWithContentDescription("Drag along the left edge", substring = true)

    /** From one angle to another along the rim. 0 = right, 90 = bottom, 180 = left. */
    private fun rim(from: Int, to: Int) = touch {
        fun at(a: Double) = Offset((centerX + 0.46 * width * cos(Math.toRadians(a))).toFloat(), (centerY + 0.46 * height * sin(Math.toRadians(a))).toFloat())
        down(at(from.toDouble()))
        for (i in 1..12) moveTo(at(from + (to - from) * i / 12.0), delayMillis = 10)
        up()
    }

    @Test fun aroundTheRim() {
        show()
        rim(140, 230); settle()
        assertTrue("louder than 5: $loud", loud > 5)
        val high = loud
        // starts where the rim runs more sideways than down
        rim(230, 150); settle()
        assertTrue("quieter than $high: $loud", loud < high); page("Claude")
        val now = loud
        // clockwise is the next one, as on the left it is louder
        rim(-20, 20); settle(); page("ChatGPT")
        rim(20, -20); settle(); page("Claude")
        assertEquals(now, loud); assertEquals(emptyList<String>(), events)
    }

    @OptIn(ExperimentalTestApi::class)
    private fun turn(clicks: Int) = rule.onRoot().performRotaryScrollInput { repeat(abs(clicks)) { rotateToScrollVertically(if (clicks > 0) 60f else -60f) } }

    /** Samsung's touch bezel cancels the touch and turns the dial instead: same result as dragging. */
    @Test fun touchBezelDoesWhatItsSideDoes() {
        show()
        touch { down(Offset(width * 0.05f, height * 0.6f)); cancel() }
        turn(3); settle(); assertEquals(8, loud); page("Claude"); shot("13-bezel-volume")
        SystemClock.sleep(1_000)
        // down along the right edge is clockwise, like the dial
        touch { down(Offset(width * 0.95f, height * 0.6f)); cancel() }
        turn(1); settle(); page("ChatGPT"); assertEquals(8, loud)
        // a real dial, no finger on the screen
        SystemClock.sleep(1_000)
        turn(-1); settle(); page("Claude"); assertEquals(8, loud)
        assertEquals(emptyList<String>(), events)
    }

    private val many = listOf("claude" to "Claude", "chatgpt" to "ChatGPT", "codex" to "Codex", "gemini" to "Gemini", "grok" to "Grok", "hermes" to "Hermes",
        "openclaw" to "OpenClaw", "openrouter" to "OpenRouter", "copilot" to "Copilot", "microsoft365" to "Microsoft 365", "computer" to "My computer")

    private fun showMany() { force("_contacts", many.map { (kind, name) -> Contact("pc:$kind", name, kind) }); show() }

    /** Clicks that come faster than the pages move all count, and no page is jumped over. */
    @Test fun fastDialShowsEveryPageAndLandsRight() {
        showMany()
        turn(8)
        val seen = linkedSetOf<String>()
        repeat(100) { frame ->
            rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
            for ((_, name) in many) if (rule.onAllNodesWithText("Hold to talk to $name").fetchSemanticsNodes().any { it.boundsInRoot.width > 0 }) seen += name
            if (frame == 12) shot("18-turning")
        }
        assertEquals(many.take(9).map { it.second }, seen.toList())
        page("Copilot"); shot("18-turned"); assertEquals("pc:copilot", hub.shown)
        assertEquals(emptyList<String>(), events)
    }

    @Test fun dialChangesItsMindHalfway() {
        showMany()
        turn(5); rule.mainClock.advanceTimeBy(60); turn(4); rule.mainClock.advanceTimeBy(100); turn(-6); settle(); settle(); page("Gemini")
        turn(-20); settle(); settle(); page("Claude")
        assertEquals("settings only opens where the dial stops", emptyList<String>(), events)
        turn(40); settle(); settle(); assertEquals(listOf("settings"), events)
        // straight on after a turn: holding talks to the one on screen
        turn(-1); settle(); touch { down(center) }; rule.mainClock.advanceTimeBy(400); touch { up() }; settle()
        assertEquals(listOf("settings", "start pc:computer", "end pc:computer"), events)
    }

    @Test fun dialSteps() {
        val clicks = DialSteps(128f)
        assertEquals(listOf(1, 3, -2, 1), listOf(128f, 384f, -256f, 120f).map(clicks::add))
        val crown = DialSteps(128f)
        assertEquals(listOf(0, 0, 1, 0, 0, -1), listOf(20f, 20f, 20f, -20f, -20f, -20f).map(crown::add))
    }

    @Config(qualifiers = "w192dp-h192dp-small-notlong-notround-watch-xhdpi")
    @Test fun squareHint() { hintSeen(false); show(); hint().assertIsDisplayed(); shot("14-hint-square") }

    /** Light and dark logos, three that need a tag, one without a logo, and a long name. */
    @Test fun faces() {
        showMany()
        for ((kind, name) in many) { sees("Hold to talk to $name"); shot("face-$kind"); next() }
    }

    /** Pressing again in the middle of a conversation doesn't bring the big logo back. */
    @Test fun conversationKeepsTheLogoAway() {
        show()
        claude(AgentState(last = r)); sees(r.text)
        listening = true; settle(); sees("Let go to send"); shot("17-again")
        rule.onNodeWithText("Hold to talk to Claude").assertDoesNotExist()
        listening = false; settle()
        rule.mainClock.advanceTimeBy(20_000); settle(); sees(r.text)
        rule.mainClock.advanceTimeBy(12_000); settle(); sees("Hold to talk to Claude")
    }

    private val dinner = "Shall I book it?\n\n```screen\n# Dinner\n[Guests](number:4?min=1&max=12&unit=people)\n[At](time:19:00)\n[Table](pick:Inside | Outside)\n- [ ] High chair\n[Book it](reply:) [Not now](reply:)\n```"
    private fun built(text: String) { claude(AgentState()); claude(AgentState(last = dev.opencoms.protocol.MsgAgentBody(text, listOf(dev.opencoms.protocol.Segment(text.substringBefore("\n"))), summary = "", replyTo = "q"), lastId = "m" + text.hashCode())) }

    /** A page the agent put together: opened with a tap, filled in with the dial, and sent back as words. */
    private fun builtScreen(prefix: String) {
        show(); built(dinner); shot("${prefix}40-screen-answer")
        rule.onNodeWithText("Dinner").performClick(); settle()
        sees("Guests"); sees("4 people"); shot("${prefix}41-screen")
        rule.onNodeWithText("Guests").performClick(); settle()
        rule.onNodeWithContentDescription("More").performClick(); rule.onNodeWithContentDescription("More").performClick(); settle()
        rule.onNodeWithContentDescription("6 people").assertIsDisplayed(); shot("${prefix}42-screen-dial")
        rule.onNodeWithText("Set").performClick(); settle()
        rule.onNodeWithText("At").performClick(); settle(); shot("${prefix}43-screen-time"); rule.onNodeWithText("Set").performClick(); settle()
        rule.onNodeWithText("Table").performClick(); settle(); rule.onNodeWithContentDescription("More").performClick(); settle(); rule.onNodeWithContentDescription("Outside").assertIsDisplayed(); shot("${prefix}44-screen-pick")
        rule.onNodeWithText("Set").performClick(); settle(); sees("6 people"); shot("${prefix}45-screen-filled")
    }

    @Test fun screen() = builtScreen("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun screenOnSmallWatch() = builtScreen("small-")

    /** Every agent's screens are in its own color. */
    private fun inColor(name: String) {
        val kind = name.lowercase()
        force("_contacts", listOf(Contact("pc:$kind", name, kind))); show()
        val body = dev.opencoms.protocol.MsgAgentBody(dinner, listOf(dev.opencoms.protocol.Segment("Shall I book it?")), summary = "", replyTo = "q")
        force("_states", mapOf("pc:$kind" to AgentState())); settle(); force("_states", mapOf("pc:$kind" to AgentState(last = body, lastId = "m1"))); settle()
        shot("51-color-$kind-answer")
        rule.onNodeWithText("Dinner").performClick(); settle(); shot("51-color-$kind-screen")
        rule.onNodeWithText("Guests").performClick(); settle(); shot("51-color-$kind-dial")
    }
    @Test fun colorOfChatGpt() = inColor("ChatGPT")
    @Test fun colorOfGrok() = inColor("Grok")
    @Test fun colorOfGemini() = inColor("Gemini")
    @Test fun colorOfCopilot() = inColor("Copilot")
    @Test fun colorOfOpenClaw() = inColor("OpenClaw")

    /** One value and nothing else: straight to the dial. */
    @Test fun onlyADial() {
        show(); built("How warm?\n```screen\n# Heating\n[Heating](number:21?min=15&max=26&step=0.5&unit=°C)\n```")
        rule.onNodeWithText("Heating").performClick(); settle(); rule.onNodeWithContentDescription("21°C").assertIsDisplayed(); shot("46-dial")
        rule.onNodeWithContentDescription("Less").performClick(); settle(); rule.onNodeWithContentDescription("20.5°C").assertIsDisplayed()
    }

    @Test fun tickOff() {
        show(); built("Here is your list.\n```screen\n# Shopping\n- [x] Milk\n- [ ] Bread\n- [ ] Coffee beans\n[Done](reply:)\n```")
        rule.onNodeWithText("Shopping").performClick(); settle()
        rule.onNodeWithText("Bread").performClick(); settle(); shot("47-ticks")
        val fill = hub.screens.open(hub.states.value["pc:claude"]!!.lastId, hub.states.value["pc:claude"]!!.last!!.let { dev.opencoms.protocol.Screen.of(it.text.substringAfter("```screen\n").substringBefore("\n```"))!! })
        assertEquals(listOf(1, 1, 0), fill.screen.fields.map { fill[it] })
    }

    /** What an agent is doing: how far it is, and a way to end it. */
    private fun job(prefix: String) {
        show()
        val since = android.os.SystemClock.elapsedRealtime() - 95_000
        claude(AgentState(status = "Running tests", thinking = true, asked = since, stopId = "q", progress = dev.opencoms.protocol.Progress(3, 5)))
        rule.onNodeWithText("Step 4 of 5", substring = true).assertIsDisplayed(); shot("${prefix}48-job")
        rule.onNodeWithText("Stop").performClick(); settle()
        // It says so, or that the phone is out of reach, as in this test.
        assertTrue(hub.states.value["pc:claude"]!!.status.orEmpty().let { it.startsWith("Stopping") || it.startsWith("Can't reach") })
        assertEquals("nobody started to talk", emptyList<String>(), events)
        // Nothing to stop: a computer from before this, or an agent that can't.
        claude(AgentState(status = "Thinking…", thinking = true, asked = since)); rule.onNodeWithText("Stop").assertDoesNotExist()
    }

    @Test fun jobToStop() = job("")

    @Config(qualifiers = "w192dp-h192dp-small-notlong-round-watch-xhdpi")
    @Test fun jobToStopOnSmallWatch() = job("small-")

    /** A question an agent asks by itself. */
    @Test fun questionThatCanWait() {
        show(); claude(AgentState(last = Emotions.reply("Deploy the new version now?").let { it.copy(text = it.text + "\n\n[Yes](reply:) [No](reply:) [Later](reply:later)") }, lastId = "ask"))
        sees("Yes"); sees("No"); sees("Later"); shot("50-question")
    }

    @Test fun oneClickOfTheDial() {
        val at = dev.opencoms.protocol.Screen.Time("At", 0)
        assertEquals(5, turned(at, 0, 1)); assertEquals(23 * 60 + 55, turned(at, 0, -1))
        assertEquals("onto a round time first", 425, turned(at, 423, 1)); assertEquals(420, turned(at, 423, -1))
        val pick = dev.opencoms.protocol.Screen.Pick("a", listOf("x", "y"))
        assertEquals(1, turned(pick, 1, 1)); assertEquals(0, turned(pick, 0, -3))
    }
}
