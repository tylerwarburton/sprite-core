package dev.opencoms.phone

import android.appwidget.AppWidgetHostView
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.StackView
import android.widget.TextView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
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
    private fun deck(items: List<ChatItem> = emptyList(), busy: Set<String> = emptySet(), playing: String? = null, unread: Set<String> = emptySet()) =
        WidgetDeck.of(all, items, busy, playing, unread)
    private fun WidgetDeck.claw() = cards.first { it.contact == claw }

    @Test fun `shows what each AI is doing`() {
        assertEquals(WidgetCard.State.IDLE, deck().claw().state)
        assertEquals(WidgetCard.State.THINKING, deck(busy = setOf(claw.id)).claw().state)
        assertEquals(WidgetCard.State.IDLE, deck(busy = setOf(claude.id)).claw().state)
        assertEquals("talking wins: a reply starts before it's complete", WidgetCard.State.TALKING, deck(busy = setOf(claw.id), playing = claw.id).claw().state)
    }

    @Test fun `the latest AI comes first, with its reply`() {
        assertEquals(all, deck().cards.map { it.contact })
        val d = deck(listOf(said(claw, false, 3), said(claude, true, 4), said(claude, false, 5)))
        assertEquals(listOf(claude, claw), d.cards.map { it.contact })
        assertEquals("text 5", d.cards.first().reply)
    }

    @Test fun `no old reply under a new question, and none that is half written`() {
        assertEquals(null, deck(listOf(said(claw, false, 3), said(claw, true, 4))).claw().reply)
        val half = deck(listOf(said(claw, true, 4), said(claw, false, 20, id = "part:x"))).claw()
        assertEquals(null, half.reply)
        assertEquals(0, half.unread)
    }

    @Test fun `the inbox holds what you haven't seen`() {
        val items = listOf(said(claw, false, 20), said(claw, false, 21), said(claude, false, 22))
        assertEquals(listOf(claude to 1, claw to 2), deck(items, unread = setOf("20", "21", "22")).inbox.map { it.contact to it.unread })
        assertEquals("a read message stays on its card", listOf(claw to 1), deck(items, unread = setOf("21")).inbox.map { it.contact to it.unread })
        assertEquals("text 22", deck(items).cards.first().reply)
        assertEquals(emptyList<WidgetCard>(), deck(items).inbox)
        val askedMore = deck(listOf(said(claw, false, 20), said(claw, true, 21, "watch")), unread = setOf("20")).claw()
        assertEquals("still shown in the inbox, not as the answer to the new question", "text 20" to null, askedMore.news to askedMore.reply)
    }

    @Test fun `the widget shows the saved inbox, also after a restart`() {
        val file = File.createTempFile("inbox", ".json").apply { delete() }
        val job = SupervisorJob()
        fun open() = Inbox(file, CoroutineScope(job + Dispatchers.Unconfined))
        fun Inbox.shown() = deck(chats.value, unread = this.unread.value)
        open().add(said(claw, false, 20), unread = true)
        val restarted = open()
        assertEquals(listOf(claw to 1), restarted.shown().inbox.map { it.contact to it.unread })
        assertEquals("text 20", restarted.shown().claw().reply)
        restarted.markRead(claw.id)
        assertEquals(emptyList<WidgetCard>(), restarted.shown().inbox)
        assertEquals("text 20", restarted.shown().claw().reply)
        job.cancel()
    }

    @Test fun `a card says the words, not the markdown, also for a picture alone`() {
        val table = said(claw, false, 20).copy(text = "Two flights:\n\n| **Time** |\n|---|\n| 9:40 |", reply = MsgAgentBody("", listOf(Segment("Two flights:")), summary = "Two flights:"))
        assertEquals("Two flights:", deck(listOf(table)).claw().reply)
        val picture = said(claw, false, 20).copy(text = "", reply = MsgAgentBody("", listOf(Segment("Sent a picture")), summary = "Sent a picture"))
        assertEquals("Sent a picture", deck(listOf(picture), unread = setOf("20")).claw().news)
    }

    @Test fun `without an AI it leads to setup`() {
        val demo = Hub.Contact(Hub.DEMO, "Demo", "mock", "")
        assertEquals(WidgetCard.State.SETUP, WidgetDeck.of(listOf(demo), emptyList(), emptySet(), null, emptySet()).cards.single().state)
    }

    private fun shot(views: RemoteViews, w: Int, h: Int, name: String): View {
        // Android only fills the stack of cards inside a widget host.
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

    /** The cards as they lie in the widget: about 300x230 on the cover, 140x150 on the home screen. */
    @Test fun `draws every card for the cover and the home screen`() {
        val replied = WidgetCard(claude, WidgetCard.State.NEW, "You have two things left today: a dentist visit at 3, and dinner with Sam at 7. Want a reminder?", 1)
        val done = WidgetCard(claw, WidgetCard.State.NEW, "The flights are booked. Your confirmation is in your email.", 2)
        val thinking = WidgetCard(claw, WidgetCard.State.THINKING, "Old answer")
        val other = WidgetCard(Hub.Contact("pc:x", "My helper", "custom", ""), WidgetCard.State.IDLE)
        for ((where, cover, w, h) in listOf(Place("cover", true, 300, 230), Place("home", false, 140, 150))) {
            val v = shot(Widgets.cardViews(app, replied, cover), w, h, "widget-$where-reply")
            assertEquals("Claude", v.findViewById<TextView>(R.id.widget_name).text.toString())
            val t = shot(Widgets.cardViews(app, thinking, cover), w, h, "widget-$where-thinking")
            assertEquals(View.VISIBLE, t.findViewById<View>(R.id.widget_moving).visibility)
            shot(Widgets.cardViews(app, other, cover), w, h, "widget-$where-other")
            // GitHub's logo says it's Copilot
            shot(Widgets.cardViews(app, WidgetCard(Hub.Contact("pc:copilot", "GitHub Copilot", "copilot", ""), WidgetCard.State.IDLE), cover), w, h, "widget-$where-copilot")
            val i = shot(Widgets.inboxViews(app, listOf(done, replied), cover), w, h, "widget-$where-inbox")
            assertEquals("3 new messages", i.findViewById<TextView>(R.id.widget_name).text.toString())
            assertEquals(View.GONE, i.findViewById<View>(R.id.widget_row3).visibility)
        }
        val deck = WidgetDeck(listOf(done, replied, other))
        val stack = shot(Widgets.deckViews(app, 7, deck, true), 352, 339, "widget-cover-deck").findViewById<StackView>(R.id.widget_cards)
        assertEquals("the inbox and three AIs", 4, stack.adapter.count)
        // StackView also has a child of its own, for the press highlight.
        val cards = (0 until stack.childCount).mapNotNull { stack.getChildAt(it).findViewById<View>(R.id.widget_card) }
        assertTrue("several cards are laid out", cards.size > 1)
        for (c in cards) assertTrue("a card fills the widget: ${c.width} of ${stack.width}", c.width > stack.width * 0.8)
        shot(Widgets.deckViews(app, 8, deck, false), 160, 170, "widget-home-deck")
    }

    private data class Place(val name: String, val cover: Boolean, val w: Int, val h: Int)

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
