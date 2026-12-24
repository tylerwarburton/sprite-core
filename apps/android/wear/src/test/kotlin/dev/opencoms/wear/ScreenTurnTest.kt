package dev.opencoms.wear

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Turning the wrist must not turn the screen. The watch's own Orientation setting still counts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenTurnTest {
    @Test fun `the screen never follows the sensor`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = app.packageManager.getActivityInfo(ComponentName(app, WatchActivity::class.java), 0)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_NOSENSOR, info.screenOrientation)
    }
}
