package dev.opencoms.phone

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComputerWatchTest {
    private val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val shade = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val watch by lazy { ComputerWatch(app, Notifier(app)) }
    private val shown: Notification? get() = shade.getNotification(ComputerWatch.ID, 0)

    @Before fun clean() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.getSharedPreferences("opencoms_away", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun saysNothingUntilAsked() {
        repeat(3) { watch.looked(false) }
        assertNull(shown)
        assertFalse(watch.on.value)
    }

    @Test fun saysOnceThatItStoppedAndTakesItBack() {
        watch.named("mobile-ai")
        watch.set(true)
        watch.looked(false)
        assertNull("could be a restart", shown)
        watch.looked(null)
        assertNull("the phone was offline", shown)
        watch.looked(false)
        assertEquals("mobile-ai stopped answering", shown!!.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("the watch shows it too", 0, shown!!.flags and Notification.FLAG_LOCAL_ONLY)
        Notifier(app).cancel(ComputerWatch.ID) // swiped away
        // Also after the app was closed in between.
        ComputerWatch(app, Notifier(app)).looked(false)
        assertNull(shown)
        watch.looked(true)
        repeat(2) { watch.looked(false) }
        assertTrue(shown != null)
        watch.looked(true)
        assertNull(shown)
    }

    @Test fun looksOnlyWhileItIsOn() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        watch.set(true)
        assertTrue(jobs.allPendingJobs.any { it.service.className == ComputerWatchJob::class.java.name && it.isPeriodic && it.isPersisted })
        assertTrue(ComputerWatch(app, Notifier(app)).on.value)
        watch.set(false)
        assertTrue(jobs.allPendingJobs.none { it.service.className == ComputerWatchJob::class.java.name })
    }
}
