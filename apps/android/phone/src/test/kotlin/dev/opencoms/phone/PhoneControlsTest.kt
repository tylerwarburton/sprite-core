package dev.opencoms.phone

import android.app.Application
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.DeviceDoBody
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneControlsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val audio = app.getSystemService(AudioManager::class.java)
    private val bell = app.getSystemService(NotificationManager::class.java)
    private val opened = mutableListOf<Pair<String, Intent>>()
    private var opens = "done"
    private var onOpen = {}
    private var speaking = false
    private val controls = PhoneControls(app, { speaking }, { title, page -> opens.also { opened += title to page; onOpen() } }, patienceMs = 50)

    private fun act(action: String, d: DeviceDoBody.() -> DeviceDoBody) = runBlocking { controls.act(DeviceDoBody("m", action).d()) }
    private fun press(key: String, find: String? = null) = act("music") { copy(press = key, find = find) }
    private fun sounds(vararg content: Int) = shadowOf(audio).setActivePlaybackConfigurationsFor(
        content.map { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(it).build() },
    )
    private fun keys() = shadowOf(audio).dispatchedMediaKeyEvents.filter { it.action == KeyEvent.ACTION_DOWN }.map { it.keyCode }

    private val music = AudioAttributes.CONTENT_TYPE_MUSIC
    private val speech = AudioAttributes.CONTENT_TYPE_SPEECH

    @Test fun `says it plays only when it does`() {
        assertEquals("nothing started", "cant", press("play"))
        assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_PLAY), keys())
        sounds(music)
        assertEquals("done", press("play"))
        assertEquals("done", press("next"))
        assertEquals("it went on playing", "cant", press("pause"))
        assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PAUSE), keys())
        sounds()
        assertEquals("done", press("pause"))
        assertEquals("cant", press("stop"))
    }

    @Test fun `an agent's own voice isn't music, and a podcast is`() {
        speaking = true
        sounds(speech)
        assertEquals("done", press("pause"))
        sounds(speech, speech)
        assertEquals("cant", press("pause"))
        speaking = false
        sounds(speech)
        assertEquals("done", press("play"))
    }

    @Test fun `asks the music app for what they want to hear`() {
        onOpen = { sounds(music) }
        assertEquals("done", press("play", "jazz"))
        val (title, search) = opened.single()
        assertEquals("Play jazz", title)
        assertEquals(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, search.action)
        assertEquals("jazz", search.getStringExtra(SearchManager.QUERY))
        assertEquals("what plays may still be the old song", "waiting", press("play", "rock"))
        sounds()
        onOpen = {}
        assertEquals("the app is open and silent", "waiting", press("play", "rock"))
        opens = "cant"
        assertEquals("no music app", "cant", press("play", "rock"))
        assertEquals("cant", press("pause", "rock"))
    }

    @Test fun `sets how loud it is`() {
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        assertEquals("done", act("volume") { copy(percent = 100) })
        assertEquals(most, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals("done", act("volume") { copy(percent = 1) })
        assertEquals("a little isn't silence", 1, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        for (wrong in listOf(null, -1, 101)) assertEquals("cant", act("volume") { copy(percent = wrong) })
    }

    @Test fun `switches Do Not Disturb once it may, and otherwise opens the page for it`() {
        assertEquals("waiting", act("quiet") { copy(on = true) })
        assertEquals("Switch Do Not Disturb on" to PhoneControls.QUIET_PAGE, opened.single().let { it.first to it.second.action })
        shadowOf(bell).setNotificationPolicyAccessGranted(true)
        assertEquals("done", act("quiet") { copy(on = true) })
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, bell.currentInterruptionFilter)
        assertEquals("done", act("quiet") { copy(on = false) })
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, bell.currentInterruptionFilter)
        assertEquals("only the first one opened a page", 1, opened.size)
        assertEquals("cant", act("quiet") { copy(on = null) })
    }

    @Test fun `every action has someone who does it`() {
        assertTrue(DeviceDoBody.ACTIONS.containsAll(PhoneControls.DOES))
    }
}
