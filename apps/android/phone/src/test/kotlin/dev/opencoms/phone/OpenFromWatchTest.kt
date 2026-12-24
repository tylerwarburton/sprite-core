package dev.opencoms.phone

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.OpenRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OpenFromWatchTest {
    private val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val shade = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val open = OpenFromWatch(app, Notifier(app)) { listOf(Hub.Contact("pc:claude", "Claude", "claude", ""), Hub.Contact("pc:openclaw", "Ronnie", "openclaw", "")) }

    private fun lock(on: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(on)

    private fun installClaude() {
        val pkg = AgentApps.packages.getValue("claude")
        val pm = shadowOf(app.packageManager)
        pm.installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = "Claude" }
        })
        val main = ComponentName(pkg, "$pkg.Main")
        pm.addActivityIfNotPresent(main)
        pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
    }

    @Test fun `an unlocked phone only answers`() {
        lock(false)
        val a = open.onRequest(OpenRequest("1", chat = "pc:claude"))
        assertEquals("1", a.id); assertEquals(false, a.locked); assertNull("not installed", a.app)
        assertEquals(0, shade.size())
    }

    @Test fun `a locked phone gets a notification that opens the same thing`() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        lock(true)
        val r = OpenRequest("1", chat = "pc:claude")
        assertEquals(true, open.onRequest(r).locked)
        val n = shade.getNotification(OpenFromWatch.NOTIFICATION, 0)
        assertEquals(r.link, shadowOf(n.contentIntent).savedIntent.dataString)
    }

    @Test fun `a web page waits in the notification too`() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        lock(true)
        open.onRequest(OpenRequest("1", url = "file:///sdcard/a"))
        assertEquals(0, shade.size())
        open.onRequest(OpenRequest("1", url = "https://example.com/a"))
        val tap = shadowOf(shade.getNotification(OpenFromWatch.NOTIFICATION, 0).contentIntent).savedIntent
        assertEquals("https://example.com/a", tap.dataString); assertNull("the browser's", tap.component)
    }

    @Test fun `offers the agent's own app only where there is one`() {
        installClaude()
        assertEquals("Claude", open.onRequest(OpenRequest("1", chat = "pc:claude")).app)
        assertNull("already going there", open.onRequest(OpenRequest("1", chat = "pc:claude", app = true)).app)
        assertNull(open.onRequest(OpenRequest("1", chat = "pc:openclaw")).app)
        assertNull(open.onRequest(OpenRequest("1", ask = "x")).app)
    }

    /** The demo contact has no app, so nothing else may open. */
    @Test fun `the link never leaves OpenComs without an app to go to`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java, OpenFromWatch.intent(app, OpenRequest("", chat = "demo", app = true))).setup().get()
        assertNull(shadowOf(activity).nextStartedActivity)
    }
}
