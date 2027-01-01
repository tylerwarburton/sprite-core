package dev.opencoms.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.tiles.renderer.TileRenderer
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.Emotions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w225dp-h225dp-small-notlong-round-watch-xhdpi")
class WatchTilesTest {
    private val app get() = ApplicationProvider.getApplicationContext<WatchApp>()
    private val claude = Contact("pc:claude", "Claude", "claude")
    private val chatgpt = Contact("pc:chatgpt", "ChatGPT", "chatgpt")
    private val gemini = Contact("pc:gemini", "Gemini", "gemini")
    private val grok = Contact("pc:grok", "Grok", "grok")
    private val claw = Contact("pc:openclaw", "OpenClaw", "openclaw")
    private val copilot = Contact("pc:copilot", "GitHub Copilot", "copilot")
    private val helper = Contact("pc:x", "My helper", "custom")
    private val five = listOf(claude, chatgpt, gemini, grok, claw)

    private fun said(who: Contact, text: String) = WaitingMessage(who.id, Emotions.reply(text), text)
    private fun asks(id: String, until: Long) = Approval(id, "s", "openclaw", "OpenClaw", "Send an email", "To Sam", expiresAt = until, canAllow = true, state = "open")
    private val news = said(claude, "You have two things left today: the dentist at 3, and dinner with Sam at 7.")

    @Test fun `shows the most pressing thing`() {
        val quiet = Glance(five, emptyList(), emptyList(), null)
        assertEquals("before the first talk", claude, quiet.main)
        assertEquals(grok, quiet.copy(recent = grok.id).main)
        assertEquals("the last one was unlinked", claude, quiet.copy(recent = "pc:gone").main)
        val g = quiet.copy(messages = listOf(said(grok, "old"), news, said(Contact("pc:gone", "", ""), "newest")), asks = listOf(asks("later", 9), asks("soon", 5)))
        assertEquals("someone who isn't here can't be opened", claude to news, g.message)
        assertEquals("soon", g.ask?.id)
        assertEquals(5, g.waiting)
        assertTrue(g.hasNews(grok) && !g.hasNews(claw))
    }

    @Test fun `every logo finds its place on the round screen`() {
        for (n in 1..TileArt.MOST) assertEquals(n, TileArt.rows(n).sum())
        assertEquals(TileArt.MOST, TileArt.rows(20).sum())
    }

    @Test fun `the watch face counts what waits, and says who`() {
        val g = Glance(five, listOf(news), emptyList(), grok.id)
        fun text(glance: Glance, type: ComplicationType) = WaitingComplication.data(app, type, glance)
        fun read(t: androidx.wear.watchface.complications.data.ComplicationText?) = t!!.getTextAt(app.resources, java.time.Instant.now()).toString()
        assertEquals("1", read((text(g, ComplicationType.SHORT_TEXT) as ShortTextComplicationData).text))
        assertEquals("Claude", read((text(g, ComplicationType.LONG_TEXT) as LongTextComplicationData).title))
        val asked = g.copy(asks = listOf(asks("a", 5)))
        assertEquals("2", read((text(asked, ComplicationType.SHORT_TEXT) as ShortTextComplicationData).text))
        assertEquals("Needs your OK", read((text(asked, ComplicationType.LONG_TEXT) as LongTextComplicationData).text))
        assertEquals("0", read((text(g.copy(messages = emptyList()), ComplicationType.SHORT_TEXT) as ShortTextComplicationData).text))
        assertTrue(TalkComplication.data(app, ComplicationType.SMALL_IMAGE, g.main) is SmallImageComplicationData)
        val nobody = Glance(listOf(Contact.NOBODY), emptyList(), emptyList(), null)
        assertEquals("Tap to set up", read((text(nobody, ComplicationType.LONG_TEXT) as LongTextComplicationData).text))
        assertEquals("Set up", read((TalkComplication.data(app, ComplicationType.SHORT_TEXT, nobody.main) as ShortTextComplicationData).text))
        assertEquals("a type we don't offer", null, TalkComplication.data(app, ComplicationType.RANGED_VALUE, g.main))
    }

    @Test fun `draws the tiles`() {
        val g = Glance(five, listOf(news), emptyList(), claude.id)
        val name = app.packageName
        for (size in listOf(192, 225)) {
            shot(TileArt.agents(name, g, size.toFloat()), size, "tile-agents-$size")
            shot(TileArt.latest(name, g, size.toFloat()), size, "tile-message-$size")
        }
        shot(TileArt.agents(name, g.copy(contacts = listOf(claude, chatgpt)), 225f), 225, "tile-agents-two")
        shot(TileArt.agents(name, g.copy(contacts = five + copilot + helper), 225f), 225, "tile-agents-seven")
        shot(TileArt.latest(name, g.copy(asks = listOf(asks("a", 5))), 225f), 225, "tile-ask")
        shot(TileArt.latest(name, g.copy(messages = emptyList()), 225f), 225, "tile-quiet")
        val nobody = Glance(listOf(Contact.NOBODY), emptyList(), emptyList(), null)
        shot(TileArt.agents(name, nobody, 192f), 192, "tile-setup")
        shot(TileArt.latest(name, nobody, 225f), 225, "tile-setup-latest")
        shot(TileArt.latest(name, g.copy(messages = emptyList(), contacts = listOf(helper)), 225f), 225, "tile-quiet-letters")
    }

    /** With Wear OS' own renderer, so a layout it refuses fails here. */
    private fun shot(tile: LayoutElementBuilders.LayoutElement, size: Int, name: String) {
        val px = (size * app.resources.displayMetrics.density).toInt()
        val parent = FrameLayout(app)
        val made = TileRenderer(app, { it.run() }, { }).inflateAsync(LayoutElementBuilders.Layout.fromLayoutElement(tile), TileArt.resources(), parent)
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (!made.isDone) Thread.sleep(20)
        }
        assertNotNull(made.get(1, TimeUnit.SECONDS))
        val exactly = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        parent.measure(exactly, exactly)
        parent.layout(0, 0, px, px)
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(b))
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
