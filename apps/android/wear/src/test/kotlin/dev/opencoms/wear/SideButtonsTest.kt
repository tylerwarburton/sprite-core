package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.ButtonChoices
import dev.opencoms.protocol.ButtonSetup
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
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w219dp-h219dp-small-notlong-round-watch-xhdpi")
class SideButtonsTest {
    private val app get() = ApplicationProvider.getApplicationContext<WatchApp>()
    private fun ids(model: String, hasQuick: Boolean = false) = KnownWatches.buttons("samsung", model, emptyList(), hasQuick, true).map { it.id }

    @Test fun knownWatches() {
        assertEquals(listOf("home", "quick", "back", "face1", "face2"), ids("SM-L500")) // Watch 8 Classic
        assertEquals(listOf("home", "quick", "back", "face1", "face2"), ids("SM-L705F")) // Ultra
        assertEquals(listOf("home", "back"), ids("SM-L310")) // Watch 7
        assertEquals(listOf("home", "quick", "back", "face1", "face2"), ids("SM-L999", hasQuick = true)) // not out yet
        assertEquals(listOf("home"), KnownWatches.buttons("Google", "Pixel Watch", emptyList(), false, false).map { it.id })
        assertTrue(KnownWatches.buttons("samsung", "SM-L500", emptyList(), false, false)[1].locked)
        assertEquals("also once unlocked", listOf("quick", "face1", "face2"), KnownWatches.buttons("samsung", "SM-L500", emptyList(), true, true).filter { it.developer }.map { it.id })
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

    private fun press(kind: Int, count: Int = 1) =
        Robolectric.buildService(QuickButtonService::class.java, Intent().putExtra(QuickButtonService.EVENT, kind).putExtra(QuickButtonService.COUNT, count)).startCommand(0, 1)

    private fun started() = generateSequence { shadowOf(app).nextStartedActivity }.map { it.component?.className }.toList()
    private fun passedOn() = generateSequence { shadowOf(app).nextStartedService }.filter { it.component?.packageName == "com.samsung.android.wear.shealth" }.map { it.getIntExtra(QuickButtonService.EVENT, -1) }.toList()

    /** A Watch 8 Classic after ButtonSetup.COMMAND. */
    private fun unlocked() {
        ShadowBuild.setManufacturer("samsung")
        ShadowBuild.setModel("SM-L500")
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        ShadowSettings.setCanDrawOverlays(true)
        Settings.Global.putString(app.contentResolver, SideButtons.SETTING, SideButtons.SAMSUNG_DEFAULT)
    }

    @Test fun onTheWatchFaceOnePressOpensAndTwoAreSamsungs() {
        unlocked()
        opened().pause()
        assertTrue("stays ours", Settings.Global.getString(app.contentResolver, SideButtons.SETTING).endsWith("QuickButtonService"))
        started(); passedOn()
        press(QuickPresses.DOWN, 0); press(QuickPresses.UP, 0); press(QuickPresses.CLICK)
        assertEquals(listOf(WatchActivity::class.java.name), started())
        assertEquals(emptyList<Int>(), passedOn())
        press(QuickPresses.MULTI, 2)
        assertEquals(emptyList<String>(), started())
        assertEquals("as if pressed once", listOf(QuickPresses.CLICK), passedOn())
    }

    /** The permission would allow far more, so nothing else may start using it unnoticed. */
    @Test fun onlyTheButtonSettingIsEverChanged() {
        val writes = java.io.File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().filter { Regex("Settings\\.(Global|Secure|System)\\.put").containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" }
        }.toList()
        assertEquals(listOf("SideButtons.kt: Settings.Global.putString(context.contentResolver, SETTING, value)"), writes)
    }

    /** ButtonSetup.UNDO on a watch where OpenComs had the button. */
    @Test fun undoneItIsLockedAgain() {
        unlocked()
        opened().pause()
        shadowOf(app).denyPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        ShadowSettings.setCanDrawOverlays(false)
        Settings.Global.putString(app.contentResolver, SideButtons.SETTING, ButtonSetup.SAMSUNG)
        opened().pause()
        assertEquals(listOf("quick", "face1", "face2"), app.buttons.all.filter { it.locked }.map { it.id })
        assertEquals(ButtonSetup.SAMSUNG, Settings.Global.getString(app.contentResolver, SideButtons.SETTING))
    }

    /** The phone says both presses are Samsung's: then the button isn't ours at all. */
    @Test fun aButtonNobodyWantsGoesBack() {
        unlocked()
        app.buttons.choices = ButtonChoices(mapOf("face1" to ButtonActions.NORMAL))
        opened().pause()
        assertEquals(SideButtons.SAMSUNG_DEFAULT, Settings.Global.getString(app.contentResolver, SideButtons.SETTING))
    }

    /** Android would swallow the press, so Samsung gets it. */
    @Test fun withoutLeaveToOpenThePressIsPassedOn() {
        unlocked()
        ShadowSettings.setCanDrawOverlays(false)
        opened().pause(); started(); passedOn()
        press(QuickPresses.CLICK)
        assertEquals(emptyList<String>(), started())
        assertEquals(listOf(QuickPresses.CLICK), passedOn())
    }

    @Test fun aPressThatBeganInTheAppIsNotOneOnTheWatchFace() {
        unlocked()
        app.buttons.choices = ButtonChoices(mapOf("quick" to ButtonActions.REPLAY))
        val screen = opened(); started()
        press(QuickPresses.DOWN, 0)
        screen.pause()
        press(QuickPresses.CLICK)
        assertEquals(emptyList<String>(), started())
    }

    @Test fun talkingStartsOnceAndOnlyForAPress() {
        unlocked()
        app.buttons.choices = ButtonChoices(mapOf("face1" to ButtonActions.TALK))
        opened().pause()
        assertFalse(app.buttons.talkNow())
        press(QuickPresses.CLICK)
        assertTrue(app.buttons.talkNow())
        assertFalse(app.buttons.talkNow())
    }

    /** The log is how we find out over adb what a real watch does. */
    @Test fun logsTheButtonsItFound() {
        ShadowBuild.setManufacturer("samsung")
        ShadowBuild.setModel("SM-L500")
        opened()
        val said = ShadowLog.getLogsForTag(SideButtons.TAG).map { it.msg }
        assertTrue("$said", "SM-L500 has home=normal, quick=talk (locked), back=normal, face1=open (locked), face2=normal (locked)" in said)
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
