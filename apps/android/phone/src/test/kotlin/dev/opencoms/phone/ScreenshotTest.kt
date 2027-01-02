package dev.opencoms.phone

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.Alerts
import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.AgentPlace
import dev.opencoms.protocol.AgentTool
import dev.opencoms.protocol.AgentTools
import dev.opencoms.protocol.AgentConnection
import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.ConnectionChange
import dev.opencoms.protocol.ToolServer
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.ModelsSetBody
import dev.opencoms.protocol.ModelsStateBody
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.ButtonSetup
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.ReachTool
import dev.opencoms.protocol.Segment
import dev.opencoms.protocol.NewChat
import dev.opencoms.protocol.NoteStateBody
import dev.opencoms.protocol.Place
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.SetupAwake
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupReach
import dev.opencoms.protocol.SetupStartup
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupUpdate
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.SignInInfo
import dev.opencoms.protocol.StatusBody
import dev.opencoms.protocol.ThreadNewResultBody
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.UsageLimit
import dev.opencoms.protocol.VendorUsage
import dev.opencoms.protocol.WatchButton
import dev.opencoms.protocol.WatchButtons
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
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

    private fun watches(vararg all: Watch) = force(hub.watches, "_all", all.toList())
    private fun watch(link: WatchLink = WatchLink.NEARBY, version: String = versionLabel, build: Int = BuildConfig.BUILD, name: String = "Galaxy Watch7") =
        Watch(name, name, link, WatchVersion.Is(AboutBody(version, build)))

    private fun paired() {
        hub.urgent.questionSeen()
        force(hub.relay, "_state", RelayState.ONLINE)
        force(hub, "_onboarded", true)
        watches(watch())
        force(hub, "_agents", listOf(
            AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription"),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
        ))
    }

    private fun show(fontScale: Float = 1f, top: TopStyle = TopStyle.MENU) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                OpenComsTheme { PhoneRoot(hub, null, top = top) {} }
            }
        }
        settle()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    /** An agent at the top of the chat that isn't chosen has no words, only its logo. */
    private fun tap(text: String) {
        val all = rule.onAllNodesWithText(text).takeIf { it.fetchSemanticsNodes().isNotEmpty() } ?: rule.onAllNodesWithContentDescription(text)
        rule.bring(all.onFirst()).performClick(); settle()
    }
    private fun openMenu(row: String) { press("Menu"); tap(row) }
    private fun press(label: String) { rule.onNodeWithContentDescription(label, substring = true).performClick(); settle() }
    /** An open menu is a window of its own, above the app's. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun menu(name: String) = captureScreenRoboImage("build/shots/$name.png")
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/$name.png")

    private fun chatting() {
        paired()
        val r = Emotions.reply("<<<happy>>> You have two things left today: a dentist visit at 3, and dinner with Sam at 7.")
        force(hub.inbox, "_chats", listOf(
            ChatItem("a", "pc:claude", true, "What's left on my calendar today?", "watch"),
            ChatItem("b", "pc:claude", false, r.text, "computer", reply = r),
            ChatItem("c", "pc:claude", true, "Remind me an hour before the dentist", "phone"),
        ))
        force(hub, "_busy", setOf("pc:claude"))
    }

    @Test fun recorder() {
        paired()
        val c = hub.recorder
        c.canTranscribe = { true }
        show(); openMenu("Settings"); tap("Recorder"); shot("60-recorder-off")
        tap("Recorder")
        rule.onNodeWithText("Before you record").assertExists(); shot("61-recorder-setup")
        shadowOf(ApplicationProvider.getApplicationContext<OpenComsApp>()).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        press("Back"); c.explained(); tap("Recorder")
        assertTrue(c.on.value); shot("60-recorder-on")
        // Settings only sets it up. The recorder itself opens from the chat.
        press("Back"); press("Back"); openMenu("Recorder"); rule.onNodeWithText("Record").assertExists(); shot("62-recorder-on")
        press("Recorder options"); shot("62-recorder-options"); tap("Location"); rule.onNodeWithText("Where it was said").assertExists(); shot("69-location"); tap("Not now"); assertFalse(c.places.value)
        shadowOf(ApplicationProvider.getApplicationContext<OpenComsApp>()).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        tap("Location"); tap("General area"); assertTrue(c.places.value); assertFalse(c.exactPlaces.value); rule.onNodeWithText("General area").assertExists()
        tap("Location"); shot("69-location-on"); tap("Exact place"); assertTrue(c.exactPlaces.value); rule.onNodeWithText("Exact place").assertExists()
        tap("Location"); tap("Turn off"); assertFalse(c.places.value)
        press("Back")
        force(c.core, "_now", RecordingNow(Recording("p", 0, marks = listOf(1_000)), 754_000, android.os.SystemClock.elapsedRealtime())); settle()
        rule.onNodeWithText("Highlight").assertExists(); shot("63-recorder-running")
        press("Back"); rule.onNodeWithText("Recording").assertExists(); shot("64-home-recording"); tap("Recording")
        rule.onNodeWithText("This phone").assertExists()
        force(c.core, "_now", null)
        val lines = listOf(
            TranscriptLine(0, "Morning. Shall we start with the launch date?", 1),
            TranscriptLine(5_200, "Yes. I'd say the ninth, if the screens are done by Friday.", 2),
            TranscriptLine(14_000, "They will be. Then it's the ninth.", 1),
            TranscriptLine(19_500, "Good. I'll tell the testers today and send them the new build.", 2),
        )
        val r = SavedRecording(Recording("a", 1_798_207_200_000, 1_934_000, listOf(17_500, 24_000), true, places = listOf(Place(0, 40.7484, -73.9857))), lines, me = setOf(1), guesses = mapOf(2 to "Dana"))
        val b = SavedRecording(Recording("b", 1_798_120_800_000, 312_000, ended = true), problem = "Out of credits.")
        c.shelf.save(r); c.shelf.save(b); c.shelf.sound("a").writeText("s")
        force(c, "_all", listOf(r, b))
        force(c, "_running", mapOf("w" to RecordingNow(Recording("n", 0, marks = listOf(1_000)), 754_000, System.currentTimeMillis()))); settle()
        rule.onNodeWithText("Your watch").assertExists(); shot("65-recordings")
        rule.onNodeWithText("32:14 · 2 highlights").performClick(); settle()
        rule.onAllNodesWithText("They will be. Then it's the ninth.").assertCountEquals(1)
        rule.onAllNodesWithText("Dana?").onFirst().assertExists(); shot("66-transcript")
        press("Share"); menu("67-share"); tap("Text")
        press("Show only the highlights"); rule.onNodeWithText("Morning. Shall we start with the launch date?").assertDoesNotExist(); shot("66-highlights"); press("Show everything")
        tap("Dana?"); rule.onNodeWithText("Heard in the talk").assertExists(); shot("68-who")
        press("Back")
        press("More"); rule.onNodeWithText("Tone of voice").assertExists(); shot("70-more")
        tap("Who is speaking"); tap("Me"); rule.onNodeWithText("Remember your voice?").assertExists(); tap("Not now"); shot("71-voices"); press("Back")
        tap("Write it down again"); rule.onNodeWithText("What is wrong?").assertExists(); shot("72-again")
        tap("Too many people"); press("One more"); press("One more"); rule.onNodeWithText("3").assertExists(); shot("72-how-many"); press("Back")
        tap("Two people became one"); rule.onNodeWithText("Whose lines are mixed up?").assertExists(); tap("Me"); rule.onNodeWithText("Tick what somebody else said").assertExists(); press("Back")
        tap("Ask an agent"); shot("73-ask"); tap("What was decided?"); rule.onNodeWithText("Who do you ask?").assertExists(); shot("74-ask-who"); press("Back"); press("Back")
        change()
        press("Back"); rule.onNodeWithText("5:12 · No text yet").performClick(); settle()
        rule.onNodeWithText("Out of credits.").assertExists(); rule.onNodeWithText("Try again").assertExists()
    }

    /** With the recording open: naming it, and putting right what was heard wrong. */
    private fun change() {
        fun page() = hub.recorder.shelf.page("a")!!
        press("Rename"); rule.onNode(hasSetTextAction()).performTextInput("Launch date"); settle(); shot("75-title"); tap("Save")
        assertEquals("Launch date", page().title); rule.onNodeWithText("Launch date").assertExists()
        // Scrolling to a node never returns while the test holds the clock.
        repeat(3) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f) }; settle() }
        shot("76-lines")
        // The last one with that name is in the text, not among the people at the top.
        rule.onAllNodesWithText("Dana?").onLast().performClick(); settle(); menu("77-name-menu"); tap("Only this line: someone else")
        assertEquals(3, page().lines!!.last().who); rule.onNodeWithText("Who is this?").assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("Sam"); settle(); tap("Save"); assertEquals("Sam", page().known(3))
        fun hold(text: String) { rule.onAllNodesWithText(text, substring = true).onLast().performSemanticsAction(SemanticsActions.OnLongClick); settle() }
        hold("Good. I'll tell"); menu("78-line-menu"); tap("Fix the words")
        rule.onNode(hasSetTextAction()).performTextReplacement("Good. I'll tell the testers tomorrow."); settle(); shot("79-words"); tap("Save")
        assertEquals("Good. I'll tell the testers tomorrow.", page().lines!!.last().text)
        val before = page().highlighted
        hold("Good. I'll tell"); tap(if (3 in before) "Remove highlight" else "Highlight"); assertEquals(3 !in before, 3 in page().highlighted)
        rule.onAllNodesWithText("Me").onLast().performClick(); settle(); tap("Rename this person"); tap("Two people?")
        rule.onNodeWithText("Next").assertIsNotEnabled(); tap("They will be. Then it's the ninth."); shot("80-two-people"); tap("Next"); shot("81-another-person")
        rule.onNode(hasSetTextAction()).performTextInput("Kim"); settle(); tap("Save")
        assertEquals(listOf("Me", null, "Kim", "Sam"), page().lines!!.map { page().known(it.who) }); shot("82-changed")
        press("More"); tap("Delete recording"); rule.onNodeWithText("Delete this recording?").assertExists(); shot("83-delete"); tap("Keep it"); press("Back")
    }

    /** A long wait says what the AI is doing, and for how long already. */
    @Test fun longWait() {
        chatting()
        force(hub, "_doing", mapOf("pc:claude" to Hub.Doing("searching the web", System.currentTimeMillis() - 83_000)))
        show()
        rule.onNodeWithContentDescription("Claude: Searching the web 1:2", substring = true).assertExists(); shot("long-wait")
    }

    @Test fun onboarding() {
        show(); shot("1-welcome")
        tap("Get started")
        rule.onNodeWithText("Which agents do you use?").assertExists()
        // All of them fit without scrolling, and none is only "linked later".
        for (v in Vendors.choices) rule.onNodeWithText(v.name).assertIsDisplayed()
        rule.onNodeWithText("Continue").assertIsNotEnabled()
        tap("Claude"); tap("ChatGPT"); tap("Gemini"); shot("2-pick")
        tap("Continue"); shot("3-computer")
        // plain npx is a script, which PowerShell blocks by default
        rule.onNodeWithText("npx.cmd opencoms").assertExists()
        tap("Mac"); rule.onNodeWithText("npx opencoms").assertExists(); shot("3-computer-mac")
        tap("It didn't work"); shot("4-computer-help")
        rule.onNodeWithText("Connect").assertIsNotEnabled()
        press("Back"); rule.onNodeWithText("Now your computer, once").assertExists()
        // Without a computer there are still the keys.
        tap("No computer?"); shot("5-no-computer")
        rule.onAllNodesWithText("Add key").assertCountEquals(3)
        tap("Claude"); shot("6-setup")
        // Skipping one takes it off the list; the others stay.
        tap("Skip for now")
        assertEquals(setOf("chatgpt", "gemini"), hub.picked.value)
        rule.onNodeWithText("Claude").assertDoesNotExist()
        press("Back"); rule.onNodeWithText("Which agents do you use?").assertExists()
    }

    /** One scan, then the agents link one after another; a row asks only when it needs the person. */
    @Test fun linkAll() {
        hub.setPicked(setOf("claude", "chatgpt", "grok", "copilots"))
        force(hub.relay, "_state", RelayState.ONLINE)
        show(); tap("Get started"); tap("Continue")
        var linked = setOf<String>()
        fun now(job: SetupJob? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("claude", "chatgpt", "grok", "copilot").map { SetupVendorInfo(it, if (it in linked) "linked" else if (it == "grok") "not_installed" else "off") }, job))
            force(hub, "_agents", linked.map { AgentInfo(it, it, it, it, true, it, "subscription") }); settle()
        }
        fun asked() = hub.computer.state.value?.job?.vendor
        now(); assertEquals("claude", asked()); shot("7-linking")
        now(SetupJob("claude", "sign_in")); rule.onNodeWithText("Sign in on DESKTOP-1. Its browser shows the page.").assertExists()
        linked = setOf("claude"); now(SetupJob("claude", "done")); assertEquals("chatgpt", asked())
        rule.onNodeWithText("Ready").assertExists(); shot("8-linking-next")
        linked = setOf("claude", "chatgpt"); now(SetupJob("chatgpt", "done")); assertEquals("grok", asked())
        // Nothing is installed without the person seeing what.
        now(SetupJob("grok", "confirm_install", installs = "irm https://x.ai/cli/install.ps1 | iex")); shot("9-linking-needs-you")
        rule.onNodeWithText("Almost there").assertExists()
        rule.onNodeWithText("Choose").assertExists()
        rule.onNodeWithText("Next: your watch").assertExists()
        // The computer looks for what was installed there meanwhile.
        tap("Check again"); assertEquals(true, hub.computer.state.value?.looking)
        rule.onNodeWithText("Check again").assertDoesNotExist(); shot("9-linking-checking")
        now(); rule.onNodeWithText("Check again").assertExists()
        assertEquals("still not there, so it isn't asked for again", null, asked())
        tap("Install"); assertEquals("grok", asked())
        now(SetupJob("grok", "confirm_install", installs = "irm https://x.ai/cli/install.ps1 | iex"))
        rule.onNodeWithText("Install Grok on DESKTOP-1?").assertExists()
        now(SetupJob("grok", "sign_in", url = "https://cursor.com/login")); rule.onNodeWithText("Open sign-in page").assertExists()
        // Linked: its page closes by itself.
        linked = linked + "grok"; now(SetupJob("grok", "done")); rule.onNodeWithText("Almost there").assertExists()
        tap("Choose"); tap("GitHub Copilot"); tap("Use my GitHub Copilot plan")
        now(SetupJob("copilot", "sign_in", url = "https://github.com/login/device", code = "ABCD-1234")); press("Back"); press("Back"); press("Back")
        rule.onNodeWithText("Sign in").assertExists(); shot("9-linking-sign-in")
        linked = linked + "copilot"; now(SetupJob("copilot", "done")); rule.onNodeWithText("All linked").assertExists()
        // How much they may do is asked once, and nothing changes before the person continues.
        val all = listOf("ask", "auto", "full")
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude", "ask", all), AgentModeInfo("chatgpt", "full", all), AgentModeInfo("copilot", "ask", all)))); settle(); shot("9-all-linked")
        rule.onNodeWithText("Before they act").assertExists()
        assertTrue(hub.approvals.choosing.value.isEmpty())
        rule.onNodeWithText("You decide each time").assertExists()
        tap("Auto"); rule.onNodeWithText("Their own safety check decides").assertExists()
        assertTrue(hub.approvals.choosing.value.isEmpty())
        tap("Next: your watch")
        assertEquals(mapOf("claude" to "auto", "copilot" to "auto"), hub.approvals.choosing.value)
        hub.approvals.clear()
    }

    /** What Google may do with the messages is said before the plan is linked, and nobody gets Auto unasked. */
    @Test fun linkAllSaysWhatToKnowFirst() {
        hub.setPicked(setOf("claude", "gemini"))
        force(hub.relay, "_state", RelayState.ONLINE)
        show(); tap("Get started"); tap("Continue")
        fun now(vararg linked: String, job: SetupJob? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("claude", "gemini").map { SetupVendorInfo(it, if (it in linked) "linked" else "off") }, job))
            force(hub, "_agents", linked.map { AgentInfo(it, it, it, it, true, it, "subscription") }); settle()
        }
        now(); now("claude", job = SetupJob("claude", "done")); settle(); shot("9-linking-note")
        rule.onNodeWithText("Google may use what you send", substring = true).assertExists()
        assertEquals("claude", hub.computer.state.value?.job?.vendor)
        tap("Link"); assertEquals("gemini", hub.computer.state.value?.job?.vendor)
        now("claude", "gemini", job = SetupJob("gemini", "done"))
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude", "ask", listOf("ask", "auto", "full"))))); settle()
        rule.onNodeWithText("You decide each time").assertExists()
        tap("Next: your watch"); assertTrue(hub.approvals.choosing.value.isEmpty())
        hub.approvals.clear()
    }

    /** The first run ends with a real message from the watch. */
    @Test fun firstHelloFromTheWatch() {
        paired(); force(hub, "_onboarded", false); hub.setPicked(setOf("claude", "chatgpt"))
        force(hub.inbox, "_chats", listOf(ChatItem("old", "pc:claude", true, "Something earlier", "watch")))
        show(); tap("Get started"); tap("Continue"); tap("Next: your watch"); shot("10-first-hello")
        rule.onNodeWithText("Say hello to Claude on your watch").assertExists()
        rule.onNodeWithText("Start").assertDoesNotExist()
        val said = listOf(ChatItem("old", "pc:claude", true, "Something earlier", "watch"), ChatItem("a", "pc:chatgpt", true, "Hello!", "watch"))
        force(hub.inbox, "_chats", said); settle(); shot("10-first-hello-said")
        rule.onNodeWithText("Hello!").assertExists()
        val r = Emotions.reply("<<<happy>>> Hi! Good to hear you.")
        force(hub.inbox, "_chats", said + ChatItem("b", "pc:chatgpt", false, r.text, "computer", reply = r)); settle(); shot("10-first-hello-worked")
        rule.onNodeWithText("It works").assertExists()
        tap("Start"); assertTrue(hub.onboarded.value)
        rule.onNodeWithContentDescription("Menu").assertExists()
    }

    private fun computer(job: SetupJob? = null, control: String = "ok", copilot: SetupVendorInfo = SetupVendorInfo("copilot", "unknown")) {
        hub.computer.onState(SetupStateBody(
            "s_1", control, "0.2.0", "DESKTOP-1",
            listOf(SetupVendorInfo("claude", "off"), SetupVendorInfo("chatgpt", "linked"), SetupVendorInfo("grok", "not_installed"), copilot), job,
        ))
        settle()
    }

    /** With a computer paired, linking an AI needs no command: the phone asks and shows progress. */
    @Test fun linkFromPhone() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription")))
        show(); computer()
        openMenu("Settings"); tap("Agents"); tap("Add an agent"); tap("Copilot"); tap("GitHub Copilot"); tap("Use my GitHub Copilot plan")
        rule.onNodeWithText("Checking DESKTOP-1…").assertExists()
        rule.onNodeWithText("npx opencoms", substring = true).assertDoesNotExist()
        computer(SetupJob("copilot", "confirm_install", installs = "npm install -g @github/copilot")); shot("12-install")
        rule.onNodeWithText("Install GitHub Copilot on DESKTOP-1?").assertExists()
        computer(SetupJob("copilot", "sign_in", url = "https://github.com/login/device", code = "ABCD-1234")); shot("13-sign-in-code")
        rule.onNodeWithText("ABCD-1234").assertExists()
        rule.onNodeWithText("Copy code and open page").assertExists()
        // Grok's page needs no code
        computer(SetupJob("copilot", "sign_in", url = "https://github.com/login/link")); shot("13-sign-in-link")
        rule.onNodeWithText("Open sign-in page").assertExists()
        // a page that isn't GitHub's is never offered
        computer(SetupJob("copilot", "sign_in", url = "https://github.com.evil.io/login", code = "ABCD-1234"))
        rule.onNodeWithText("Open sign-in page").assertDoesNotExist()
        computer(SetupJob("copilot", "sign_in")); shot("14-sign-in-computer")
        computer(SetupJob("copilot", "failed", note = "GitHub Copilot's sign-in didn't finish.")); shot("15-failed")
        rule.onNodeWithText("Try again").assertExists()
        rule.onNodeWithText("Open Copilot settings").assertDoesNotExist()
        computer(SetupJob("copilot", "failed", note = "Copilot failed (exit 1): Error: Access denied by policy settings")); shot("15-blocked")
        rule.onNodeWithText("Open Copilot settings").assertExists()
        rule.onNodeWithText("Try again").assertExists()
        computer(SetupJob("copilot", "failed", note = "Copilot failed (exit 1): Error: No authentication information found.")); shot("15-failed-with-steps")
        rule.onNodeWithText("Tap Try again and sign in.").assertExists()
        // A computer that knows who is signed in: the wrong account shows, and can be changed
        val free = SetupVendorInfo("copilot", "unknown", account = "me@example.com", plan = "Free", canSwitch = true)
        rule.onNodeWithText("Use another account").assertDoesNotExist()
        computer(SetupJob("copilot", "failed", note = "You've hit your usage limit"), copilot = free); shot("15-wrong-account")
        rule.onNodeWithText("Signed in as me@example.com, Free plan.", substring = true).assertExists()
        tap("Use another account"); shot("15-switch")
        rule.onNodeWithText("This changes it on DESKTOP-1 too.").assertExists()
        tap("Continue")
        rule.onNodeWithText("Checking DESKTOP-1…").assertExists()
        computer(SetupJob("copilot", "sign_in", url = "https://github.com/login/link"), copilot = free); shot("15-switch-sign-in")
        rule.onNodeWithText("Sign out on that page first", substring = true).assertExists()
        computer(control = "rescan"); shot("16-rescan")
        rule.onNodeWithText("Scan a new code").assertExists()
        force(hub.computer, "_reach", ComputerReach.OLD); settle(); shot("17-update")
        rule.onNodeWithText("npx opencoms@latest").assertExists()
        rule.onNodeWithText("npx.cmd opencoms@latest").assertExists()
    }

    /** The usual sign-in takes only Plus and Pro. For the other plans it goes on through Codex, once the first one has ended. */
    @Test fun chatGptOnAnyPlan() {
        paired()
        force(hub, "_agents", emptyList<AgentInfo>())
        fun now(job: SetupJob? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "off"), SetupVendorInfo("chatgpt", "off", anyPlan = true)), job)); settle()
        }
        show(); now()
        openMenu("Settings"); tap("Agents"); tap("Add an agent"); tap("ChatGPT"); tap("Use my ChatGPT plan")
        now(SetupJob("chatgpt", "sign_in")); shot("94-chatgpt-sign-in")
        tap("No Plus or Pro? Use Codex")
        now(SetupJob("chatgpt", "cancelled"))
        assertEquals("checking", hub.computer.state.value?.job?.step)
        now(SetupJob("chatgpt", "confirm_install", installs = "npm install -g @openai/codex")); shot("94-chatgpt-codex")
        rule.onNodeWithText("Install Codex on DESKTOP-1?").assertExists()
        now(SetupJob("chatgpt", "failed", note = "Codex's sign-in didn't finish."))
        rule.onNodeWithText("Try again").assertExists()
        rule.onNodeWithText("No Plus or Pro? Use Codex").assertDoesNotExist()
    }

    /** A sign-in that is over, or soon will be: one tap on the home screen, and back there when it's done. */
    @Test fun signInAgain() {
        paired()
        val end = java.time.LocalDate.of(2027, 1, 12).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun claude(state: String, signIn: SignInInfo, job: SetupJob? = null, screen: String? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "home-box", listOf(SetupVendorInfo("claude", state, signIn = signIn)), job, screen = screen)); settle()
        }
        show(); claude("linked", SignInInfo("ok"))
        claude("off", SignInInfo(SignInInfo.ENDED), SetupJob("claude", "done")); shot("90-signed-out")
        rule.onNodeWithText("Claude is signed out").assertExists()
        tap("Sign in"); rule.onNodeWithText("Claude is signed in").assertDoesNotExist()
        claude("off", SignInInfo(SignInInfo.ENDED), SetupJob("claude", "sign_in"))
        rule.onNodeWithText("Open home-box's screen").assertDoesNotExist()
        claude("off", SignInInfo(SignInInfo.ENDED), SetupJob("claude", "sign_in"), "https://box.example/"); shot("91-sign-in-on-its-screen")
        rule.onNodeWithText("Open home-box's screen").assertExists()
        claude("linked", SignInInfo("ok", end), SetupJob("claude", "done")); shot("92-signed-in")
        rule.onNodeWithText("Until around January 12", substring = true).assertExists()
        tap("Done")
        rule.onNodeWithText("Claude is signed out").assertDoesNotExist()
        claude("linked", SignInInfo(SignInInfo.ENDING, end)); shot("93-ends-soon")
        rule.onNodeWithText("Around January 12, on home-box").assertExists()
        openMenu("Settings"); tap("Agents"); tap("Claude"); shot("94-sign-in-date")
        rule.onNodeWithText("Signed in until around January 12").assertExists()
        rule.onNodeWithText("Sign in again").assertExists()
        hub.computer.clear()
    }

    /** One Copilot to tap, then which one; linked ones share a place in the row of agents. */
    @Test fun copilots() {
        val github = AgentInfo("copilot", "GitHub Copilot", "copilot", "copilot", true, "copilot", "subscription")
        val claude = AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription")
        paired()
        force(hub, "_agents", listOf(claude))
        show(); computer()
        tap("Add agent"); shot("70-add-copilot")
        rule.onNodeWithText("GitHub Copilot").assertDoesNotExist()
        tap("Copilot"); shot("71-which-copilot")
        rule.onAllNodesWithText("Not yet").assertCountEquals(2)
        tap("Personal Copilot"); shot("72-copilot-personal")
        rule.onNodeWithText("Microsoft doesn't let other apps use a personal Copilot account.", substring = true).assertExists()
        tap("OK")
        // This computer can't link it.
        tap("Microsoft 365 Copilot"); shot("73-copilot-365-not-yet")
        rule.onNodeWithText("Use my Microsoft 365 Copilot plan").assertDoesNotExist()
        tap("OK")
        tap("Copilot Studio"); shot("73-copilot-studio-not-yet")
        rule.onNodeWithText("First add your agent on your computer.", substring = true).assertExists()
        tap("OK")
        val both = listOf(SetupVendorInfo("copilot", "linked"), SetupVendorInfo("microsoft365", "off"), SetupVendorInfo("copilot-studio", "off"))
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", both)); settle()
        force(hub, "_agents", listOf(claude, github)); settle(); shot("74-one-copilot-linked")
        assertEquals(2, rule.onAllNodesWithText("Not tested yet").fetchSemanticsNodes().size)
        tap("Copilot Studio"); shot("75-copilot-studio")
        rule.onNodeWithText("Use my Copilot Studio plan").assertExists()
        press("Back")
        tap("Microsoft 365 Copilot"); shot("75-copilot-365")
        rule.onNodeWithText("Use my Microsoft 365 Copilot plan").assertExists()
        press("Back"); rule.onNodeWithText("Which Copilot?").assertExists()
        press("Back"); rule.onNodeWithText("Add an agent").assertExists()
        press("Back")
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", both.map { it.copy(state = "linked") }))
        force(hub, "_agents", listOf(claude, github, AgentInfo("microsoft365", "Microsoft 365 Copilot", "microsoft365", "agent", true, "microsoft365", "subscription"))); settle()
        tap("GitHub"); tap("GitHub"); menu("76-copilot-menu")
        tap("Microsoft 365 Copilot"); shot("77-copilot-chosen")
        rule.onAllNodesWithText("365").onFirst().assertExists()
        openMenu("Settings"); tap("Agents"); shot("78-copilots-settings")
        rule.onNodeWithText("GitHub Copilot").assertExists()
        rule.onNodeWithText("Microsoft 365 Copilot").assertExists()
    }

    @Test fun unlinkFromPhone() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription")))
        show(); computer()
        openMenu("Settings"); tap("Agents"); tap("ChatGPT"); shot("18-linked")
        tap("Remove ChatGPT")
        rule.onNodeWithText("Use my ChatGPT plan").assertExists()
    }

    private fun claws() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("openclaw", "Scout", "openclaw", "openclaw", true, "openclaw", "local", primary = true),
            AgentInfo("openclaw:mail", "Mail", "openclaw", "openclaw:mail", true, "openclaw", "local"),
        ))
    }
    private fun request(text: String, to: Int = 1) = Approval(
        "1", "h", "openclaw:mail", "Mail", "Send an email", "Email about Saturday's drive", listOf("sam@example.com"), to, text, System.currentTimeMillis() + 290_000, to == 1, "open",
    )
    private fun asks(a: Approval?, access: String = "on") { hub.approvals.onState(ApprovalsStateBody("a_1", access, if (access == "waiting") "7f3a-req" else null, listOfNotNull(a))); settle() }

    @Test fun approveFromPhone() {
        claws(); show(); asks(request("Hi Sam, are we still on for Saturday at 9?")); shot("30-approval-banner")
        tap("Scout"); tap("Scout"); tap("Mail"); shot("31-approval-card")
        rule.onNodeWithText("To: sam@example.com").assertExists()
        rule.onNodeWithText("Email about Saturday's drive").assertExists()
        rule.onNodeWithText("Allow").assertIsEnabled()
        // A long one is cut short, and still answered right there.
        asks(request((1..40).joinToString("\n") { "Line $it of the email Mail wants to send." })); shot("32-approval-long-card")
        rule.onNodeWithText("Allow").assertIsEnabled()
        rule.onNodeWithText("Deny").assertIsEnabled()
        tap("Read all"); shot("33-approval-page")
        rule.onNodeWithText("Allow").assertIsEnabled()
        // performScrollTo never returns while the test holds the clock.
        repeat(5) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.6f, endY = height * 0.15f) }; settle() }
        shot("34-approval-page-end")
        rule.onNodeWithText("Allow").assertIsEnabled()
        asks(request("Hi all", to = 12)); rule.onNodeWithText("Can't show all of it").assertExists()
        rule.onNodeWithText("Allow").assertDoesNotExist()
        asks(request("Hi Sam").copy(state = "expired")); shot("35-approval-expired")
        rule.onNodeWithText("Allow").assertDoesNotExist()
        hub.approvals.clear()
    }

    /** Agents behind another one don't fill the row: a second tap on the main one lists them. */
    @Test fun openClawAgents() {
        claws()
        fun own(agent: String, model: String, thinks: String) = AgentModels(agent, models = listOf(AgentModel("some/$model", model, thinks = thinks, isDefault = true)))
        hub.models.onState(ModelsStateBody("m_1", listOf(own("openclaw", "gpt-6.3-astra", "medium"), own("openclaw:mail", "grok-4.7", "none"))))
        show()
        rule.onNodeWithText("Mail").assertDoesNotExist()
        tap("Scout"); rule.onNodeWithText("Mail").assertExists(); menu("47-agent-menu")
        tap("Mail"); rule.onNodeWithText("Scout").assertDoesNotExist(); shot("48-agent-chosen")
        tap("Mail"); tap("Scout"); rule.onNodeWithText("Mail").assertDoesNotExist()
        openMenu("Settings"); tap("Agents"); computer(); tap("OpenClaw"); shot("49-agent-models")
        rule.onNodeWithText("gpt-6.3-astra").assertExists()
        rule.onNodeWithText("Thinking: off").assertExists()
        press("Back"); hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("openclaw", "linked", runs = AgentPlace("elsewhere", "home-server"))))); settle()
        press("Back"); tap("Developer"); tap("Connection details"); shot("52-details-openclaw")
        rule.onNodeWithText("Mail").assertExists()
        rule.onNodeWithText("grok-4.7").assertExists()
        rule.onNodeWithText("home-server").assertExists()
        hub.models.clear()
    }

    /** The person's own words for all agents and for one, and what OpenComs tells it. */
    @Test fun howTheyAnswer() {
        paired()
        hub.wishes.write(null, ""); hub.wishes.write("pc:claude", ""); hub.wishes.clear()
        show()
        openMenu("Settings"); tap("Agents"); shot("100-agents-answers")
        tap("How they answer"); shot("101-answers-empty")
        rule.onNodeWithText("Reset").assertDoesNotExist()
        rule.onNodeWithContentDescription("How your agents should answer").performTextInput("Keep it friendly and use metric."); settle()
        assertEquals("Keep it friendly and use metric.", hub.wishes.words.value.all)
        hub.wishes.write("pc:claude", "Show me the code first."); settle(); shot("102-answers")
        tap("Claude"); rule.onNodeWithText("Show me the code first.").assertExists()
        hub.wishes.onNote(NoteStateBody("claude", BRIDGE_NOTE)); settle(); shot("103-answers-claude")
        tap("Reset"); assertTrue(hub.wishes.words.value.each.isEmpty())
        rule.onNodeWithText("Show me the code first.").assertDoesNotExist()
        hub.wishes.onNote(NoteStateBody("claude")); settle(); shot("104-answers-own-instructions")
        rule.onNodeWithContentDescription("How Claude should answer").assertDoesNotExist()
        press("Back"); hub.wishes.onUnsupported(Types.NOTE_GET); settle(); shot("105-answers-old-computer")
        rule.onNodeWithText("Update OpenComs on your computer for this").assertExists()
        hub.wishes.write(null, ""); hub.wishes.clear()
    }

    /** From the chat screen straight to what can be added, and back to the chat when it's done. */
    // Tall, so the whole list fits: scrolling to a row never ends while the clock is held.
    @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    @Test fun addLocalAgent() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription")))
        show()
        fun now(job: SetupJob? = null, ollama: String = "off", vararg more: SetupVendorInfo) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(
                SetupVendorInfo("claude", "linked"), SetupVendorInfo("openclaw", "not_installed"), SetupVendorInfo("hermes", "not_installed"), SetupVendorInfo("ollama", ollama, runs = AgentPlace("elsewhere", "home-server").takeIf { ollama != "not_installed" }),
            ) + more, job, startup = SetupStartup(false), awake = SetupAwake(false))); settle()
        }
        now()
        tap("Add agent"); shot("53-add-agent")
        rule.onNodeWithText("Claude").assertDoesNotExist()
        rule.onNodeWithText("Found on home-server").assertExists()
        rule.onAllNodesWithText("Not found on DESKTOP-1").assertCountEquals(2)
        // This computer never mentioned LM Studio, so it's too old for it.
        tap("LM Studio"); shot("54-update-for-agent")
        rule.onNodeWithText("Update your computer").assertExists()
        press("Back"); tap("Hermes Agent")
        now(SetupJob("hermes", "failed", note = "Hermes isn't running on this computer. Put API_SERVER_ENABLED=true and an API_SERVER_KEY in /home/me/.hermes/.env, then run: hermes gateway")); shot("55-hermes-steps")
        rule.onNodeWithText("Run hermes gateway.").assertExists()
        press("Back"); tap("OpenClaw")
        now(SetupJob("openclaw", "failed", note = "OpenClaw isn't running on this computer. Start it, and turn on its chat address: openclaw config set gateway.http.endpoints.chatCompletions.enabled true")); shot("56-openclaw-steps")
        press("Back"); tap("Ollama"); rule.onNodeWithText("Checking DESKTOP-1…").assertExists()
        now(SetupJob("ollama", "done"), "linked")
        force(hub, "_agents", hub.agents.value + AgentInfo("ollama", "Ollama", "ollama", "agent", true, "ollama", "local")); settle()
        hub.models.onState(ModelsStateBody("m_1", listOf(AgentModels("ollama", models = listOf(AgentModel("qwen3:8b", "qwen3:8b", isDefault = true), AgentModel("gpt-oss:20b", "gpt-oss:20b")))))); settle(); shot("57-ollama")
        rule.onNodeWithText("Ollama connected").assertExists()
        rule.onNodeWithText("Runs on home-server, through DESKTOP-1").assertExists()
        rule.onNodeWithText("qwen3:8b").assertExists()
        tap("Done"); rule.onNodeWithContentDescription("Add agent").assertExists()
        openMenu("Settings"); shot("58-settings-computer"); tap("Devices"); tap("DESKTOP-1"); shot("59-computer")
        rule.onNodeWithText("Claude · Ollama").assertExists()
        tap("Start with the computer")
        assertEquals(true, hub.computer.state.value?.startup?.on); settle()
        tap("Keep it awake")
        assertEquals(true, hub.computer.state.value?.awake?.on); settle(); shot("60-start-with-computer")
        tap("Start with the computer")
        press("Back"); press("Back"); tap("Agents"); tap("Ollama"); tap("Remove Ollama")
        rule.onNodeWithText("Ollama").assertDoesNotExist()
        hub.models.clear()
    }

    @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    @Test fun addCodingAgent() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription")))
        show()
        fun now(job: SetupJob? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"), SetupVendorInfo("kimi", "unknown")), job)); settle()
        }
        now()
        tap("Add agent"); shot("61-add-coding-agent")
        // This computer never mentioned OpenCode, so it's too old for it.
        tap("OpenCode"); tap("Use my OpenCode plan"); shot("62-update-for-opencode")
        rule.onNodeWithText("Update your computer").assertExists()
        press("Back"); press("Back"); tap("Kimi Code"); tap("Use my Kimi Code plan")
        now(SetupJob("kimi", "sign_in", url = "https://www.kimi.com/code/authorize_device?user_code=AB12-CD34", code = "AB12-CD34")); shot("63-kimi-sign-in")
        rule.onNodeWithText("AB12-CD34").assertExists()
    }

    /** Google's plan through the computer, or a free key without one. */
    @Test fun addGemini() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription")))
        show()
        fun now(vararg more: SetupVendorInfo, job: SetupJob? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"), *more), job)); settle()
        }
        now()
        tap("Add agent"); tap("Gemini"); shot("64-gemini-choice")
        rule.onNodeWithText("Free, with limits").assertExists()
        rule.onNodeWithText("Google may use what you send", substring = true).assertExists()
        // a computer from before the plan could be linked
        tap("Use my Gemini plan")
        rule.onNodeWithText("Update your computer").assertExists()
        // once it's updated the phone asks by itself, and then the computer answers
        now(SetupVendorInfo("gemini", "unknown"))
        rule.onNodeWithText("Checking DESKTOP-1…").assertExists()
        now(SetupVendorInfo("gemini", "unknown"), job = SetupJob("gemini", "confirm_install", installs = "irm https://antigravity.google/cli/install.ps1 | iex")); shot("65-gemini-install")
        rule.onNodeWithText("Install Gemini on DESKTOP-1?").assertExists()
    }

    /** Agents installed, signed out or stopped on the computer after it was paired. */
    @Config(qualifiers = "w411dp-h1100dp-xhdpi")
    @Test fun agentsComeAndGo() {
        paired()
        force(hub, "_agents", listOf("claude", "chatgpt").map { AgentInfo(it, it, it, it, true, it, "subscription") } + AgentInfo("ollama", "Ollama", "ollama", "agent", true, "ollama", "local"))
        show()
        fun now(claude: String = "linked", grok: String = "not_installed", ollama: String = "running on home-server", looking: Boolean? = null) {
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(
                SetupVendorInfo("claude", claude), SetupVendorInfo("chatgpt", "linked"), SetupVendorInfo("grok", grok), SetupVendorInfo("kimi", "not_installed"),
                SetupVendorInfo("ollama", "linked", ollama, runs = AgentPlace("elsewhere", "home-server")),
            ), looking = looking)); settle()
        }
        now()
        tap("Add agent"); shot("61-check-again")
        tap("Check again"); now(looking = true); rule.onNodeWithText("Looking on DESKTOP-1…").assertExists()
        now(); rule.onNodeWithText("Nothing new on DESKTOP-1").assertExists()
        tap("Check again"); now(grok = "unknown"); shot("62-found-again")
        rule.onNodeWithText("Found Grok").assertExists()
        rule.onNodeWithText("Found on DESKTOP-1").assertExists()
        // A chat never says so: only this page does.
        press("Back"); rule.onAllNodesWithText("Found", substring = true).assertCountEquals(0)
        now(claude = "off", grok = "unknown"); shot("64-news-lost")
        rule.onNodeWithText("Lost connection to Claude").assertExists()
        openMenu("Settings"); shot("65-settings-lost")
        rule.onNodeWithText("Claude: Signed out on DESKTOP-1").assertExists()
        tap("Agents"); shot("65-agents-lost")
        rule.onNodeWithText("Signed out on DESKTOP-1").assertExists()
        press("Back"); press("Back"); now(grok = "unknown"); rule.onNodeWithText("Claude is connected").assertExists()
        press("Dismiss")
        now(grok = "unknown", ollama = "Ollama isn't answering at http://home-server:11434."); tap("Lost connection to Ollama"); shot("66-local-silent")
        tap("Try again"); assertEquals(true, hub.computer.state.value?.looking)
        now(grok = "unknown"); rule.onNodeWithText("Ollama connected").assertExists()
    }

    /** One that doesn't answer never keeps the person from the next, and each says whether it's on the computer yet. */
    @Test fun linkSideBySide() {
        paired(); show()
        val stuck = SetupJob("opencode", "testing")
        fun now(vararg jobs: SetupJob, old: Boolean = false) {
            val there = listOf(SetupVendorInfo("claude", "off"), SetupVendorInfo("opencode", "unknown"), SetupVendorInfo("kimi", "not_installed"))
            hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "home-server", there, jobs.lastOrNull(), if (old) null else jobs.toList())); settle()
        }
        now(); tap("Add agent"); tap("OpenCode"); shot("70-already-there")
        rule.onNodeWithText("Already on home-server", substring = true).assertExists()
        tap("Use my OpenCode plan"); now(stuck); shot("71-saying-hello")
        rule.onNodeWithText("Saying hello to OpenCode…").assertExists()
        rule.mainClock.advanceTimeBy(9_000); settle(); shot("71-saying-hello-slow")
        rule.onNodeWithText("You can go back and link others meanwhile.", substring = true).assertExists()
        press("Back"); press("Back"); shot("72-still-linking")
        rule.onNodeWithText("Linking…").assertExists()
        tap("Kimi Code"); shot("73-not-there-yet")
        rule.onNodeWithText("Not on home-server yet", substring = true).assertExists()
        tap("Use my Kimi Code plan")
        assertEquals(listOf("opencode", "kimi"), hub.computer.state.value?.jobs?.map { it.vendor })
        now(stuck, SetupJob("kimi", "confirm_install", installs = "npm install -g @moonshot-ai/kimi-code")); shot("74-install")
        rule.onNodeWithText("Install Kimi Code on home-server?").assertExists()
        press("Back"); press("Back"); tap("OpenCode"); tap("Use my OpenCode plan")
        now(SetupJob("opencode", "failed", note = "OpenCode can't reach its AI model qwen3-coder:30b (spark).")); shot("75-model-silent")
        rule.onNodeWithText("OpenCode's AI model isn't answering").assertExists()
        // A computer that links one at a time says what the other one waits for.
        press("Back"); press("Back"); now(stuck, old = true); tap("Kimi Code"); tap("Use my Kimi Code plan"); shot("76-one-at-a-time")
        rule.onNodeWithText("OpenCode is still linking").assertExists()
        assertEquals("opencode", hub.computer.state.value?.job?.vendor)
        now(SetupJob("opencode", "cancelled"), old = true)
        assertEquals("kimi", hub.computer.state.value?.job?.vendor)
    }

    @Test fun approvalSwitch() {
        claws(); show(); computer(); openMenu("Settings"); tap("Agents"); tap("OpenClaw")
        rule.onNodeWithText("Ask me on this phone").assertDoesNotExist()
        asks(null, "off"); shot("36-approval-switch-off")
        rule.onNodeWithText("Ask me on this phone").assertExists()
        asks(null, "waiting"); shot("37-approval-switch-waiting")
        rule.onNodeWithText("openclaw devices approve 7f3a-req").assertExists()
        hub.approvals.clear()
    }

    @Test fun agentMode() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude Code", "claude", "claude-code", true, "claude", "subscription")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"))))
        openMenu("Settings"); tap("Agents"); tap("Claude")
        rule.onNodeWithText("Full auto").assertDoesNotExist()
        fun mode(m: String) { hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", m, listOf("ask", "auto", "full"))))); settle() }
        mode("ask"); shot("38-mode-ask")
        tap("Full auto"); shot("39-mode-full-confirm")
        assertTrue(hub.approvals.choosing.value.isEmpty())
        tap("Cancel"); rule.onNodeWithText("You decide each time").assertExists()
        mode("auto"); shot("38-mode-auto")
        rule.onNodeWithText("You decide only what its safety check stops").assertExists()
        // Without a proven pairing there is nothing to choose.
        hub.computer.onState(SetupStateBody("s_1", "rescan")); settle()
        rule.onNodeWithText("Full auto").assertDoesNotExist()
        hub.approvals.clear()
    }

    /** Grok can't ask first, so its connected tools are switched on one by one. */
    @Test fun connectedTools() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("grok-build", "Grok", "grok", "grok", true, "grok", "subscription")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("grok", "linked"))))
        openMenu("Settings"); tap("Agents"); tap("Grok")
        rule.onNodeWithText("Connected tools").assertDoesNotExist()
        fun tools(state: String, on: Set<String> = emptySet(), blocked: String? = null) {
            val names = if (state == "idle") on.toList() else listOf("notes__delete_note", "notes__get_note", "notes__search_notes", "shop__cancel_order", "shop__list_orders")
            hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", tools = listOf(AgentTools("grok-build", state, names.map { AgentTool(it, it in on) }, blocked)))); settle()
        }
        tools("idle"); shot("42-tools-card")
        rule.onNodeWithText("All off").assertExists()
        tap("Connected tools"); shot("43-tools-looking")
        rule.onNodeWithText("Looking for tools…").assertExists()
        tools("ready"); tap("notes"); tap("search_notes")
        assertTrue(hub.approvals.switching.value == mapOf(("grok-build" to "notes__search_notes") to true))
        tools("ready", setOf("notes__search_notes")); shot("44-tools-list")
        rule.onNodeWithText("1 of 3 on").assertExists()
        tools("ready", setOf("notes__search_notes"), "version"); shot("45-tools-blocked")
        rule.onNodeWithText("Off until OpenComs supports this version of Grok").assertExists()
        tools("failed"); shot("46-tools-failed")
        rule.onNodeWithText("Try again").assertExists()
        // A computer that can switch whole servers. One of these calls tools of others.
        fun servers(on: Set<String>, off: Set<String> = emptySet()) {
            val names = listOf("db__get", "db__note", "db__search", "home-box__tools_call", "home-box__tools_search", "shop__cancel_order", "shop__list_orders")
            hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", tools = listOf(AgentTools("grok-build", "ready", names.map { AgentTool(it, it.substringBefore("__") in on && it !in off) }, servers = listOf("db", "home-box", "shop").map { ToolServer(it, it in on) })))); settle()
        }
        servers(emptySet()); shot("47-servers-off")
        rule.onNodeWithText("Also opens the servers behind it").assertExists()
        rule.onNodeWithContentDescription("db").performClick(); settle()
        assertTrue(hub.approvals.switching.value == mapOf(("grok-build" to "db__*") to true))
        rule.onNodeWithText("All 3 on").assertExists()
        servers(setOf("db"), off = setOf("db__note")); tap("db"); shot("47-servers-one-on")
        rule.onNodeWithText("2 of 3 on").assertExists()
        rule.onNodeWithContentDescription("All servers").performClick(); settle(); shot("47-servers-all-sure")
        assertTrue("asked first", hub.approvals.switching.value.isEmpty())
        tap("Turn all on")
        assertTrue(hub.approvals.switching.value.keys == setOf("grok-build" to "home-box__*", "grok-build" to "shop__*"))
        servers(setOf("db", "home-box", "shop")); shot("47-servers-all-on")
        hub.approvals.clear()
    }

    /** The same section for an agent that asks: what it can reach, only to look at. */
    @Test fun connections() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription"), AgentInfo("grok-build", "Grok", "grok", "grok", false, "grok", "subscription")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("claude", "grok").map { SetupVendorInfo(it, "linked") }))
        openMenu("Settings"); tap("Agents"); tap("Claude")
        rule.onNodeWithText("Connected tools").assertDoesNotExist()
        fun state(state: String, mode: String, vararg servers: AgentConnection) {
            hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", mode, listOf("ask", "auto", "full"))), connections = listOf(AgentConnections("claude-code", state, servers.toList())))); settle()
        }
        state("idle", "ask"); shot("48-connections-card")
        tap("Connected tools"); shot("48-connections-looking")
        rule.onNodeWithText("Looking…").assertExists()
        val servers = arrayOf(AgentConnection("calendar", "ok", 8), AgentConnection("files", "failed"), AgentConnection("mail", "signin"), AgentConnection("notes", "ok", 12, "some"), AgentConnection("old shop", "off"))
        state("ready", "ask", *servers); shot("48-connections-ask")
        rule.onNodeWithText("Claude asks you first, except for some lookups").assertExists()
        rule.onNodeWithText("Some of its tools run without asking you").assertExists()
        rule.onNodeWithText("Claude can also run commands, so it may reach more than this list.").assertDoesNotExist()
        state("ready", "full", *servers); shot("48-connections-full")
        rule.onNodeWithText("Claude can also run commands, so it may reach more than this list.").assertExists()
        state("ready", "auto", AgentConnection("notes", "set")); shot("48-connections-unchecked")
        rule.onNodeWithText("Claude doesn't say whether these answer.").assertExists()
        state("ready", "ask"); rule.onNodeWithText("Nothing is connected yet.").assertExists()
        state("failed", "ask"); rule.onNodeWithText("Try again").assertExists()
        state("unknown", "ask"); rule.onNodeWithText("Claude can't say what it's connected to.").assertExists()
        press("Back"); press("Back"); tap("Grok")
        val names = listOf("notes__get", "notes__search", "my-home-shop__order")
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", tools = listOf(AgentTools("grok-build", "ready", names.map { AgentTool(it, false) }, acts = true, servers = listOf("my-home-shop", "notes").map { ToolServer(it, false) })),
            connections = listOf(AgentConnections("grok-build", "ready", listOf(AgentConnection("files", "failed"), AgentConnection("my-home-shop", "name"), AgentConnection("notes", "ok", 2)))))); settle()
        tap("Connected tools"); shot("48-connections-grok")
        rule.onNodeWithText("Not answering").assertExists()
        rule.onNodeWithText("Grok can't use this name. Rename it: letters and numbers only.").assertExists()
        rule.onNodeWithText("Grok can also run commands, so it may get around these switches.").assertExists()
        hub.approvals.clear()
    }

    /** One server, typed once, for more than one agent. */
    @Test fun addConnection() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude Code", "claude", "claude-code", true, "claude", "subscription"), AgentInfo("codex", "Codex", "codex", "codex", false, "chatgpt", "subscription"), AgentInfo("grok-build", "Grok", "grok", "grok", false, "grok", "subscription")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("claude", "chatgpt", "grok").map { SetupVendorInfo(it, "linked") }))
        openMenu("Settings"); tap("Agents"); tap("Claude")
        val both = listOf("switch", "remove")
        fun state(claude: ConnectionChange? = null, codex: ConnectionChange? = null, calendar: String = "ok") {
            hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", "ask", listOf("ask", "auto", "full"))),
                tools = listOf(AgentTools("grok-build", "ready", emptyList())),
                connections = listOf(AgentConnections("claude-code", "ready", listOf(AgentConnection("calendar", calendar, 8, can = both), AgentConnection("mail", "signin", can = listOf("switch")), AgentConnection("old shop", "off", can = both)), true, claude),
                    AgentConnections("codex", "ready", emptyList(), true, codex), AgentConnections("grok-build", "ready", emptyList(), true)))); settle()
        }
        state(); tap("Connected tools"); shot("50-connections-switches")
        rule.onNodeWithText("Add or remove them in Claude on your computer.").assertDoesNotExist()
        rule.onNodeWithContentDescription("calendar").performClick(); settle()
        assertEquals(ConnectionChange("switch", "calendar", "working"), hub.approvals.changing.value["claude-code"])
        state(ConnectionChange("switch", "calendar", "done"), calendar = "off")
        tap("calendar"); tap("Remove calendar"); shot("50-connections-remove")
        assertTrue("asked first", hub.approvals.changing.value.isEmpty())
        tap("Cancel"); tap("Add a connection"); shot("50-connections-add")
        fun type(field: String, text: String) { rule.bring(rule.onNodeWithContentDescription(field)).performTextInput(text); settle() }
        type("Name", "my notes"); rule.onNodeWithText("Letters and numbers only").assertExists()
        rule.onNodeWithContentDescription("Name").performTextReplacement("notes"); settle()
        type("Web address", "example.com/mcp"); type("Key, if it needs one", "k-1")
        rule.bring(rule.onNodeWithContentDescription("For ChatGPT")).performClick(); settle(); shot("50-connections-add-filled")
        rule.onNodeWithText("k-1").assertDoesNotExist()
        tap("Add"); rule.onAllNodesWithText("Adding notes…").assertCountEquals(2)
        state(ConnectionChange("add", "notes", "done"), ConnectionChange("add", "notes", "failed", "exists")); shot("50-connections-added")
        rule.onNodeWithText("Added").assertExists()
        rule.onNodeWithText("ChatGPT already has one called notes").assertExists()
        tap("Done"); rule.onNodeWithText("Add a connection").assertExists()
        hub.approvals.clear()
    }

    /** The pages of agents that run by themselves have the same two cards. */
    @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    @Test fun connectionsOfLocalAgents() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("hermes", "Hermes", "hermes", "agent", true, "hermes", "local"), AgentInfo("ollama", "Ollama", "ollama", "agent", false, "ollama", "local")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("hermes", "ollama").map { SetupVendorInfo(it, "linked") }))
        openMenu("Settings"); tap("Agents"); tap("Hermes Agent")
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("hermes", "ask", listOf("ask", "full"))),
            connections = listOf(AgentConnections("hermes", "ready", listOf(AgentConnection("notes", "set"), AgentConnection("old shop", "off")))))); settle(); shot("49-hermes-card")
        rule.onNodeWithText("Before Hermes Agent acts").assertExists()
        rule.onNodeWithText("1 set up").assertExists()
        tap("Connected tools"); shot("49-hermes-connections")
        rule.onNodeWithText("You decide on what Hermes finds risky").assertExists()
        press("Back"); press("Back"); tap("Ollama")
        rule.onNodeWithText("It only chats, so there's nothing to approve").assertExists()
        rule.onNodeWithText("Connected tools").assertDoesNotExist()
        hub.approvals.clear()
    }

    /** How much it may do is the last step of linking, and nothing changes before the person continues. */
    @Test fun modeInSetup() {
        paired()
        val all = listOf("ask", "auto", "full")
        force(hub, "_agents", listOf(AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription")))
        show(); computer()
        openMenu("Settings"); tap("Agents"); tap("Add an agent"); tap("Claude"); tap("Use my Claude plan")
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"))))
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription"))); settle()
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", "ask", all)))); settle()
        tap("Next"); shot("40-mode-step")
        rule.onNodeWithText("What may Claude do by itself?").assertExists()
        rule.onNodeWithText("Use Auto").assertExists()
        tap("Full auto"); shot("40-mode-step-full")
        rule.onNodeWithText("Use Full auto").assertExists()
        assertTrue(hub.approvals.choosing.value.isEmpty())
        tap("Auto"); tap("Use Auto")
        assertTrue(hub.approvals.choosing.value == mapOf("claude-code" to "auto"))
        hub.approvals.clear()
    }

    /** The same card for every agent: the same three names, or one line that says why there is no choice. */
    @Test fun sameCardForAll() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("copilot", "GitHub Copilot", "copilot", "copilot", true, "copilot", "subscription"),
            AgentInfo("grok-build", "Grok", "grok", "grok", false, "grok", "subscription"),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", false, "chatgpt", "subscription"),
        ))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf("copilot", "grok", "chatgpt").map { SetupVendorInfo(it, "linked") }))
        fun state(vararg modes: AgentModeInfo) { hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = modes.toList(), tools = listOf(AgentTools("grok-build", "idle")))); settle() }
        openMenu("Settings"); tap("Agents"); tap("GitHub Copilot"); state()
        rule.onNodeWithText("Update OpenComs on your computer to choose").assertExists()
        state(AgentModeInfo("copilot", "auto", listOf("ask", "auto", "full"))); shot("43-mode-copilot")
        for (name in listOf("Ask", "Auto", "Full auto", "You decide only what its safety check stops")) rule.onNodeWithText(name).assertExists()
        press("Back"); tap("Grok"); state(); shot("43-mode-grok")
        rule.onNodeWithText("Before Grok acts").assertExists()
        rule.onNodeWithText("It can't ask you first").assertExists()
        fun acts(on: Boolean) { hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", tools = listOf(AgentTools("grok-build", "idle", acts = on)))); settle() }
        acts(false); shot("43-acts-off")
        rule.onNodeWithText("Off: no commands, no file changes").assertExists()
        press("Change things on my computer"); shot("43-acts-confirm")
        assertTrue(hub.approvals.acting.value.isEmpty()) // not before the person has read what it means
        tap("Turn on"); settle()
        assertTrue(hub.approvals.acting.value == mapOf("grok-build" to true))
        acts(true); shot("43-acts-on")
        rule.onNodeWithText("It does this without asking you").assertExists()
        press("Change things on my computer")
        assertTrue(hub.approvals.acting.value == mapOf("grok-build" to false))
        press("Back"); tap("ChatGPT"); state()
        rule.onNodeWithText("It only chats, so there's nothing to approve").assertExists()
        hub.approvals.clear()
    }

    /** ChatGPT's page has the choice for Codex, which acts on the computer; plain ChatGPT has none. */
    @Test fun codexMode() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
            AgentInfo("codex", "Codex", "openai", "codex", true, "chatgpt", "subscription"),
        ))
        show(); computer()
        openMenu("Settings"); tap("Agents"); tap("ChatGPT")
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("codex", "auto", listOf("ask", "auto", "full"))))); settle(); shot("41-mode-codex")
        rule.onNodeWithText("Before Codex acts").assertExists()
        rule.onNodeWithText("Its safety check decides risky steps").assertExists()
        // A rule on the computer forbids it to ask: nothing here may promise a question.
        fun cantAsk(mode: String) { hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("codex", mode, listOf("ask", "auto", "full"), cantAsk = true)))); settle() }
        cantAsk("ask"); shot("41-mode-codex-cant-ask")
        rule.onNodeWithText("Look only").assertExists()
        rule.onNodeWithText("You decide each time").assertDoesNotExist()
        rule.onNodeWithText("A rule on your computer keeps it from asking you").assertExists()
        cantAsk("auto"); rule.onNodeWithText("Anything more is refused", substring = true).assertExists()
        hub.approvals.clear()
    }

    /** Model and thinking for an AI on the computer, and a plain line for one that can't be told. */
    @Test fun modelAndThinking() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription"),
            AgentInfo("copilot", "GitHub Copilot", "copilot", "copilot", false, "copilot", "subscription"),
        ))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"), SetupVendorInfo("copilot", "linked"))))
        val levels = listOf("low", "medium", "high")
        val list = listOf(
            AgentModel("opus", "Opus 5.6", "Most capable for complex work", levels, isDefault = true),
            AgentModel("sonnet", "Sonnet 5.6", "Best for everyday tasks", levels, recommended = true),
            AgentModel("haiku", "Haiku", "Fastest for quick answers"),
        )
        fun now(model: String?, effort: String?) { hub.models.onState(ModelsStateBody("m_1", listOf(AgentModels("claude-code", model, effort, list)))); settle() }
        openMenu("Settings"); tap("Agents"); tap("Claude")
        rule.onNodeWithText("How Claude answers").assertDoesNotExist() // an older computer never says
        now(null, null)
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", "ask", listOf("ask", "auto", "full"))))); settle(); shot("42-model-card")
        tap("Model"); shot("43-model-list")
        tap("Sonnet 5.6")
        assertTrue(hub.models.choosing.value["claude-code"] == ModelsSetBody("m_1", "claude-code", "sonnet", null))
        now("sonnet", null)
        tap("Thinking"); shot("44-thinking")
        tap("Low")
        assertTrue(hub.models.choosing.value["claude-code"] == ModelsSetBody("m_1", "claude-code", "sonnet", "low"))
        now("sonnet", "low"); shot("45-model-chosen")
        now("haiku", null); rule.onNodeWithText("Thinking").assertDoesNotExist()
        press("Back"); tap("GitHub Copilot"); shot("46-model-none")
        rule.onNodeWithText("GitHub Copilot uses the model set on your computer").assertExists()
        hub.models.clear(); hub.approvals.clear()
    }

    @Test fun topWithMenu() = top(TopStyle.MENU)
    @Test fun topWithButtons() = top(TopStyle.BUTTONS)

    /** One row above the chat. What waits can still be noticed there: a message, a recording, a watch that dropped out. */
    private fun top(style: TopStyle) {
        val name = "96-top-${style.name.lowercase()}"
        chatting()
        force(hub, "_agents", listOf("claude", "chatgpt", "grok", "gemini", "openclaw", "ollama").map { AgentInfo(it, Vendors.byId(it)!!.name, it, it, true, it, "subscription") })
        force(hub.recorder, "_on", true)
        val low = listOf("low", "high")
        hub.models.onState(ModelsStateBody("m_1", listOf(AgentModels("claude", "sonnet", "low", listOf(AgentModel("sonnet", "Sonnet 5.6", efforts = low))), AgentModels("grok", "g", "low", listOf(AgentModel("g", "Grok 4.7", efforts = low))))))
        force(hub, "_doing", mapOf("pc:claude" to Hub.Doing("Thinking", System.currentTimeMillis())))
        show(top = style); shot(name)
        val above = rule.onNodeWithContentDescription("ChatGPT").getUnclippedBoundsInRoot().bottom
        assertTrue("the top takes $above", above <= 72.dp)
        // One in the row gets a mark, and one that has scrolled away a button.
        hub.inbox.add(ChatItem("m1", "pc:chatgpt", false, "Your plan is ready.", "computer"), unread = true)
        hub.inbox.add(ChatItem("m2", "pc:ollama", false, "Done.", "computer"), unread = true)
        settle(); shot("$name-new")
        press("New from Ollama"); rule.onNodeWithContentDescription("Ollama").assertIsDisplayed()
        if (style == TopStyle.MENU) {
            press("Menu"); rule.onNodeWithText("2 new").assertExists(); rule.onNodeWithText("Recorder").assertExists(); menu("$name-open")
            tap("Settings")
        } else {
            rule.onNodeWithContentDescription("Recorder").assertExists()
            press("Settings"); rule.onNodeWithText("Inbox").assertExists(); shot("$name-settings")
        }
        press("Back")
        // The watch says something only once it was connected and stays away.
        watches(watch(WatchLink.LOST)); settle(); rule.onNodeWithText("Galaxy Watch7 is disconnected").assertDoesNotExist()
        repeat(5) { settle() }
        rule.onNodeWithText("Galaxy Watch7 is disconnected").assertExists(); shot("$name-watch")
        press("Dismiss"); repeat(6) { settle() }; rule.onNodeWithText("Galaxy Watch7 is disconnected").assertDoesNotExist()
        watches(watch()); settle(); watches(watch(WatchLink.LOST)); repeat(6) { settle() }
        rule.onNodeWithText("Galaxy Watch7 is disconnected").assertExists()
        force(hub.recorder, "_on", false); hub.models.clear()
    }

    /** Dragged in Settings or held and moved in the chat: the phone keeps the order, and the watch gets the same one. */
    @Test fun agentsInMyOrder() {
        paired()
        force(hub, "_connections", listOf(Connection("openrouter", "k", "openrouter/auto")))
        force(hub, "_agents", listOf("claude", "chatgpt", "grok").map { AgentInfo(it, it, it, it, true, it, "subscription") })
        fun order() = hub.contacts().map { it.kind }
        fun drag(node: SemanticsNodeInteraction, by: androidx.compose.ui.geometry.Offset, picture: String) {
            node.performTouchInput { down(center) }; settle()
            repeat(10) { node.performTouchInput { moveBy(by / 10f) }; rule.mainClock.advanceTimeBy(50); rule.waitForIdle() }
            shot(picture)
            node.performTouchInput { up() }; settle()
        }
        show()
        assertEquals("a key on the phone doesn't come before the computer's agents", listOf("claude", "chatgpt", "grok", "openrouter"), order())
        shot("90-order-chat")
        openMenu("Settings"); tap("Agents"); shot("91-order-settings")
        // For a screen reader the handle belongs to its row, so the row has "Move up" and "Move down".
        drag(rule.onNodeWithContentDescription("Move OpenRouter", useUnmergedTree = true), androidx.compose.ui.geometry.Offset(0f, -300f), "92-order-dragging")
        assertEquals(listOf("claude", "openrouter", "chatgpt", "grok"), order()); shot("93-order-dragged")
        press("Back"); press("Back")
        drag(rule.onAllNodesWithText("Claude").onFirst(), androidx.compose.ui.geometry.Offset(120f, 0f), "94-order-chat-dragging")
        assertEquals(listOf("openrouter", "claude", "chatgpt", "grok"), order()); shot("95-order-chat-dragged")
        rule.onNodeWithContentDescription("Message Claude").assertExists() // its chat stays open
        val watch = hub.agentsForWatch().bodyAs<AgentsListResultBody>()
        assertEquals(order(), watch.agents.map { it.kind })
        // One that is added goes to the end.
        hub.onRelayEnvelope(Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(hub.agents.value + AgentInfo("gemini", "Gemini", "gemini", "gemini", true, "gemini", "subscription")), from = Senders.BRIDGE))
        assertEquals("gemini", order().last())
    }

    /** What answers is said in the chat, and a second tap on the agent changes it there. */
    @Test fun agentMenu() {
        chatting()
        val levels = listOf("low", "medium", "high")
        val list = listOf(
            AgentModel("opus", "Opus 5.6", "Most capable for complex work", levels, isDefault = true),
            AgentModel("sonnet", "Sonnet 5.6", "Best for everyday tasks", levels, recommended = true),
            AgentModel("haiku", "Haiku", "Fastest for quick answers"),
        )
        var mode = "ask"
        fun now(model: String?, effort: String?) {
            hub.models.onState(ModelsStateBody("m_1", listOf(AgentModels("claude", model, effort, list), AgentModels("ollama", models = listOf(AgentModel("qwen3:8b", "qwen3:8b", isDefault = true), AgentModel("gpt-oss:20b", "gpt-oss:20b"))))))
            hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude", mode, listOf("ask", "auto", "full")))))
            settle()
        }
        force(hub, "_agents", listOf(AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription"), AgentInfo("ollama", "Ollama", "ollama", "agent", true, "ollama", "local")))
        show(); computer(); hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"), SetupVendorInfo("ollama", "linked"))))
        force(hub, "_doing", mapOf("pc:claude" to Hub.Doing("Thinking", System.currentTimeMillis())))
        now("sonnet", "low")
        rule.onNodeWithText("Claude is connected").assertExists(); press("Dismiss"); shot("80-model-in-chat")
        rule.onNodeWithText("Sonnet 5.6 · Low").assertExists()
        tap("Claude"); menu("81-agent-menu")
        rule.onNodeWithText("Permission").assertExists()
        tap("Model"); menu("82-menu-models"); tap("Haiku")
        assertEquals("haiku", hub.models.choosing.value["claude"]?.model)
        now("haiku", null); rule.onNodeWithText("Thinking").assertDoesNotExist()
        now("sonnet", "low"); tap("Thinking"); menu("83-menu-thinking"); tap("High")
        assertEquals("high", hub.models.choosing.value["claude"]?.effort)
        now("sonnet", "high"); tap("Permission"); menu("84-menu-permission")
        // Full auto says what it means first.
        tap("Full auto"); menu("85-menu-full-auto"); assertTrue(hub.approvals.choosing.value.isEmpty())
        tap("Cancel"); tap("Auto"); assertEquals("auto", hub.approvals.choosing.value["claude"])
        mode = "auto"; now("sonnet", "high")
        tap("More"); rule.onNodeWithText("Before Claude acts").assertExists()
        press("Back")
        // Only what an agent really offers: the models installed for Ollama, and nothing else.
        tap("Ollama"); rule.onNodeWithText("qwen3:8b").assertExists()
        tap("Ollama"); menu("86-menu-ollama")
        rule.onNodeWithText("Thinking").assertDoesNotExist(); rule.onNodeWithText("Permission").assertDoesNotExist()
        tap("Model"); tap("gpt-oss:20b"); assertEquals("gpt-oss:20b", hub.models.choosing.value["ollama"]?.model)
        hub.models.clear(); hub.approvals.clear()
    }

    /** One tap, or the same words said to any agent. What was said before stays above the line. */
    @Test fun newChat() {
        chatting(); show()
        force(hub, "_busy", emptySet<String>())
        tap("Claude"); menu("87-menu-new-chat")
        tap("New chat")
        val asked = hub.items.value.last { it.fromUser }
        assertEquals("pc:claude" to NewChat.WORDS, asked.agent to asked.text)
        val said = Envelope.make(Types.MSG_AGENT, Emotions.reply("New chat started.", replyTo = asked.id), from = Senders.BRIDGE, agent = "claude")
        hub.onRelayEnvelope(said)
        val line = Envelope.make(Types.THREAD_NEW_RESULT, ThreadNewResultBody("t_2", "claude"), from = Senders.BRIDGE, agent = "claude")
        hub.onRelayEnvelope(line.copy(from = "mcp"))
        assertTrue("only the computer can say so", hub.items.value.none { it.newChat != null })
        hub.onRelayEnvelope(line); hub.onRelayEnvelope(line); settle()
        rule.onNodeWithText("New chat").assertExists(); shot("88-new-chat")
        assertEquals("t_2", hub.items.value.first { it.id == said.id }.newChat)
        assertEquals("the old chat stays", "a", hub.items.value.first().id)
    }

    /** An agent this phone asks itself starts over here, and the sentence is never the answer to its question. */
    @Test fun newChatWithoutAComputer() {
        val now = System.currentTimeMillis()
        force(hub.inbox, "_chats", listOf(
            ChatItem("a", Hub.DEMO, true, "Hi", "phone"),
            ChatItem("q", Hub.DEMO, false, "Which one?", "phone", ask = AskBody("q_1", "Which one?", null, true, now + 60_000)),
        ))
        hub.sendFromPhone(Hub.DEMO, "Hey Claude, start a new chat.")
        val all = hub.items.value
        assertEquals("New chat started.", all.last().text)
        assertTrue(all.last().newChat != null && all.first { it.id == "q" }.answer == null)
        assertTrue(all.thisChat(Hub.DEMO).isEmpty())
    }

    /** An agent stands still until the answer, so a request shows whatever is open. */
    @Test fun requestsShowEverywhere() {
        chatting(); show()
        openMenu("Settings"); tap("Voice")
        val a = request("dir").copy(agent = "claude", agentName = "Claude", title = "Run a command", summary = "List files", to = emptyList(), toCount = null)
        asks(a); shot("87-request-in-settings")
        tap("Claude needs your OK"); rule.onNodeWithText("Allow").assertIsEnabled(); shot("88-request-page")
        press("Back"); shot("89-request-in-chat")
        rule.onNodeWithContentDescription("Claude: Waiting for you", substring = true).assertExists()
        hub.approvals.clear()
    }

    /** From a request to the page where the agent can be told to ask less. */
    @Test fun askLess() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription")))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"))))
        val a = Approval("1", "h", "claude-code", "Claude", "Run a command", "List files", text = "dir", expiresAt = System.currentTimeMillis() + 290_000, canAllow = true, state = "open")
        fun mode(m: String) { hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", items = listOf(a), modes = listOf(AgentModeInfo("claude-code", m, listOf("ask", "auto", "full"))))); settle() }
        mode("auto"); rule.onNodeWithText("Ask me less").assertDoesNotExist()
        mode("ask"); shot("42-ask-less")
        tap("Ask me less")
        rule.onNodeWithText("Before Claude acts").assertExists()
        hub.approvals.clear()
    }

    /** Settings, an AI's own page and the details must say the same about the computer. */
    @Test fun everyScreenAgreesOnTheComputer() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription"),
            AgentInfo("openclaw", "OpenClaw", "openclaw", "openclaw", true, "openclaw", "local"),
        ))
        show(); computer()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"))))
        openMenu("Settings")
        rule.onAllNodesWithText("Can't reach the computer").assertCountEquals(0)
        force(hub.relay, "_state", RelayState.OFFLINE); settle(); shot("24-settings-offline")
        rule.onAllNodesWithText("Can't reach the computer").onFirst().assertExists()
        tap("Developer"); tap("Connection details")
        rule.onAllNodesWithText("Can't reach the computer").onFirst().assertExists()
        press("Back"); press("Back"); tap("Devices"); rule.onNodeWithText("Can't reach the computer").assertExists()
        press("Back"); tap("Agents"); tap("OpenClaw")
        rule.onNodeWithText("Computer offline").assertExists()
        force(hub.relay, "_state", RelayState.ONLINE); settle()
        rule.onNodeWithText("OpenClaw connected").assertExists()
        force(hub.computer, "_reach", ComputerReach.SILENT); settle()
        rule.onNodeWithText("Computer offline").assertExists()
        // Its key or pairing was replaced: a new code is enough, without unlinking first.
        rule.onNodeWithText("Scan a new code").assertExists(); shot("51-computer-away")
    }

    /** The advanced view: where each AI runs, how it's signed in, and usage only where the vendor reports it. */
    @Test fun connectionDetails() {
        paired()
        force(hub, "_agents", listOf("claude", "chatgpt", "grok", "copilot").map { AgentInfo(it, it, it, it, true, it, "subscription") })
        show()
        val at = System.currentTimeMillis()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(
            SetupVendorInfo("claude", "linked", "signed in with your Claude account (max)", VendorUsage(at, listOf(UsageLimit("5-hour limit", "near", 81.5)))),
            SetupVendorInfo("chatgpt", "linked", "signed in with ChatGPT (plan usage)"),
            SetupVendorInfo("grok", "linked"),
            SetupVendorInfo("copilot", "linked", "signed in with your GitHub account", VendorUsage(at, listOf(UsageLimit("Premium requests", null, 14.0, 42.0, 300.0)))),
        )))
        settle()
        openMenu("Settings"); shot("19-settings"); tap("Developer"); shot("19-developer"); tap("Connection details"); shot("20-details")
        rule.onNodeWithText("82% used").assertExists()
        rule.onNodeWithText("42 of 300").assertExists()
        rule.onNodeWithText("ChatGPT doesn't share this with other apps.").assertExists()
        press("Back"); rule.onNodeWithText("Connection details").assertExists()
    }

    /** Two watches each show their own connection and version. */
    // Tall, so all of Settings fits: scrolling to a row never ends while the clock is held.
    @Config(qualifiers = "w411dp-h1400dp-xhdpi")
    @Test fun twoWatches() {
        paired()
        watches(watch(name = "Galaxy Watch8 Classic"), watch(WatchLink.ONLINE, "0.0.9", 0))
        show(); openMenu("Settings"); tap("Devices"); shot("31-devices-two-watches")
        rule.onNodeWithText("Connected nearby").assertExists()
        rule.onNodeWithText("Connected over the internet").assertExists()
        tap("Updates"); shot("32-updates-two-watches")
        rule.onNodeWithText("Version 0.0.9").assertExists()
        press("Back"); tap("Galaxy Watch7"); shot("33-two-watches")
        rule.onNodeWithText("Galaxy Watch8 Classic connected").assertExists()
        watches(watch(WatchLink.ONLINE)); settle(); shot("34-watch-online")
        rule.onNodeWithText("It isn't near this phone.", substring = true).assertExists()
        watches(watch(WatchLink.SILENT)); settle(); shot("35-watch-silent")
        rule.onNodeWithText("Galaxy Watch7 isn't answering").assertExists()
        watches(watch(WatchLink.LOST)); settle(); shot("36-watch-lost")
        rule.onNodeWithText("Reconnect").assertExists()
        watches(watch(), watch(WatchLink.LOST, name = "Galaxy Watch8 Classic")); settle(); shot("37-one-watch-lost")
        rule.onNodeWithText("Galaxy Watch7 connected").assertExists()
        rule.onNodeWithText("Reconnect").assertExists()
        watches(); settle()
        rule.onNodeWithText("Connect your watch").assertExists()
    }

    /** Each watch shows the buttons it has; the home button can't be changed. */
    @Config(qualifiers = "w411dp-h1100dp-xhdpi")
    @Test fun watchButtons() {
        paired()
        val name = "Galaxy Watch8 Classic"
        watches(watch(name = name))
        force(hub.watchButtons, "_all", mapOf(name to WatchButtons(listOf(
            WatchButton("home", "Top button", -30f, "Home", fixed = true),
            WatchButton("quick", "Middle button", 0f, "Samsung shortcut", ButtonActions.TALK, locked = true),
            WatchButton("back", "Bottom button", 30f, "Go back"),
            WatchButton("face1", "Middle button, one press", 0f, "Samsung workouts", ButtonActions.OPEN, locked = true, face = true),
            WatchButton("face2", "Middle button, two presses", 0f, "Samsung workouts", locked = true, face = true),
        ))))
        show(); openMenu("Settings"); tap("Devices"); tap(name); shot("40-watch-with-buttons")
        tap("Buttons"); shot("41-watch-buttons")
        // nothing to pick that wouldn't work, and no command
        rule.onNodeWithText("Middle button").assertDoesNotExist()
        tap("Top button"); rule.onNodeWithText("Bottom button").assertExists()
        tap("Bottom button"); tap("Next agent"); shot("42-pick-action")
        press("Back"); rule.onNodeWithText("Next agent").assertExists()
        // unlocked or not, that button stays in Developer
        val locked = hub.watchButtons.all.value.getValue(name).buttons
        force(hub.watchButtons, "_all", mapOf(name to WatchButtons(locked.map { it.copy(locked = false, developer = it.locked) }))); settle()
        rule.onNodeWithText("Middle button").assertDoesNotExist()
        press("Back"); rule.onNodeWithText("$name connected").assertExists()
        // out of reach: still all there, and it says so
        watches(watch(WatchLink.LOST, name = name)); settle(); shot("44-watch-away")
        rule.onNodeWithText("$name lost its connection").assertExists()
        rule.onNodeWithText("Version $versionLabel").assertExists()
        tap("Buttons"); shot("45-buttons-away")
        rule.onNodeWithText("Bottom button").assertExists()
        rule.onNodeWithText("Forget this watch").assertExists()
        // a watch with nothing to change has no button page, and can still be forgotten
        press("Back"); force(hub.watchButtons, "_all", mapOf(name to WatchButtons(listOf(WatchButton("home", "Main button", null, "Home", fixed = true))))); settle(); shot("46-no-buttons")
        rule.onNodeWithText("Buttons").assertDoesNotExist()
        rule.onNodeWithText("Forget this watch").assertExists()
    }

    /** The one button that needs a computer: a developer option, and only there for a watch that has it. */
    @Config(qualifiers = "w411dp-h1100dp-xhdpi")
    @Test fun middleButtonIsADeveloperOption() {
        paired()
        fun has(vararg b: WatchButton) { force(hub.watchButtons, "_all", mapOf("w" to WatchButtons(b.toList()))); settle() }
        val quick = WatchButton("quick", "Middle button", 0f, "Samsung shortcut", ButtonActions.TALK, locked = true, developer = true)
        val one = WatchButton("face1", "Middle button, one press", 0f, "Samsung workouts", ButtonActions.OPEN, locked = true, face = true, developer = true)
        val two = WatchButton("face2", "Middle button, two presses", 0f, "Samsung workouts", locked = true, face = true, developer = true)
        show(); openMenu("Settings"); tap("Developer")
        has(WatchButton("back", "Bottom button", 30f, "Go back"))
        rule.onNodeWithText("Watch's middle button").assertDoesNotExist()
        has(quick, one, two); tap("Watch's middle button"); shot("43-unlock")
        rule.onNodeWithText(ButtonSetup.COMMAND).assertExists()
        rule.onNodeWithText("Middle button, one press").assertDoesNotExist()
        has(quick.copy(locked = false), one.copy(locked = false), two.copy(locked = false)); shot("43-unlocked")
        rule.onNodeWithText(ButtonSetup.UNDO).assertExists()
        rule.onNodeWithText("Open OpenComs").assertExists()
        tap("Middle button, two presses"); shot("43-watch-face-action")
        rule.onNodeWithText("Next agent").assertDoesNotExist()
        tap("Open OpenComs and talk"); press("Back")
        rule.onNodeWithText("Open OpenComs and talk").assertExists()
        press("Back"); rule.onNodeWithText("Unlocked").assertExists()
    }

    /** However long the name and large the text, the title and the back button never touch. */
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    @Test fun longTitle() {
        val name = "Galaxy Watch8 Classic (85JJ)"
        paired(); watches(watch(name = name), watch(name = "Pixel Watch 5"))
        show(1.4f); openMenu("Settings"); tap("Devices"); tap(name); tap(name); shot("long-title")
        val back = rule.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val title = rule.onNodeWithText(name).getUnclippedBoundsInRoot()
        assertTrue("title starts at ${title.left}, back ends at ${back.right}", title.left >= back.right)
        assertTrue("back starts at ${back.left}", back.left >= 0.dp && back.left < 4.dp)
        // its far left still takes a tap
        rule.onNodeWithContentDescription("Back").performTouchInput { click(centerLeft + Offset(6f, 0f)) }; settle()
        rule.onNodeWithText("Pixel Watch 5").assertExists()
    }

    /** The hello sits with the watch, above its details; only Done is at the bottom. */
    @Test fun testHello() {
        paired(); show(); openMenu("Settings"); tap("Devices"); tap("Galaxy Watch7"); shot("watch-page")
        fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top
        assertTrue(top("Galaxy Watch7 connected") < top("Send a test hello"))
        assertTrue(top("Send a test hello") < top("Buttons"))
        tap("Send a test hello"); shot("watch-hello-sent")
        rule.onNodeWithText("Sent! Check your watch").assertExists()
        rule.mainClock.advanceTimeBy(6000); settle()
        rule.onNodeWithText("Send a test hello").assertExists()
    }

    /** The page looks online for a newer app, and the real answer would replace the one here. */
    private fun newerApp() {
        hub.updates.javaClass.getDeclaredField("http").apply { isAccessible = true }
            .set(hub.updates, OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build())
        val file = AppFile("https://x", "", 1)
        force(hub.updates, "_release", AppRelease("9.9.9", 1_000_000, file, file))
        force(hub.updates, "_install", Install.Idle)
    }

    private fun mayInstall(yes: Boolean) = shadowOf(ApplicationProvider.getApplicationContext<OpenComsApp>().packageManager).setCanRequestPackageInstalls(yes)

    /** Offline, so the download that started ends with this. */
    private fun assertUpdateStarted() {
        repeat(100) {
            if (hub.updates.install.value is Install.Failed) return
            Thread.sleep(20); settle()
        }
        throw AssertionError("no update started: ${hub.updates.install.value}")
    }

    /** "Update" in the menu starts it. The rest of that row opens Settings. */
    @Test fun updateFromTheMenu() {
        paired(); show(); newerApp(); mayInstall(true); settle()
        press("Menu"); menu("97-menu-update")
        tap("Settings"); rule.onNodeWithText("Update available").assertExists()
        assertEquals("only looking around starts nothing", Install.Idle, hub.updates.install.value)
        press("Back"); openMenu("Update")
        assertUpdateStarted(); settle(); shot("97-menu-update-started")
        rule.onNodeWithText("Updates").assertExists()
        press("Back"); rule.onNodeWithContentDescription("Message Claude").assertExists()
        // A problem isn't an update.
        force(hub.updates, "_release", null); force(hub.updates, "_install", Install.Idle)
        watches(watch(version = "9.9.9", build = 1_000_000)); settle()
        press("Menu"); rule.onNodeWithText("Update").assertDoesNotExist()
        tap("Check"); rule.onNodeWithText("Updates").assertExists()
        assertEquals(Install.Idle, hub.updates.install.value)
    }

    /** Android asks once on a page of its own. After a yes there, nobody has to press again. */
    @Test fun updateGoesOnAfterAndroidsQuestion() {
        paired(); newerApp(); mayInstall(false)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        rule.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { OpenComsTheme { UpdateScreen(hub, {}, now = true) } } }
        settle()
        val shadow = shadowOf(ApplicationProvider.getApplicationContext<OpenComsApp>())
        assertTrue(generateSequence { shadow.nextStartedActivity }.any { it.action == android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES })
        assertEquals(Install.Idle, hub.updates.install.value)
        fun backFromAndroid() { rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED; owner.lifecycle.currentState = Lifecycle.State.RESUMED }; settle() }
        backFromAndroid(); assertEquals("a no stays a no", Install.Idle, hub.updates.install.value)
        tap("Update phone"); mayInstall(true); backFromAndroid()
        assertUpdateStarted()
        force(hub.updates, "_install", Install.Idle)
    }

    @Test fun updates() {
        newerApp()
        paired(); show()
        watches(watch(version = "0.0.9", build = 0))
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.1.2", "DESKTOP-1", update = SetupUpdate("waiting", "0.1.3")))
        settle(); shot("21-home-update")
        openMenu("Settings")
        rule.onNodeWithText("Update available").assertExists()
        tap("Updates"); shot("22-updates")
        rule.onNodeWithText("Update phone").assertExists()
        rule.onNodeWithText("Update computer now").assertExists()
        force(hub.updates, "_install", Install.Downloading(0.4f)); settle(); shot("23-downloading")
        rule.onNodeWithText("Downloading… 40%").assertExists()
        // everything newest: nothing to press
        force(hub.updates, "_install", Install.Idle)
        force(hub.updates, "_release", null)
        watches(watch())
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.1.3", "DESKTOP-1", update = SetupUpdate("current")))
        settle(); shot("24-up-to-date")
        rule.onNodeWithText("Update phone").assertDoesNotExist()
        rule.onNodeWithText("Update computer now").assertDoesNotExist()
        force(hub.computer, "_reach", ComputerReach.OLD); settle(); shot("25-old-computer")
        rule.onNodeWithText("npx opencoms@latest").assertExists()
        rule.onNodeWithText("npx.cmd opencoms@latest").assertExists()
    }

    @Test fun home() {
        paired(); show()
        rule.onNodeWithContentDescription("Menu").assertExists()
        rule.onNodeWithText(versionLabel, substring = true).assertDoesNotExist()
        shot("7-home")
        openMenu("Settings"); shot("9-settings")
        // Short: everything fits without scrolling, and nothing technical is on it.
        for (row in listOf("Agents", "Voice", "Calls and messages", "Devices", "Recorder", "Privacy", "Developer")) rule.onNodeWithText(row).assertIsDisplayed()
        for (row in listOf("Debug log", "Connection details", "Run setup again", "Updates")) rule.onNodeWithText(row).assertDoesNotExist()
        tap("Devices"); shot("9-devices")
        rule.onNodeWithText("Version $versionLabel").assertExists()
        tap("Galaxy Watch7"); shot("10-watch")
        press("Back"); press("Back"); tap("Developer"); rule.onNodeWithText("Run setup again").assertExists()
        press("Back"); tap("Agents"); shot("9-agents")
        tap("Claude"); shot("11-connected")
        press("Back"); rule.onNodeWithText("Add an agent").assertExists()
    }

    @Test fun chat() {
        chatting(); show(); shot("8-chat")
        tap("ChatGPT")
        rule.onNodeWithText("What's left on my calendar today?").assertDoesNotExist()
    }

    /** The computer's raw error becomes a cause and steps; its own words stay behind "Details". */
    @Test fun errorSaysWhatToDo() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("grok-build", "Grok", "grok", "grok", true, "grok", "subscription")))
        force(hub.inbox, "_chats", listOf(ChatItem("a", "pc:grok-build", true, "Any news about the launch?", "phone")))
        show()
        val raw = "Grok failed (exit 1): Hooks loaded with 6 errors. See /hooks or grok inspect.\nError: You've hit your usage limit: Premium gives you more Agent usage, plus Grok Bot, Grok, and X."
        hub.onRelayEnvelope(Envelope.make(Types.STATUS, StatusBody("error", raw, ref = "a"), from = Senders.BRIDGE, agent = "grok-build"))
        hub.onRelayEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply("<<<sad>>>I couldn't do that. $raw", replyTo = "a"), from = Senders.BRIDGE, agent = "grok-build"))
        settle(); shot("46-error")
        assertNull("errors are never read aloud", hub.tts.playing.value)
        rule.onNodeWithText("Play").assertDoesNotExist()
        rule.onNodeWithText("Grok says you've hit your usage limit.").assertExists()
        rule.onNodeWithText("Check that Grok is linked with the account that has your plan.").assertExists()
        rule.onAllNodesWithText("Hooks loaded", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Premium gives you", substring = true).assertCountEquals(0)
        tap("Details"); shot("47-error-details")
        rule.onNodeWithText("You've hit your usage limit: Premium gives you more", substring = true).assertExists()
    }

    /** Copilot hands its errors over as answers. No status says so. */
    @Test fun errorThatCameAsAnAnswer() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("copilot", "Copilot", "copilot", "copilot", true, "copilot", "subscription")))
        force(hub.inbox, "_chats", listOf(ChatItem("a", "pc:copilot", true, "What changed in the repo today?", "phone")))
        show()
        val raw = "Error: Access denied by policy settings. Your Copilot CLI policy setting may be preventing access."
        hub.onRelayEnvelope(Envelope.make(Types.MSG_AGENT_PART, dev.opencoms.protocol.MsgAgentPartBody("a", 0, "Error: Access denied by policy settings."), from = Senders.BRIDGE, agent = "copilot"))
        settle()
        rule.onAllNodesWithText("policy", substring = true).assertCountEquals(0)
        hub.onRelayEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply(raw, replyTo = "a"), from = Senders.BRIDGE, agent = "copilot"))
        settle(); shot("48-error-copilot")
        val item = hub.items.value.last()
        assertEquals("", item.reply!!.spoken)
        assertNull(hub.tts.playing.value)
        rule.onNodeWithText("GitHub is blocking Copilot for this account.").assertExists()
        rule.onNodeWithText("Open Copilot settings").assertExists()
        rule.onAllNodesWithText("may be preventing", substring = true).assertCountEquals(0)
    }

    @Test fun errorsWithTheirButton() {
        paired()
        force(hub, "_agents", listOf(AgentInfo("kimi", "Kimi Code", "kimi", "kimi", true, "kimi", "subscription")))
        fun error(id: String, raw: String): ChatItem {
            val p = Problems.of("kimi", "Kimi Code", raw).reply(id)
            return ChatItem("$id-e", "pc:kimi", false, p.text, "computer", reply = p, problem = Problems.tidy(raw))
        }
        force(hub.inbox, "_chats", listOf(
            ChatItem("a", "pc:kimi", true, "Is the server up?", "phone"),
            error("a", "Kimi Code failed: Your current subscription does not have access to Kimi Code right now. Upgrade your plan"),
            ChatItem("b", "pc:kimi", true, "And now?", "phone"),
            error("b", "Kimi Code took longer than 3600s"),
        ))
        show(); shot("49-error-buttons")
        rule.onNodeWithText("Your Kimi Code plan doesn't include this.").assertExists()
        rule.onNodeWithText("Send your message again.").assertDoesNotExist()
        rule.onNodeWithText("Try again").assertExists()
        tap("Kimi Code settings")
        rule.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test fun reportAnAnswer() {
        chatting(); show()
        rule.onAllNodesWithText("Report").assertCountEquals(1)
        tap("Report"); shot("60-report")
        rule.onNodeWithText("Send report").assertIsNotEnabled()
        tap("Harmful or dangerous")
        rule.onNodeWithText("Send report").assertIsEnabled()
        press("Back")
        rule.onNodeWithText("Send report").assertDoesNotExist()
    }

    @Test fun deleteAllChats() {
        chatting(); show()
        openMenu("Settings")
        tap("Privacy")
        tap("Delete all chats"); shot("61-delete-chats")
        tap("Keep them")
        rule.onNodeWithText("Delete every message?").assertDoesNotExist()
        tap("Delete all chats"); tap("Delete")
        // Another thread deletes them, so the screen hears of it in real time, not the test clock's.
        rule.waitUntil(10_000) {
            rule.mainClock.advanceTimeByFrame()
            rule.onAllNodesWithText("No chats on this phone").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(hub.items.value.isEmpty())
    }

    @Test fun debugLog() {
        paired(); show()
        openMenu("Settings"); tap("Developer")
        tap("Debug log"); shot("70-debug-log-off")
        rule.onNodeWithText("Send my settings").assertIsEnabled()
        tap("Keep a log"); shot("71-debug-log-on")
        rule.onNodeWithText("Send the log").assertIsEnabled()
        tap("Keep a log")
        assertFalse(hub.debug.on.value)
    }

    private var next = 0
    private fun attachment(kind: String, name: String, mime: String, w: Int? = null, h: Int? = null, write: (java.io.File) -> Unit): Attachment {
        val id = "01JFAAAAAAAAAAAAAAAAAAAAG" + next++
        val f = hub.files.shelf.place(id, name).also(write)
        hub.files.shelf.offered(id)
        for (side in listOf(TILE_PX, FULL_PX)) if (kind == "image") assertTrue(name, Pictures.load(f, side) != null)
        return Attachment(kind, id = id, name = name, mime = mime, size = f.length(), width = w, height = h)
    }

    /** Hills at sunset. */
    private fun scenery(name: String, w: Int, h: Int, sky: Int) = attachment("image", name, "image/jpeg", w, h) { f ->
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(sky)
        p.color = 0xFFFFE0A3.toInt(); c.drawCircle(w * 0.7f, h * 0.45f, h * 0.12f, p)
        p.color = 0xFF3F5E5A.toInt(); c.drawCircle(w * 0.2f, h * 1.25f, h * 0.7f, p)
        p.color = 0xFF2B4441.toInt(); c.drawCircle(w * 0.85f, h * 1.4f, h * 0.75f, p)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun takingFiles() {
        paired()
        force(hub, "_agents", listOf(
            AgentInfo("claude", "Claude", "claude", "claude", true, "claude", "subscription", takes = listOf("image", "file")),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
        ))
    }

    private fun answer(md: String, vararg files: Attachment, id: String) = ChatItem(
        id, "pc:claude", false, md, "computer", attachments = files.toList(),
        reply = MsgAgentBody(md, listOf(Segment("Here you go.")), summary = "Here you go."),
    )

    @Test fun picturesAndFiles() {
        takingFiles()
        val plan = "# Watering plan\n\n- **Fern**: twice a week\n- **Cactus**: once a month\n\n> Less in winter."
        val doc = attachment("file", "watering-plan.md", "text/markdown") { it.writeText(plan) }
        val far = Attachment("file", id = "01JFAAAAAAAAAAAAAAAAAAAAGZ", name = "a-year-of-photos.zip", mime = "application/zip", size = 21L * 1024 * 1024)
        force(hub.inbox, "_chats", listOf(
            ChatItem("a", "pc:claude", true, "Where is this?", "phone", attachments = listOf(scenery("hills.jpg", 1200, 800, 0xFFE58F65.toInt()))),
            answer("Here are two like it.", scenery("one.jpg", 800, 800, 0xFF7FA6C9.toInt()), scenery("two.jpg", 800, 800, 0xFFB79AC8.toInt()), doc, far, id = "b"),
        ))
        show(); shot("40-pictures")
        press("Add picture or file"); shot("41-add")
        rule.onNodeWithText("Camera").assertExists()
        press("Add picture or file")
        force(hub.files, "_drafts", mapOf("pc:claude" to listOf(Draft("d1", listOf(scenery("three.jpg", 800, 600, 0xFFD9A0A0.toInt()))), Draft("d2", listOf(doc)), Draft("d3"))))
        settle(); shot("42-picked")
        press("Remove three.jpg")
        assertTrue(hub.files.drafts.value.getValue("pc:claude").map { it.key } == listOf("d2", "d3"))
        press("hills.jpg"); shot("43-picture-open")
        press("Close")
        rule.onNodeWithText("Where is this?").assertExists()
        tap("watering-plan.md"); shot("44-document-open")
        rule.onNodeWithText("Watering plan").assertExists()
        press("Close")
        // an AI that takes only text has no button for files
        tap("ChatGPT")
        rule.onNodeWithContentDescription("Add picture or file").assertDoesNotExist()
    }

    @Test fun formattedAnswer() {
        takingFiles()
        force(hub.inbox, "_chats", listOf(
            answer("## Two good ones\nBoth are **under $300** and [well reviewed](https://example.com).\n\n| Model | Price | Battery |\n|---|---|---|\n| Pixel Buds | $229 | 11 h |\n| Galaxy Buds | $249 | 7 h |\n\n1. Try them on\n2. Keep the *receipt*\n\n```\nnpx opencoms\n```", id = "b"),
        ))
        show(); shot("45-formatted")
        rule.onNodeWithText("Two good ones").assertExists()
        rule.onAllNodesWithText("**", substring = true).assertCountEquals(0)
        force(hub.inbox, "_chats", listOf(answer("Friday at 3:00 or 4:30. Which one?\n\n[3:00](reply:) [4:30](reply:)\n[Dr. Lee](tel:+15550100) [Corner Bakery](geo:0,0?q=Corner%20Bakery%2C%20Main%20St)", id = "c")))
        settle(); shot("46-buttons"); rule.onNodeWithText("+15550100").assertExists()
    }

    @Test fun inbox() {
        paired()
        show(); openMenu("Inbox"); rule.onNodeWithText("No messages").assertExists(); shot("31-inbox-empty")
        press("Back")
        hub.inbox.add(ChatItem("a", "pc:claude", false, "Here's the short version of that article.", "computer"))
        hub.inbox.add(ChatItem("b", "pc:chatgpt", false, "I found three. The 2019 is the best deal.", "computer"), unread = true)
        settle(); shot("32-home-new-message")
        val now = System.currentTimeMillis()
        val day = 24 * 3_600_000L
        fun left(id: String, agent: String, text: String, kind: InboxKind, ago: Long, unread: Boolean, ask: AskBody? = null) =
            hub.inbox.add(ChatItem(id, agent, false, text, "computer", ts = now - ago, kind = kind, reply = Emotions.reply(text), ask = ask, askedBy = "mcp:claude"), unread)
        left("c", "pc:claude", "The report is ready. I checked **all 14 pages** and fixed the two broken charts.", InboxKind.TASK_DONE, day, false)
        left("d", "pc:mcp:openclaw", "Backups ran fine this week.", InboxKind.NOTE, 3 * day, false)
        left("e", "pc:claude", "The hotel wants an answer today. Should I book it?", InboxKind.QUESTION, 0, true, AskBody("q_1", "The hotel wants an answer today. Should I book it?", listOf("Book it", "Not yet"), false, now + day))
        settle(); openMenu("Inbox"); shot("33-inbox")
        rule.onNodeWithText("Here's the short version of that article.").assertDoesNotExist()
        // One tap reads it, and only it.
        tap("I found three. The 2019 is the best deal."); shot("34-inbox-message")
        assertTrue(hub.inbox.items.value.filter { !it.read }.map { it.id } == listOf("e"))
        press("Back")
        tap("The hotel wants an answer today. Should I book it?"); shot("35-inbox-question")
        tap("Not yet") // no relay here, so it can't be sent
        rule.onNodeWithText("Not sent. Try again.").assertExists()
        tap("Delete")
        rule.onNodeWithText("The hotel wants an answer today. Should I book it?").assertDoesNotExist()
        tap("I found three. The 2019 is the best deal."); tap("Reply")
        rule.onNodeWithText("Message ChatGPT").assertExists()
    }

    /** The address appears only when asked for, and a new one takes its place. */
    @Test fun alwaysOnAgents() {
        paired()
        show(); openMenu("Settings"); tap("Agents"); tap("Add an agent")
        rule.onNodeWithText("Let it message you first").assertDoesNotExist()
        press("Back"); press("Back"); tap("Developer"); tap("Other chats"); tap("Grok Bot"); shot("61-reach")
        rule.onNodeWithText("Not tested yet").assertExists()
        tap("Show address") // no relay here
        rule.waitUntil(10_000) { settle(); rule.onAllNodesWithText("Connect your computer first.").fetchSemanticsNodes().isNotEmpty() }
    }

    /** What an agent may do by itself is on its own page. */
    @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    @Test fun messagesFirst() {
        paired()
        fun now(claude: Boolean, note: String? = null) {
            hub.computer.onState(SetupStateBody(
                "s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"), SetupVendorInfo("chatgpt", "linked", plan = "Plus")),
                reach = SetupReach(claude, note = note, tools = listOf(ReachTool("claude", claude), ReachTool("chatgpt", false))),
            ))
            settle()
        }
        now(false)
        show(); openMenu("Settings"); tap("Agents"); tap("Claude"); now(false)
        rule.bring(rule.onNodeWithText("Let it message you first")); shot("91-messages-first")
        tap("From DESKTOP-1")
        assertEquals(true, hub.computer.state.value?.reach?.tools?.first { it.vendor == "claude" }?.on)
        now(false, "Claude Code: couldn't connect"); rule.onNodeWithText("Claude Code: couldn't connect").assertExists()
        now(true); rule.onNodeWithText("Works in new chats there").assertExists()
        tap("Let it ring you"); assertTrue("pc:claude" in hub.urgent.allowed.value)
        hub.connectors.wrote("claude", 1_798_560_000_000); settle(); shot("92-messages-first-on")
        tap("From Claude Duet and scheduled tasks"); shot("93-reach-connected")
        rule.onNodeWithText("Connected").assertExists(); rule.onNodeWithText("Send a test message").assertExists()
        press("Back"); press("Back"); tap("ChatGPT"); now(true)
        rule.bring(rule.onNodeWithText("Not with your Plus plan")); shot("94-messages-first-chatgpt")
        hub.connectors.clear()
    }

    /** An agent without a key gets in only with the person's yes, and can be removed alone. */
    @Test fun signIn() {
        paired()
        val ask = SignInRequest("r1", "Claude", "claude.ai", 1_798_560_000_000)
        val url = "https://relay.example/mcp/p_1"
        fun now(l: SignInList?) { force(hub.signIns, "_list", l); settle() }
        show(); now(SignInList(url, listOf(ask))); shot("97-sign-in")
        rule.onNodeWithText("Claude wants to connect").assertExists()
        // Allow does nothing before the whole number is there.
        val field = rule.onNodeWithContentDescription("Number from your browser")
        rule.onNodeWithText("Allow").assertIsNotEnabled()
        field.performTextInput("48x2"); settle(); rule.onNodeWithText("Allow").assertIsNotEnabled()
        field.performTextInput("7"); settle(); rule.onNodeWithText("Allow").assertIsEnabled(); shot("97-sign-in-typed")
        now(SignInList(url)); rule.onNodeWithText("Claude wants to connect").assertDoesNotExist()
        openMenu("Settings"); tap("Developer"); tap("Other chats"); tap("Claude Duet and scheduled tasks"); shot("98-reach-sign-in")
        rule.onNodeWithText("Choose OAuth, then Add, then Connect.").assertExists()
        tap("Show address"); rule.onNodeWithText(url).assertExists(); rule.onNodeWithText("Replace address").assertDoesNotExist()
        now(SignInList(url, connections = listOf(SignedIn("c1", "Claude", "claude.ai", 1, 1), SignedIn("c2", "Cursor", "a program on your computer", 1, 1))))
        rule.onNodeWithText("Connected").assertExists(); shot("99-reach-signed-in")
        press("Back"); rule.bring(rule.onNodeWithText("Cursor")); shot("99-other-chats-allowed")
        now(null)
    }

    /** A wrong number says so and is typed again. */
    @Test fun signInWrongNumber() {
        val typed = mutableListOf<String?>()
        rule.setContent { OpenComsTheme { SignInAsk(SignInRequest("r1", "Claude", "claude.ai", 1_798_560_000_000)) { typed += it; if (it == null) null else WrongNumber() } } }
        rule.onNodeWithContentDescription("Number from your browser").performTextInput("1111"); settle()
        tap("Allow"); shot("97-sign-in-wrong-number")
        rule.onNodeWithText("That's not the number. Look again in your browser.").assertExists()
        rule.onNodeWithText("Allow").assertIsNotEnabled()
        tap("Don't allow")
        assertEquals(listOf("1111", null), typed)
    }

    /** An agent that stands still comes first, and the sign-in is there again after it. */
    @Test fun signInAndRequest() {
        claws(); show()
        force(hub.signIns, "_list", SignInList("https://relay.example/mcp/p_1", listOf(SignInRequest("r1", "Claude", "claude.ai", 1_798_560_000_000))))
        asks(request("Hi Sam, are we still on for Saturday at 9?")); shot("97-sign-in-and-request")
        rule.onNodeWithText("Claude wants to connect").assertExists()
        rule.onAllNodesWithText("Mail needs your OK").onLast().performClick(); settle()
        rule.onNodeWithText("Claude wants to connect").assertDoesNotExist()
        rule.onNodeWithText("To: sam@example.com").assertExists()
        asks(null); rule.onNodeWithText("Claude wants to connect").assertExists()
        force(hub.signIns, "_list", null as SignInList?)
    }

    /** A connector can't be looked up, so the first message from it is the proof. */
    @Test fun testConnector() {
        val opened = mutableListOf<String>()
        var heard by mutableStateOf<Long?>(null)
        rule.setContent { OpenComsTheme { ReachScreen(Reach.byId("claude"), { Result.success("https://relay.example/mcp/p_1/secret") }, {}, heard = heard, tried = true) { _, url -> opened += url } } }
        settle(); shot("95-reach-test")
        tap("Test it"); shot("96-reach-waiting")
        assertTrue(opened.single().startsWith("https://claude.ai/new?q=Send%20me%20a%20test%20message"))
        rule.onNodeWithText("Waiting for its message…").assertExists()
        heard = 1_798_560_000_000; settle()
        rule.onNodeWithText("Connected").assertExists()
        rule.onNodeWithText("Waiting for its message…").assertDoesNotExist()
    }

    @Test fun agentAddress() {
        val asked = mutableListOf<Boolean>()
        rule.setContent {
            OpenComsTheme {
                ReachScreen(Reach.byId("openclaw"), { renew -> asked += renew; Result.success("https://relay.example/mcp/p_1/" + if (renew) "new" else "old") }, {})
            }
        }
        settle()
        rule.onNodeWithText("relay.example", substring = true).assertDoesNotExist()
        tap("Show command"); shot("62-reach-address")
        rule.onNodeWithText("--url https://relay.example/mcp/p_1/old", substring = true).assertExists()
        tap("Replace address"); shot("63-reach-replace")
        assertTrue(asked == listOf(false))
        tap("Replace")
        rule.onNodeWithText("--url https://relay.example/mcp/p_1/new", substring = true).assertExists()
        rule.onNodeWithText("p_1/old", substring = true).assertDoesNotExist()
        assertTrue(asked == listOf(false, true))
    }

    @Test fun urgentCalls() {
        paired()
        show(); openMenu("Settings"); tap("Calls and messages")
        rule.onNodeWithText("Claude Duet and scheduled tasks").assertDoesNotExist()
        tap("Claude"); shot("50-calls")
        assertTrue(hub.urgent.allowed.value == setOf("pc:claude"))
    }

    /** One choice for all agents. It's told to the watch and still there next time. */
    @Test fun watchAlerts() {
        paired()
        show(); openMenu("Settings"); tap("Calls and messages")
        assertEquals(Alerts.LOOK, hub.watchAlerts.how.value)
        tap("Buzz, then speak"); assertEquals(Alerts.SPEAK, hub.watchAlerts.how.value)
        tap("Buzz only"); shot("90-watch-alerts")
        assertEquals(Alerts.BUZZ, WatchAlerts(ApplicationProvider.getApplicationContext(), kotlinx.coroutines.MainScope()).how.value)
    }

    /** The one line that says how it is with the agents and the devices. */
    @Test fun settingsLines() {
        fun row(v: Vendor, trouble: String? = null) = AgentLine(v, trouble)
        assertEquals("Add your first", agentsLine(emptyList()))
        assertEquals("Claude, ChatGPT, Grok", agentsLine(listOf(row(Vendors.claude), row(Vendors.chatgpt), row(Vendors.grok))))
        assertEquals("Claude, ChatGPT and 2 more", agentsLine(listOf(row(Vendors.claude), row(Vendors.chatgpt), row(Vendors.grok), row(Vendors.gemini))))
        assertEquals("Grok: Signed out", agentsLine(listOf(row(Vendors.claude), row(Vendors.grok, "Signed out"))))
        assertEquals("Can't reach the computer", agentsLine(listOf(row(Vendors.claude, "Can't reach the computer"), row(Vendors.grok, "Can't reach the computer"))))
        assertEquals("2 need a look", agentsLine(listOf(row(Vendors.claude, "Signed out"), row(Vendors.grok, "Not installed"))))
        assertEquals("Connect your watch and computer", devicesLine(emptyList(), null))
        assertEquals("Galaxy Watch7, DESKTOP-1", devicesLine(listOf(watch(), watch(WatchLink.LOST)), "DESKTOP-1"))
    }

    /** One switch for the agents' other windows on the computer. */
    @Test fun otherChats() {
        paired()
        fun now(r: SetupReach) { hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", reach = r)); settle() }
        now(SetupReach(false))
        show(); openMenu("Settings"); tap("Developer"); tap("Other chats"); now(SetupReach(false))
        rule.onNodeWithText("Chats on DESKTOP-1").assertExists(); shot("56-other-chats-off")
        tap("Chats on DESKTOP-1"); rule.onNodeWithText("Connecting…").assertExists()
        now(SetupReach(true, listOf("Claude Code", "Codex and the ChatGPT desktop app", "Copilot CLI"))); shot("57-other-chats-on")
        now(SetupReach(true, listOf("Claude Code"), "Grok Build: couldn't connect"))
        rule.onNodeWithText("Grok Build: couldn't connect").assertExists()
    }

    /** The vendor takes the address only on its own page, so the computer opens that and has it ready to paste. */
    @Test fun openOnTheComputer() {
        val opened = mutableListOf<String>()
        var note by mutableStateOf<String?>(null)
        val seen = mutableListOf<String>()
        rule.setContent {
            OpenComsTheme {
                ReachScreen(Reach.byId("chatgpt"), { Result.success("https://relay.example/mcp/p_1/secret") }, {}, OnComputer("DESKTOP-1", note, "https://desktop-1.example/") { opened += it }) { _, url -> seen += url }
            }
        }
        settle(); shot("67-reach-chatgpt")
        tap("Open on DESKTOP-1"); assertTrue(opened == listOf("chatgpt"))
        // Once is enough: a second tap would open it twice there.
        rule.onNodeWithText("Open on DESKTOP-1").assertDoesNotExist(); shot("68-reach-opened")
        tap("See DESKTOP-1's screen"); assertTrue(seen == listOf("https://desktop-1.example/"))
        note = "This computer couldn't copy the address. Copy it on the phone instead."; settle()
        rule.onNodeWithText("couldn't copy", substring = true).assertExists()
        tap("Show address"); rule.onNodeWithText("https://relay.example/mcp/p_1/secret").assertExists()
    }

    /** One Claude: what it wrote somewhere else says so, and is answered there only after a tap on Reply. */
    @Test fun oneChatPerAgent() {
        paired()
        force(hub.urgent, "_asked", false)
        fun wrote(id: String, text: String, via: String?) =
            hub.inbox.add(ChatItem(id, "pc:claude", false, text, "computer", reply = Emotions.reply(text), kind = InboxKind.NOTE, askedBy = via?.let { "mcp:claude" }, via = via), unread = via != null)
        wrote("a", "The report is ready.", null)
        wrote("b", "Two of your meetings on Friday clash. Shall I move one?", "Duet")
        show(); rule.onNodeWithText("May your agents ring you?").assertExists()
        rule.onNodeWithText("From Duet").assertExists(); rule.onNodeWithText("Reply to Duet").assertDoesNotExist()
        rule.onNodeWithText("Message Claude").assertExists(); shot("36-from-duet")
        tap("Reply"); rule.onNodeWithText("Reply to Duet").assertExists(); shot("36-reply-to-duet")
        press("Don't reply to it"); rule.onNodeWithText("Reply to Duet").assertDoesNotExist()
        openMenu("Inbox"); rule.onNodeWithText("Claude · Duet").assertExists(); shot("37-inbox-duet")
        tap("Two of your meetings on Friday clash. Shall I move one?"); tap("Reply")
        rule.onNodeWithText("Reply to Duet").assertExists()
        press("Don't reply to it")
        wrote("c", "The backup is done.", Hub.ELSEWHERE); settle()
        rule.onNodeWithText("From Claude outside this chat").assertExists(); shot("36-from-outside")
        press("Dismiss"); rule.onNodeWithText("May your agents ring you?").assertDoesNotExist()
        assertTrue(hub.urgent.asked.value)
    }

    /** Before anything is said, it's clear who will hear it. */
    @Test fun talkingToDuet() {
        val claude = Hub.Contact("pc:claude", "Claude", "claude", "")
        rule.setContent { OpenComsTheme { TalkScreen(claude, "idle", "Two of your meetings on Friday clash. Shall I move one?", null, hub.dictation, {}, {}, {}, {}, to = "Duet") } }
        rule.onNodeWithText("Tap to talk to Duet").assertExists(); shot("38-talk-to-duet")
    }

    /** Claude's own link opens its form filled in, without showing the address here. */
    @Test fun connectClaude() {
        val opened = mutableListOf<String>()
        rule.setContent { OpenComsTheme { ReachScreen(Reach.byId("claude"), { Result.success("https://relay.example/mcp/p_1/secret") }, {}) { _, url -> opened += url } } }
        settle(); shot("64-reach-claude")
        tap("Connect")
        assertTrue(opened == listOf("https://claude.ai/customize/connectors?modal=add-custom-connector&connectorName=OpenComs&connectorUrl=https%3A%2F%2Frelay.example%2Fmcp%2Fp_1%2Fsecret"))
        rule.onNodeWithText("relay.example", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Test it").assertExists()
        tap("Connect again"); tap("Show address"); rule.onNodeWithText("https://relay.example/mcp/p_1/secret").assertExists()
    }

    @Test fun urgentCall() {
        rule.setContent { OpenComsTheme { UrgentScreen("openclaw", "Scout", "The server is down", {}, {}) } }
        shot("51-urgent-call")
        rule.onNodeWithText("Answer").assertExists()
    }

    /** A page an agent built, in its chat, filled in and sent back as words. */
    @Test fun builtScreen() {
        paired()
        val r = answerOf("Shall I book it?\n```screen\n# Dinner\n[Guests](number:4?min=1&max=12&unit=people)\n[At](time:19:00)\n[Table](pick:Inside | Outside)\n- [ ] High chair\n[Seats taken](progress:60)\n[Book it](reply:) [Not now](reply:)\n```", "a", screens = true)
        force(hub.inbox, "_chats", listOf(ChatItem("a", "pc:claude", true, "Dinner tonight?", "phone"), ChatItem("b", "pc:claude", false, r.text, "computer", reply = r)))
        show(); shot("100-screen")
        press("Guests: more"); press("Guests: more"); tap("Outside"); tap("High chair")
        rule.onNodeWithText("6 people").assertExists(); shot("101-screen-filled")
        tap("Book it")
        assertEquals("Guests: 6 people\nAt: 7:00 PM\nTable: Outside\n☑ High chair\nBook it", hub.items.value.last { it.fromUser }.text)
    }

    /** Every agent's screens are in its own color. */
    private fun inColor(name: String) {
        val kind = name.lowercase()
        paired()
        force(hub, "_agents", listOf(AgentInfo(kind, name, kind, kind, true, kind, "subscription")))
        val r = answerOf("Shall I book it?\n```screen\n# Dinner\n[Guests](number:4?min=1&max=12&unit=people)\n[Table](pick:Inside | Outside)\n- [x] High chair\n[Seats taken](progress:60)\n[Book it](reply:) [Not now](reply:)\n```", "a", screens = true)
        force(hub.inbox, "_chats", listOf(ChatItem("a", "pc:$kind", true, "Dinner tonight?", "phone"), ChatItem("b", "pc:$kind", false, r.text, "computer", reply = r)))
        show(); rule.onNodeWithText("4 people").assertExists(); shot("104-color-$kind")
    }
    @Test fun colorOfChatGpt() = inColor("ChatGPT")
    @Test fun colorOfGrok() = inColor("Grok")
    @Test fun colorOfGemini() = inColor("Gemini")
    @Test fun colorOfCopilot() = inColor("Copilot")
    @Test fun colorOfOpenClaw() = inColor("OpenClaw")

    /** A long job says how far it is and can be ended. */
    @Test fun jobToStop() {
        chatting()
        force(hub, "_doing", mapOf("pc:claude" to Hub.Doing("running tests", System.currentTimeMillis() - 83_000, "c", dev.opencoms.protocol.Progress(3, 5))))
        show(); rule.onNodeWithContentDescription("Claude: Step 4 of 5", substring = true).assertExists(); rule.onNodeWithText("Stop").assertExists(); shot("102-job")
    }

    @Test fun screensSwitch() {
        var on by mutableStateOf(false)
        rule.setContent { OpenComsTheme { Page({}) { ScreensChoice(on, picture = true) { on = it }; ScreensChoice(!on, picture = false) {} } } }
        settle(); shot("103-screens-switch")
        rule.onAllNodesWithText("Interactive screens").onFirst().performClick(); settle(); assertTrue(on)
    }

    /** Samsung's larger text setting on a narrow phone. */
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    @Test fun largeText() {
        chatting(); show(1.4f); shot("large-chat")
        openMenu("Settings"); shot("large-settings")
    }

    private companion object {
        /** How the computer's note starts (packages/bridge/src/note.ts). */
        const val BRIDGE_NOTE = "You are talking with the user through OpenComs, an app on their phone and smartwatch. Use all your tools and do the work as fully as you would at a desk; only the way you report changes.\n\n" +
            "Start every reply with one or two plain sentences that hold the result. Only these are read aloud. Markdown may follow, with tables of up to 3 columns.\n" +
            "If the message ends with [watch], they spoke into their watch: 1 to 3 short spoken sentences, about 40 words, no more unless it helps. Don't mention [watch]."
    }
}
