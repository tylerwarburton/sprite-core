package dev.opencoms.phone

import android.graphics.Bitmap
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
import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.ModelsStateBody
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.Segment
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId

/**
 * The app's screens for the store listing: made-up chats, once with the real logos and once with letters, sharp enough to enlarge.
 * marketing/store puts them on their backgrounds with a line of text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
open class StorePicturesTest {
    /** Contests, and stores before a logo's owner said yes, get letters instead. */
    protected open val letters = false
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val hub get() = app.hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> force(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    @Before fun setUp() {
        rule.mainClock.autoAdvance = false
        Brands.lettersOnly = letters
        FakeKeyStore.install()
        force(VoiceCenter.get(app), "_settings", VoiceSettings(keys = mapOf("elevenlabs" to "sk_test"), elevenOn = true, elevenVoices = listOf(ElevenVoice("a", "Darian"))))
        force(hub.relay, "_state", RelayState.ONLINE)
        force(hub, "_onboarded", true)
        hub.urgent.questionSeen()
        force(hub.watches, "_all", listOf(Watch("w", "My watch", WatchLink.NEARBY, WatchVersion.Is(AboutBody(versionLabel, BuildConfig.BUILD)))))
        force(hub, "_agents", listOf(
            AgentInfo("claude-code", "Claude", "claude", "claude-code", true, "claude", "subscription", takes = listOf("image", "file")),
            AgentInfo("chatgpt", "ChatGPT", "chatgpt", "chatgpt", true, "chatgpt", "subscription"),
            AgentInfo("grok-build", "Grok", "grok", "grok", true, "grok", "subscription"),
            AgentInfo("openclaw", "OpenClaw", "openclaw", "openclaw", true, "openclaw", "local"),
        ))
    }

    @After fun reset() {
        Brands.lettersOnly = false
        force(VoiceCenter.get(app), "_settings", VoiceSettings())
        hub.approvals.clear()
        hub.models.clear()
    }

    private fun settle() { repeat(3) { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() } }
    private fun show() { rule.setContent { OpenComsTheme { PhoneRoot(hub, null) {} } }; settle() }
    /** An agent at the top of the chat that isn't chosen has no words, only its logo. */
    private fun tap(text: String) {
        val all = rule.onAllNodesWithText(text).takeIf { it.fetchSemanticsNodes().isNotEmpty() } ?: rule.onAllNodesWithContentDescription(text)
        rule.bring(all.onFirst()).performClick(); settle()
    }
    private fun press(label: String) { rule.onNodeWithContentDescription(label, substring = true).performClick(); settle() }
    private fun shot(name: String) = rule.onRoot().captureRoboImage("build/shots/${if (letters) "letters" else "store"}-phone-$name.png")

    private fun at(hour: Int, minute: Int, daysAgo: Long = 0) =
        LocalDate.now().minusDays(daysAgo).atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private var next = 0
    private fun said(agent: String, text: String, from: String = "phone", files: List<Attachment> = emptyList()) =
        ChatItem("s${next++}", "pc:$agent", true, text, from, attachments = files)
    private fun answer(agent: String, text: String, files: List<Attachment> = emptyList()): ChatItem {
        val r = Emotions.reply(text)
        return ChatItem("s${next++}", "pc:$agent", false, r.text, "computer", reply = r, attachments = files)
    }

    /** With a table or other formatting, which a spoken reply doesn't keep. */
    private fun written(agent: String, md: String) =
        ChatItem("s${next++}", "pc:$agent", false, md, "computer", reply = MsgAgentBody(md, listOf(Segment("Here you go.")), summary = "Here you go."))

    @Test fun chat() {
        force(hub.inbox, "_chats", listOf(
            said("claude-code", "What's left on my calendar today?", "watch"),
            answer("claude-code", "Two things left today: a dentist visit at 3, and dinner with Sam at 7."),
            said("claude-code", "Can I make both if the dentist runs late?", "watch"),
            answer("claude-code", "Yes. Even if it takes until 5, you have two hours to get to dinner."),
            said("claude-code", "Great. What should I bring Sam?"),
            answer("claude-code", "Sam mentioned running out of good coffee. There's a roaster on the way."),
        ))
        show(); shot("chat")
        rule.onNodeWithText("No voice is linked yet.").assertDoesNotExist()
    }

    @Test fun inbox() {
        fun left(agent: String, text: String, kind: InboxKind, ts: Long, unread: Boolean, ask: AskBody? = null) =
            hub.inbox.add(ChatItem("i${next++}", "pc:$agent", false, text, "computer", ts = ts, kind = kind, reply = Emotions.reply(text), ask = ask), unread)
        show(); press("Menu"); tap("Inbox") // first, or the chat behind it would count as reading Claude's messages
        val hotel = "The hotel wants an answer today. Should I book it?"
        left("openclaw", "Backups ran fine this week.", InboxKind.NOTE, at(18, 5, 1), false)
        left("chatgpt", "Your trip plan is ready: four days, two museums a day, and one free afternoon.", InboxKind.TASK_DONE, at(16, 40, 1), false)
        left("claude-code", "The report is ready. I checked all 14 pages and fixed the two broken charts.", InboxKind.TASK_DONE, at(9, 12), true)
        left("grok-build", "Rain starts at 4 today. Take the early train.", InboxKind.NOTE, at(9, 30), true)
        left("claude-code", hotel, InboxKind.QUESTION, at(9, 41), true, AskBody("q_1", hotel, listOf("Book it", "Not yet"), false, System.currentTimeMillis() + 24 * 3_600_000L))
        settle(); shot("inbox")
        rule.onNodeWithText(hotel).assertExists()
    }

    @Test fun approval() {
        force(hub.inbox, "_chats", listOf(
            said("openclaw", "Ask Sam if Saturday still works", "watch"),
            answer("openclaw", "I wrote it. Want to look before it goes out?"),
        ))
        show(); tap("OpenClaw")
        hub.approvals.onState(ApprovalsStateBody("a_1", "on", items = listOf(Approval(
            "1", "h", "openclaw", "OpenClaw", "Send an email", "Email about Saturday's drive", listOf("sam@example.com"), 1,
            "Hi Sam, are we still on for Saturday at 9? I'll bring the coffee if you bring the map.", System.currentTimeMillis() + 290_000, true, "open",
        )))); settle(); shot("approval")
        rule.onNodeWithText("Allow").assertExists()
    }

    /** A balcony with a plant, drawn here so that nobody's photo is needed. */
    private fun balcony(): Attachment {
        val id = "01JFAAAAAAAAAAAAAAAAAAAAS0"
        val f = hub.files.shelf.place(id, "balcony.jpg")
        val b = Bitmap.createBitmap(1200, 760, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFF8EC9E8.toInt())
        p.color = 0xFFFFE0A3.toInt(); c.drawCircle(930f, 190f, 90f, p)
        p.color = 0xFF6FA58B.toInt(); c.drawCircle(300f, 980f, 560f, p); p.color = 0xFF578E78.toInt(); c.drawCircle(1000f, 1050f, 560f, p)
        p.color = 0xFFF4F1EA.toInt(); c.drawRect(0f, 420f, 1200f, 446f, p); for (x in 20..1200 step 90) c.drawRect(x.toFloat(), 446f, x + 16f, 690f, p)
        p.color = 0xFFC9A27A.toInt(); c.drawRect(0f, 690f, 1200f, 760f, p)
        p.color = 0xFF2F6B4F.toInt(); for ((x, y) in listOf(520f to 400f, 600f to 340f, 680f to 400f, 560f to 460f, 640f to 460f)) c.drawOval(x - 52f, y - 84f, x + 52f, y + 84f, p)
        p.color = 0xFFD9744F.toInt(); c.drawRoundRect(500f, 520f, 700f, 710f, 24f, 24f, p)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        hub.files.shelf.offered(id)
        for (side in listOf(TILE_PX, FULL_PX)) Pictures.load(f, side)
        return Attachment("image", id = id, name = "balcony.jpg", mime = "image/jpeg", size = f.length(), width = 1200, height = 760)
    }

    @Test fun files() {
        force(hub.inbox, "_chats", listOf(
            said("claude-code", "What else would grow here?", files = listOf(balcony())),
            written("claude-code", "**Three that like the sun**\n\n| Plant | Water | Height |\n|---|---|---|\n| Lavender | Weekly | 50 cm |\n| Rosemary | Weekly | 80 cm |\n| Olive | Monthly | 150 cm |\n\nStart with lavender. It's the *easiest* one."),
        ))
        show(); shot("files")
        rule.onNodeWithText("Lavender").assertExists()
    }

    @Test fun models() {
        show()
        hub.computer.onState(SetupStateBody("s_1", "ok", "0.2.0", "DESKTOP-1", listOf(SetupVendorInfo("claude", "linked"))))
        val levels = listOf("low", "medium", "high")
        val list = listOf(
            AgentModel("opus", "Opus 5.6", "Most capable for complex work", levels, isDefault = true),
            AgentModel("sonnet", "Sonnet 5.6", "Best for everyday tasks", levels, recommended = true),
            AgentModel("haiku", "Haiku", "Fastest for quick answers"),
        )
        hub.models.onState(ModelsStateBody("m_1", listOf(AgentModels("claude-code", "sonnet", "low", list))))
        hub.approvals.onState(ApprovalsStateBody("a_1", "unavailable", modes = listOf(AgentModeInfo("claude-code", "auto", listOf("ask", "auto", "full"))))); settle()
        press("Menu"); tap("Settings"); tap("Agents"); tap("Claude"); shot("agent")
        tap("Model"); shot("models")
        rule.onNodeWithText("Sonnet 5.6").assertExists()
    }

    @Test fun recording() {
        val c = hub.recorder
        val lines = listOf(
            TranscriptLine(0, "Morning. Shall we start with the picnic?", 1),
            TranscriptLine(4_200, "Yes. Saturday looks dry, so I'd say the lake.", 2),
            TranscriptLine(11_000, "The lake it is. Who brings the food?", 1),
            TranscriptLine(15_500, "I'll do sandwiches. Can you bring something to drink?", 2),
            TranscriptLine(22_000, "Sure. Let's meet at ten by the boats.", 1),
            TranscriptLine(27_500, "Ten is good. I'll tell the others tonight.", 2),
        )
        val r = SavedRecording(Recording("a", at(9, 5), 1_934_000, listOf(24_000), true), lines, me = setOf(1), names = mapOf(2 to "Dana"), title = "Picnic plans")
        c.shelf.save(r); c.shelf.sound("a").writeText("s")
        force(c, "_on", true)
        force(c, "_all", listOf(r))
        show(); press("Menu"); tap("Recorder")
        tap("Picnic plans"); shot("recording")
        rule.onNodeWithText("Picnic plans").assertExists()
    }

    @Test fun setup() {
        force(hub, "_onboarded", false)
        force(hub, "_agents", emptyList<AgentInfo>())
        force(hub.relay, "_state", RelayState.UNPAIRED)
        show(); tap("Get started"); tap("Claude"); tap("ChatGPT"); shot("pick")
        tap("Continue"); shot("command")
        rule.onNodeWithText("npx.cmd opencoms").assertExists()
    }
}

/** The same screens with letters. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class StorePicturesWithLettersTest : StorePicturesTest() {
    override val letters = true
}
