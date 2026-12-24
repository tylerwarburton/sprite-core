package dev.opencoms.wear

import android.content.Context
import android.provider.Settings
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.ButtonChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w219dp-h219dp-small-notlong-round-watch-xhdpi")
class SideButtonsTest {
    private val app get() = ApplicationProvider.getApplicationContext<WatchApp>()
    private fun ids(model: String, hasQuick: Boolean = false) = KnownWatches.buttons("samsung", model, emptyList(), hasQuick, true).map { it.id }

    @Test fun knownWatches() {
        assertEquals(listOf("home", "quick", "back"), ids("SM-L500")) // Watch 8 Classic
        assertEquals(listOf("home", "quick", "back"), ids("SM-L705F")) // Ultra
        assertEquals(listOf("home", "back"), ids("SM-L310")) // Watch 7
        assertEquals(listOf("home", "quick", "back"), ids("SM-L999", hasQuick = true)) // not out yet
        assertEquals(listOf("home"), KnownWatches.buttons("Google", "Pixel Watch", emptyList(), false, false).map { it.id })
        assertTrue(KnownWatches.buttons("samsung", "SM-L500", emptyList(), false, false)[1].locked)
        assertEquals(listOf("home", "back"), KnownWatches.buttons("samsung", "SM-L500", emptyList(), true, true, play = true).map { it.id })
    }

    /** WearableButtons fails on a real watch without it, which no test here would notice. */
    @Test fun manifestAsksForTheButtonLibrary() {
        val lib = Regex("<uses-library[^>]*>").find(java.io.File("src/main/AndroidManifest.xml").readText())?.value.orEmpty()
        assertTrue(lib, "\"com.google.android.wearable\"" in lib && "required=\"false\"" in lib)
    }

    @Test fun keysOnlyCountForButtonsThatExist() {
        val classic = KnownWatches.buttons("samsung", "SM-L500", emptyList(), true, true)
        assertEquals("back", KnownWatches.idOf(KeyEvent.KEYCODE_BACK, classic))
        assertEquals("back", KnownWatches.idOf(KeyEvent.KEYCODE_STEM_PRIMARY, classic))
        assertEquals("quick", KnownWatches.idOf(KeyEvent.KEYCODE_STEM_1, classic))
        assertNull(KnownWatches.idOf(KeyEvent.KEYCODE_STEM_1, KnownWatches.buttons("samsung", "SM-L310", emptyList(), false, false)))
        assertNull(KnownWatches.idOf(KeyEvent.KEYCODE_BACK, KnownWatches.buttons("Google", "Pixel Watch", emptyList(), false, false)))
    }

    @Test fun pressAgainOrLetGoSends() {
        var t = 0L
        var on = false
        val log = mutableListOf<String>()
        val p = TalkPress({ t }, { on }, { on = true; log += "start" }, { on = false; log += "send" })
        p.down(); t += 100; p.up() // a short press keeps listening
        assertEquals(listOf("start"), log)
        t += 3_000; p.down(); t += 900; p.up()
        assertEquals(listOf("start", "send"), log)
        p.down(); t += 2_000; p.up() // held like the screen
        assertEquals(listOf("start", "send", "start", "send"), log)
    }

    @Test fun quickButtonEventsAreOnePressEach() {
        val log = mutableListOf<Boolean>()
        val q = QuickPresses { log += it }
        q.event(QuickPresses.DOWN); q.event(QuickPresses.UP); q.event(QuickPresses.CLICK)
        assertEquals(listOf(true, false), log)
        log.clear()
        q.event(QuickPresses.CLICK) // a watch that only reports the click
        assertEquals(listOf(true, false), log)
        log.clear()
        q.event(QuickPresses.DOWN); q.event(QuickPresses.LONG); q.event(QuickPresses.UP)
        assertEquals(listOf(true, false), log)
    }

    /** Not made visible: the logo on it never stops moving, so a drawn screen would keep the test waiting for ever. */
    private fun opened() = Robolectric.buildActivity(WatchActivity::class.java).create().start().resume()

    /** The Quick button is ours only while the app is on screen. */
    @Test fun quickButtonIsGivenBack() {
        ShadowBuild.setManufacturer("samsung")
        ShadowBuild.setModel("SM-L500")
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val own = "com.samsung.example/com.samsung.example.Flashlight"
        Settings.Global.putString(app.contentResolver, SideButtons.SETTING, own)
        val screen = opened()
        assertTrue(Settings.Global.getString(app.contentResolver, SideButtons.SETTING).endsWith("QuickButtonService"))
        screen.pause()
        assertEquals(own, Settings.Global.getString(app.contentResolver, SideButtons.SETTING))
        assertFalse(app.getSharedPreferences("opencoms_buttons", Context.MODE_PRIVATE).contains("quick_before"))
    }

    /** The app was killed (crash, update) while it had the button. */
    @Test fun quickButtonIsGivenBackAtTheNextStart() {
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val own = "com.samsung.example/com.samsung.example.Flashlight"
        val mine = android.content.ComponentName(app, QuickButtonService::class.java).flattenToString()
        app.getSharedPreferences("opencoms_buttons", Context.MODE_PRIVATE).edit().putString("quick_before", own).commit()
        Settings.Global.putString(app.contentResolver, SideButtons.SETTING, mine)
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        try {
            SideButtons(app).recover()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
        assertEquals(own, Settings.Global.getString(app.contentResolver, SideButtons.SETTING))
    }

    /** The log is how we find out over adb what a real watch does. */
    @Test fun logsTheButtonsItFound() {
        ShadowBuild.setManufacturer("samsung")
        ShadowBuild.setModel("SM-L500")
        opened()
        val said = ShadowLog.getLogsForTag(SideButtons.TAG).map { it.msg }
        assertTrue("$said", "SM-L500 has home=normal, quick=talk (locked), back=normal" in said)
    }

    @Test fun boundBottomButtonIsKeptAndSwipesStillLeave() {
        ShadowBuild.setManufacturer("samsung")
        ShadowBuild.setModel("SM-L500")
        val a = opened().get()
        fun press(flags: Int = 0) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { a.sideButton(KeyEvent(0, 0, it, KeyEvent.KEYCODE_BACK, 0, 0, 1, 0, flags)) }
        assertEquals("goes back until something is chosen", listOf(false, false), press())
        app.buttons.choices = ButtonChoices(mapOf("back" to ButtonActions.NEXT))
        assertEquals(listOf(true, true), press())
        assertEquals("a swipe", listOf(false, false), press(KeyEvent.FLAG_VIRTUAL_HARD_KEY))
    }
}
