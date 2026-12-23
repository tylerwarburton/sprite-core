package dev.opencoms.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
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

    private fun said(who: Hub.Contact, byUser: Boolean, ts: Long, origin: String = "phone") = ChatItem("$ts", who.id, byUser, "hi", origin, ts)
    private fun state(items: List<ChatItem> = emptyList(), busy: Set<String> = emptySet(), playing: String? = null, seenAt: Long = 10) =
        WidgetFace.of(all, claw.id, items, busy, playing, seenAt).state

    @Test fun `shows what the AI is doing`() {
        assertEquals(WidgetFace.State.IDLE, state())
        assertEquals(WidgetFace.State.THINKING, state(busy = setOf(claw.id)))
        assertEquals(WidgetFace.State.IDLE, state(busy = setOf(claude.id)))
        assertEquals("talking wins: a reply starts before it's complete", WidgetFace.State.TALKING, state(busy = setOf(claw.id), playing = claw.id))
    }

    @Test fun `a reply is new until the app was on screen, unless the watch asked`() {
        val answered = listOf(said(claw, true, 5), said(claw, false, 20))
        assertEquals(WidgetFace.State.NEW, state(answered))
        assertEquals(WidgetFace.State.IDLE, state(answered, seenAt = 30))
        assertEquals(WidgetFace.State.IDLE, state(listOf(said(claw, true, 5, "watch"), said(claw, false, 20))))
    }

    @Test fun `falls back to the first AI and to setup`() {
        assertEquals(claw, WidgetFace.of(all, "pc:gone", emptyList(), emptySet(), null, 0).contact)
        val demo = Hub.Contact(Hub.DEMO, "Demo", "mock", "")
        assertEquals(WidgetFace.State.SETUP, WidgetFace.of(listOf(demo), null, emptyList(), emptySet(), null, 0).state)
    }

    @Test fun `the arrows go around`() {
        assertEquals(claude.id, WidgetFace.step(all, claw.id, 1))
        assertEquals(claude.id, WidgetFace.step(all, claw.id, -1))
        assertEquals(claw.id, WidgetFace.step(all, claude.id, 1))
    }

    private fun shot(face: WidgetFace, cover: Boolean, w: Int, h: Int, name: String): View {
        val parent = FrameLayout(app)
        val view = Widgets.views(app, 7, face, cover).apply(app, parent)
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

    @Test fun `draws on the cover and the home screen`() {
        val v = shot(WidgetFace(claw, WidgetFace.State.THINKING, true), true, 352, 339, "widget-cover-thinking")
        assertEquals("Claw", v.findViewById<TextView>(R.id.widget_name).text.toString())
        assertEquals(View.VISIBLE, v.findViewById<View>(R.id.widget_moving).visibility)
        shot(WidgetFace(claude, WidgetFace.State.NEW, true), true, 352, 339, "widget-cover-new")
        shot(WidgetFace(claw, WidgetFace.State.IDLE, true), false, 160, 170, "widget-home-idle")
        shot(WidgetFace(claude, WidgetFace.State.TALKING, true), false, 160, 170, "widget-home-talking")
        val other = Hub.Contact("pc:x", "My helper", "custom", "")
        shot(WidgetFace(other, WidgetFace.State.THINKING, false), false, 160, 170, "widget-home-other")
    }

    private fun talk(mood: String, words: String = "", problem: String? = null, name: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { OpenComsTheme { TalkScreen(claw, mood, words, problem, {}, {}, {}) } }
        rule.mainClock.advanceTimeBy(700)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/$name.png")
    }

    @Test fun `talk screen waits`() {
        talk("idle", name = "talk-cover-idle")
        rule.onNodeWithText("Hold to talk").assertExists()
    }

    @Test fun `talk screen listens`() {
        talk("listening", "What's left on my calendar today?", name = "talk-cover-listening")
        rule.onNodeWithText("Let go to send").assertExists()
    }

    @Test fun `talk screen answers`() {
        talk("talking", "You have two things left today: a dentist visit at 3, and dinner with Sam at 7.", name = "talk-cover-reply")
    }
}
