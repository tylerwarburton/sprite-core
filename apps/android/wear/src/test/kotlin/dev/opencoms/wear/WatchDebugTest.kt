package dev.opencoms.wear

import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Alerts
import dev.opencoms.protocol.DebugWire
import dev.opencoms.protocol.LogBook
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDebugTest {
    private val app = ApplicationProvider.getApplicationContext<WatchApp>()
    private val debug = app.hub.debug

    @After fun off() {
        DebugLog.turn(app, false)
        DebugLog.clear()
    }

    @Test fun thePhoneSwitchesItOnAndDeletesItOnce() {
        debug.obey(on = true, cleared = 0)
        Log.i("Test", "first")
        debug.obey(on = true, cleared = 5)
        assertFalse("first" in DebugLog.read())
        Log.i("Test", "second")
        // The phone says the same again each time it starts.
        debug.obey(on = true, cleared = 5)
        assertTrue("second" in DebugLog.read())
        debug.obey(on = false, cleared = 5)
        assertTrue("switched off, it can still be fetched", "second" in DebugLog.read())
    }

    @Test fun itsSettingsComeAfterTheLogAndAreNotKept() {
        val (said, log) = LogBook.lift(DebugWire.SETTINGS, debug.report(1_798_485_678_000))
        assertTrue(said.toString(), said.any { it.startsWith("new message: look") })
        assertTrue(said.toString(), said.any { it.startsWith("allowed: microphone") })
        assertFalse(DebugWire.SETTINGS in log)
        assertFalse(DebugWire.SETTINGS in DebugLog.read())
    }

    @Test fun saysWhatIsPlainlyWrong() {
        assertEquals(emptyList<String>(), WatchSetup().problems())
        val wrong = WatchSetup(microphone = false, volume = 0, quiet = true, alerts = Alerts.SPEAK, unsent = 1).problems()
        assertEquals(wrong.toString(), 4, wrong.size)
        // Nothing is meant to be heard then.
        assertEquals(emptyList<String>(), WatchSetup(volume = 0, quiet = true, alerts = Alerts.BUZZ).problems())
    }
}
