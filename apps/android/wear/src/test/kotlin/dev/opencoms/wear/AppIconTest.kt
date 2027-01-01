package dev.opencoms.wear

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class AppIconTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun draw(d: Drawable, size: Int, name: String): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(b))
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return b
    }

    @Test fun launcherIcon() {
        val icon = context.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
        assertNotNull("themed icons need a one-color version", icon.monochrome)
        val b = draw(icon, 432, "watch-icon")
        assertEquals("the radio is yellow", Color.rgb(0xFF, 0xCA, 0x25), b.getPixel(216, 150))
        assertEquals("DEV across it, because this is the GitHub build", Color.WHITE, b.getPixel(60, 234))
    }

    /** Google Play wants the app's icon, 48 dp, on black while a watch app starts. */
    @Test fun startScreen() {
        val start = context.packageManager.getActivityInfo(ComponentName(context, WatchActivity::class.java), 0).theme
        assertEquals(R.style.Theme_OpenComs_Starting, start)
        val splash = context.getDrawable(R.drawable.splash) as LayerDrawable
        val dp = context.resources.displayMetrics.density
        assertEquals((48 * dp).toInt(), splash.getLayerWidth(0)); assertEquals((48 * dp).toInt(), splash.getLayerHeight(0))
        assertTrue(splash.getDrawable(0) is AdaptiveIconDrawable)
    }

    /** Android shows only the outline of this icon, so everything around the radio has to be see-through. */
    @Test fun notificationIcon() {
        val b = draw(context.getDrawable(R.drawable.ic_notification)!!, 96, "watch-icon-notification")
        assertEquals(0, Color.alpha(b.getPixel(2, 2)))
        assertEquals("the dots are holes", 0, Color.alpha(b.getPixel(48, 52)))
        assertTrue(Color.alpha(b.getPixel(48, 34)) > 250)
    }
}
