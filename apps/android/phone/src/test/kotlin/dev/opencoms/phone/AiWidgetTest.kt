package dev.opencoms.phone

import android.appwidget.AppWidgetHostView
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.Segment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h346dp-xhdpi")
class AiWidgetTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val claw = Hub.Contact("pc:openclaw", "Claw", "openclaw", "")
    private val claude = Hub.Contact("pc:claude", "Claude", "claude", "")
    private val all = listOf(claw, claude)

    private fun said(who: Hub.Contact, byUser: Boolean, ts: Long, origin: String = "phone", id: String = "$ts") = ChatItem(id, who.id, byUser, "text $ts", origin, ts)
    private fun deck(items: List<ChatItem> = emptyList(), busy: Set<String> = emptySet(), playing: String? = null, unread: Set<String> = emptySet(), off: Boolean = false) =
        WidgetDeck.of(all, items, busy, playing, unread, off = off)
    private fun WidgetDeck.claw() = cards.first { it.contact == claw }
    private fun WidgetDeck.news() = cards.filter { it.state == WidgetCard.State.NEW }.map { it.contact to it.text }

    @Test fun `shows what each AI is doing`() {
        assertEquals(WidgetCard.State.IDLE, deck().claw().state)
        assertEquals(WidgetCard.State.THINKING, deck(busy = setOf(claw.id)).claw().state)
        assertEquals(WidgetCard.State.IDLE, deck(busy = setOf(claude.id)).claw().state)
        assertEquals("talking wins: a reply starts before it's complete", WidgetCard.State.TALKING, deck(busy = setOf(claw.id), playing = claw.id).claw().state)
    }

    @Test fun `only the AIs on a silent computer are out of reach`() {
        assertEquals(WidgetCard.State.OFF, deck(off = true).claw().state)
        assertEquals("news still counts", WidgetCard.State.NEW, deck(listOf(said(claw, false, 3)), unread = setOf("3"), off = true).claw().state)
        val others = listOf(Hub.Contact("claude", "Claude", "claude", ""), Hub.Contact("pc:mcp:duet", "Duet", "duet", ""))
        assertEquals(listOf(WidgetCard.State.IDLE, WidgetCard.State.IDLE), WidgetDeck.of(others, emptyList(), emptySet(), null, emptySet(), off = true).cards.map { it.state })
    }

    @Test fun `the latest AI comes first, with its reply, and the logos stay where they are`() {
        assertEquals(all, deck().latest.map { it.contact })
        val d = deck(listOf(said(claw, false, 3), said(claude, true, 4), said(claude, false, 5)))
        assertEquals(listOf(claude, claw), d.latest.map { it.contact })
        assertEquals("text 5", d.latest.first().text)
        assertEquals(all, d.row.map { it.contact })
    }

    @Test fun `news comes before a newer answer that was read`() {
        val d = deck(listOf(said(claw, false, 3), said(claude, false, 5)), unread = setOf("3"))
        assertEquals(listOf(claw, claude), d.latest.map { it.contact })
    }

    @Test fun `no old reply under a new question, and none that is half written`() {
        val asked = deck(listOf(said(claw, false, 3), said(claw, true, 4))).claw()
        assertEquals(null to false, asked.text to asked.isReply)
        val half = deck(listOf(said(claw, true, 4), said(claw, false, 20, id = "part:x"))).claw()
        assertEquals(null, half.text)
        assertEquals(WidgetCard.State.IDLE, half.state)
    }

    @Test fun `shows what you haven't seen`() {
        val items = listOf(said(claw, false, 20), said(claw, false, 21), said(claude, false, 22))
        assertEquals(listOf(claw to "text 21", claude to "text 22"), deck(items, unread = setOf("20", "21", "22")).news())
        assertEquals("a read message stays on its card", listOf(claw to "text 21"), deck(items, unread = setOf("21")).news())
        assertEquals("text 22", deck(items).latest.first().text)
        assertEquals(emptyList<Any>(), deck(items).news())
        val askedMore = deck(listOf(said(claw, false, 20), said(claw, true, 21, "watch")), unread = setOf("20")).claw()
        assertEquals("still news, but not the answer to the new question", "text 20" to false, askedMore.text to askedMore.isReply)
    }

    @Test fun `the widget shows the saved inbox, also after a restart`() {
        val file = File.createTempFile("inbox", ".json").apply { delete() }
        val job = SupervisorJob()
        fun open() = Inbox(file, CoroutineScope(job + Dispatchers.Unconfined))
        fun Inbox.shown() = deck(chats.value, unread = this.unread.value)
        open().add(said(claw, false, 20), unread = true)
        val restarted = open()
        assertEquals(listOf(claw to "text 20"), restarted.shown().news())
        restarted.markRead(claw.id)
        assertEquals(emptyList<Any>(), restarted.shown().news())
        assertEquals("text 20", restarted.shown().claw().text)
        job.cancel()
    }

    @Test fun `a card says the words, not the markdown, also for a picture alone`() {
        val table = said(claw, false, 20).copy(text = "Two flights:\n\n| **Time** |\n|---|\n| 9:40 |", reply = MsgAgentBody("", listOf(Segment("Two flights:")), summary = "Two flights:"))
        assertEquals("Two flights:", deck(listOf(table)).claw().text)
        val picture = said(claw, false, 20).copy(text = "", reply = MsgAgentBody("", listOf(Segment("Sent a picture")), summary = "Sent a picture"))
        assertEquals("Sent a picture", deck(listOf(picture), unread = setOf("20")).claw().text)
    }

    private fun request(text: String? = null, id: String = "r1", expiresAt: Long = Long.MAX_VALUE, state: String = "open", canAllow: Boolean = true, to: List<String> = emptyList()) =
        Approval(id, "seen", "openclaw", "OpenClaw", "Send an email", "The invoice for December", to, text = text, expiresAt = expiresAt, canAllow = canAllow, state = state)

    @Test fun `the request that runs out first is shown, and none that is over`() {
        fun ask(vararg r: Approval, sending: Set<String> = emptySet()) = WidgetDeck.of(all, emptyList(), emptySet(), null, emptySet(), r.toList(), sending, now = 1_000).ask
        assertEquals("b", ask(request(id = "a", expiresAt = 9_000), request(id = "b", expiresAt = 5_000))?.request?.id)
        assertEquals(null, ask(request(expiresAt = 900), request(state = "allowed")))
        assertEquals("openclaw" to true, ask(request(), sending = setOf("r1"))?.let { it.kind to it.sending })
    }

    @Test fun `allow is only there when all of it can be read`() {
        fun buttons(a: Approval, room: Room = Room(320, 190), sending: Boolean = false): List<Int> {
            val v = Widgets.askViews(app, WidgetAsk(a, "openclaw", sending), room, false).apply(app, FrameLayout(app))
            return listOf(R.id.widget_deny, R.id.widget_allow, R.id.widget_read, R.id.widget_sending).filter { v.findViewById<View>(it).visibility == View.VISIBLE }
        }
        val answers = listOf(R.id.widget_deny, R.id.widget_allow)
        val read = listOf(R.id.widget_read)
        assertEquals(answers, buttons(request()))
        assertEquals("too long for the widget", read, buttons(request("word ".repeat(30))))
        assertEquals("too long for a flat widget", read, buttons(request(), Room(320, 140)))
        assertEquals("a narrow widget has no room", read, buttons(request(), Room(150, 400)))
        assertEquals("large letters need more room", read, buttons(request(), Room(320, 190, scale = 2f)))
        assertEquals("part of it is missing", read, buttons(request(canAllow = false)))
        assertEquals(listOf(R.id.widget_sending), buttons(request(), sending = true))
        val words = wordsToAllow(request("Hello Sam", to = listOf("sam@example.com")))
        assertEquals("Send an email\nTo sam@example.com\nThe invoice for December\nHello Sam", words)
    }

    @Test fun `without an AI it leads to setup`() {
        val demo = Hub.Contact(Hub.DEMO, "Demo", "mock", "")
        assertEquals(WidgetCard.State.SETUP, WidgetDeck.of(listOf(demo), emptyList(), emptySet(), null, emptySet()).cards.single().state)
    }

    private fun shot(views: RemoteViews, w: Int, h: Int, name: String): View {
        // Android only fills the list of cards inside a widget host.
        val parent = AppWidgetHostView(app)
        val view = views.apply(app, parent)
        val px = app.resources.displayMetrics.density
        val (pw, ph) = (w * px).toInt() to (h * px).toInt()
        parent.addView(view, FrameLayout.LayoutParams(pw, ph))
        parent.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, pw, ph)
        val b = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(b))
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return view
    }

    @Test fun `looks for the computer only while a widget says it is gone`() {
        val jobs = app.getSystemService(android.app.job.JobScheduler::class.java)
        fun planned() = jobs.allPendingJobs.any { it.service.className == WidgetJob::class.java.name }
        WidgetJob.plan(app, true)
        assertTrue(planned())
        WidgetJob.plan(app, false)
        assertTrue(!planned())
    }

    @Test fun `draws every widget`() {
        val now = System.currentTimeMillis()
        // Android's own clock stands at 1970 here, so nothing would be from today.
        android.os.SystemClock.setCurrentTimeMillis(now)
        val grok = Hub.Contact("pc:grok", "Grok", "grok", "")
        val chatgpt = Hub.Contact("pc:chatgpt", "ChatGPT", "chatgpt", "")
        val gemini = Hub.Contact("pc:gemini", "Gemini", "gemini", "")
        val copilot = Hub.Contact("pc:copilot", "GitHub Copilot", "copilot", "")
        val other = Hub.Contact("pc:x", "My helper", "custom", "")
        val new = WidgetCard(claude, WidgetCard.State.NEW, "You have two things left today: the dentist at 3, and dinner with Sam at 7.", now, true)
        val read = WidgetCard(chatgpt, WidgetCard.State.IDLE, "The flights are booked. Your confirmation is in your email.", now - 1, true)
        val thinking = WidgetCard(gemini, WidgetCard.State.THINKING, "Old answer", now - 2, true)
        val deck = WidgetDeck(listOf(new, read, thinking, WidgetCard(grok, WidgetCard.State.IDLE), WidgetCard(claw.copy(name = "OpenClaw"), WidgetCard.State.OFF)))
        val asking = deck.copy(ask = WidgetAsk(request(), "openclaw", false))

        fun draw(type: Widgets.Type, w: Int, h: Int, name: String, d: WidgetDeck = deck) = shot(Widgets.views(app, type, 7, d, Room(w, h)), w, h, name)

        val latest = draw(Widgets.Type.LATEST, 340, 160, "widget-latest").findViewById<ListView>(R.id.widget_cards)
        assertEquals("one card for each AI", 5, latest.adapter.count)
        val card = latest.getChildAt(0)
        assertEquals("Claude", card.findViewById<TextView>(R.id.widget_name).text.toString())
        assertEquals("the card fills the widget", latest.height, card.height)
        draw(Widgets.Type.LATEST, 160, 160, "widget-latest-small")
        draw(Widgets.Type.LATEST, 340, 480, "widget-latest-tall")
        val ask = draw(Widgets.Type.LATEST, 340, 190, "widget-ask", asking)
        assertEquals("the request takes the list's place", View.GONE, ask.findViewById<View>(R.id.widget_cards).visibility)
        draw(Widgets.Type.LATEST, 160, 160, "widget-ask-small", asking)
        draw(Widgets.Type.COVER, 352, 339, "widget-cover")
        draw(Widgets.Type.COVER, 352, 339, "widget-cover-ask", asking)

        fun logos(v: View) = v.findViewById<ViewGroup>(R.id.widget_rows).children.map { (it as ViewGroup).childCount }.toList()
        assertEquals(listOf(5), logos(draw(Widgets.Type.AGENTS, 340, 80, "widget-agents")))
        val many = WidgetDeck(deck.cards + WidgetCard(copilot, WidgetCard.State.IDLE) + WidgetCard(other, WidgetCard.State.IDLE))
        assertEquals("two even rows", listOf(4, 3), logos(draw(Widgets.Type.AGENTS, 340, 160, "widget-agents-many", many)))
        assertEquals("what doesn't fit is left out", listOf(2), logos(draw(Widgets.Type.AGENTS, 140, 80, "widget-agents-short")))

        shot(Widgets.oneViews(app, 7, new, Room(160, 160)), 160, 160, "widget-one-claude")
        shot(Widgets.oneViews(app, 7, read, Room(160, 160)), 160, 160, "widget-one-chatgpt")
        shot(Widgets.oneViews(app, 7, deck.cards.last(), Room(160, 160)), 160, 160, "widget-one-off")
        shot(Widgets.oneViews(app, 7, WidgetCard(other, WidgetCard.State.IDLE), Room(160, 160)), 160, 160, "widget-one-letters")
        val tiny = shot(Widgets.oneViews(app, 7, read, Room(70, 80)), 70, 80, "widget-one-tiny")
        assertEquals(View.GONE, tiny.findViewById<View>(R.id.widget_name).visibility)
    }

    @Test fun `a widget remembers its AI until it is taken away`() {
        Widgets.choose(app, 41, claude.id)
        assertEquals(claude.id, Widgets.chosen(app, 41))
        Widgets.forget(app, intArrayOf(41))
        assertEquals(null, Widgets.chosen(app, 41))
    }

    @Test fun `asks who a widget is for`() {
        var picked: Hub.Contact? = null
        rule.setContent { OpenComsTheme { PickForWidget(all) { picked = it } } }
        rule.onRoot().captureRoboImage("build/shots/widget-pick.png")
        rule.onNodeWithText("Claude").performClick()
        assertEquals(claude, picked)
    }

    @Suppress("UNCHECKED_CAST")
    private fun voice() = Dictation(kotlinx.coroutines.MainScope(), { _, _ -> null }).also { d ->
        val loud = d.javaClass.getDeclaredField("_loud").apply { isAccessible = true }.get(d) as kotlinx.coroutines.flow.MutableStateFlow<List<Float>>
        loud.value = SPOKEN
    }

    private fun talk(mood: String, words: String = "", problem: String? = null, name: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { OpenComsTheme { TalkScreen(claw, mood, words, problem, voice(), {}, {}, {}, {}) } }
        rule.mainClock.advanceTimeBy(700)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/$name.png")
    }

    @Test fun `talk screen waits`() {
        talk("idle", name = "talk-cover-idle")
        rule.onNodeWithText("Tap to talk").assertExists()
    }

    @Test fun `talk screen listens`() {
        talk("listening", "What's left on my calendar today?", name = "talk-cover-listening")
        rule.onNodeWithContentDescription("Send").assertExists()
    }

    @Test fun `talk screen answers`() {
        talk("talking", "You have two things left today: a dentist visit at 3, and dinner with Sam at 7.", name = "talk-cover-reply")
    }

    @Test fun `talk screen shows a list as a list`() {
        talk("idle", "Two things left today:\n\n- **Dentist** at 3\n- Dinner with Sam at 7", name = "talk-cover-list")
        rule.onNodeWithText("Dentist at 3").assertExists()
    }
}
