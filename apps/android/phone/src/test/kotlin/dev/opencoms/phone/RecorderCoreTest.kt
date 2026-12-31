package dev.opencoms.phone

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import dev.opencoms.protocol.Recording
import dev.opencoms.ui.RecorderCore
import dev.opencoms.ui.RecordingFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RecorderCoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files by lazy { RecordingFiles(tmp.root) }
    private val core by lazy { RecorderCore(context, files, deaf = { "Can't hear" }) }

    private fun later(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    /** The phone went off in the middle: the person hears of it, and only once. */
    @Test fun aRecordingThatWasCutOffIsSpokenOf() {
        files.save(Recording("a", 1_000))
        files.sound("a").writeBytes(ByteArray(10))
        assertEquals("a", core.finished().single().id)
        assertEquals(RecorderCore.ENDED_EARLY, core.problem.value)
        core.say(null)
        core.finished()
        assertNull(core.problem.value)
    }

    @Test fun oneThatWasStoppedIsNotSpokenOf() {
        files.save(Recording("a", 1_000, 5, ended = true))
        files.sound("a").writeBytes(ByteArray(10))
        core.finished()
        assertNull(core.problem.value)
    }

    /** Sound time leaves pauses out, clock time counts them, and both go on from the start. */
    @Test fun allTimesComeFromOneClock() {
        core.begin(onBroken = {})
        val started = core.now.value!!.recording.startedAt
        val tick = SystemClock.elapsedRealtime()
        later(3_600_000)
        assertTrue(core.mark("phone"))
        core.pause(true)
        later(60_000)
        core.pause(false)
        later(10_000)
        assertTrue(core.mark("phone"))
        val r = core.now.value!!.recording
        assertEquals(listOf(3_600_000L, 3_600_000L, 3_600_000L, 3_610_000L), r.events.map { it.at })
        assertEquals(listOf(3_600_000L, 3_600_000L, 3_660_000L, 3_670_000L), r.events.map { it.time - started })
        assertEquals(3_670_000L, SystemClock.elapsedRealtime() - tick)
        core.end(RecorderCore.STOPPED)
    }

    @Test fun noUpdateWhileRecording() {
        val updates = Updates(context, CoroutineScope(Dispatchers.Unconfined), recording = { true })
        @Suppress("UNCHECKED_CAST")
        (Updates::class.java.getDeclaredField("_release").apply { isAccessible = true }.get(updates) as MutableStateFlow<AppRelease?>).value = RELEASE
        updates.installPhone()
        assertEquals(Install.Failed(RecorderCore.UPDATE_LATER), updates.install.value)
    }

    private companion object {
        val FILE = AppFile("https://example.com/a.apk", "00", 1)
        val RELEASE = AppRelease("0.1.999", Int.MAX_VALUE, FILE, FILE)
    }
}
