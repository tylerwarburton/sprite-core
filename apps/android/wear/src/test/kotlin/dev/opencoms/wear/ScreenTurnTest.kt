package dev.opencoms.wear

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.view.Surface
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Turning the wrist must not turn the screen. The watch's own Orientation setting still counts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w225dp-h225dp-small-notlong-round-watch-xhdpi")
class ScreenTurnTest {
    @get:Rule val rule = createComposeRule()
    private val activities = listOf(WatchActivity::class.java, RecordingActivity::class.java)

    private fun info(activity: Class<*>): ActivityInfo {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return app.packageManager.getActivityInfo(ComponentName(app, activity), 0)
    }

    @Test fun `the screen never follows the sensor`() {
        activities.forEach { assertEquals(ActivityInfo.SCREEN_ORIENTATION_NOSENSOR, info(it).screenOrientation) }
    }

    /** Starting the screen again would cut off someone who is speaking. */
    @Test fun `a turn doesn't start the screen again`() {
        val turns = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT
        activities.forEach { assertEquals(turns, info(it).configChanges and turns) }
    }

    @Test fun `a quarter turn is turned back`() {
        assertEquals(0f, turnBack(Surface.ROTATION_0, Surface.ROTATION_0))
        assertEquals(-90f, turnBack(Surface.ROTATION_90, Surface.ROTATION_0))
        assertEquals(90f, turnBack(Surface.ROTATION_270, Surface.ROTATION_0))
    }

    @Test fun `a watch set for the other wrist stays that way`() {
        assertEquals(0f, turnBack(Surface.ROTATION_180, Surface.ROTATION_180))
        assertEquals(90f, turnBack(Surface.ROTATION_90, Surface.ROTATION_180))
        assertEquals(-90f, turnBack(Surface.ROTATION_270, Surface.ROTATION_180))
    }

    /** Turned a quarter to the left, what was at the top is on the left, and that's where a finger finds it. */
    @Test fun `touches land where things are drawn`() {
        var taps = 0
        rule.setContent {
            Turned(-90f) {
                Box(Modifier.fillMaxSize()) { Box(Modifier.size(40.dp).align(Alignment.TopCenter).clickable { taps++ }) }
            }
        }
        rule.onRoot().performTouchInput { click(Offset(centerX, 10f)) }
        rule.runOnIdle { assertEquals(0, taps) }
        rule.onRoot().performTouchInput { click(Offset(10f, centerY)) }
        rule.runOnIdle { assertEquals(1, taps) }
    }
}
