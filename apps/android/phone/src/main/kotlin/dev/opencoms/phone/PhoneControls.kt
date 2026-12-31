package dev.opencoms.phone

import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.provider.MediaStore
import android.view.KeyEvent
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.ui.Log
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Music, volume and Do Not Disturb for an agent (SPEC.md, "Doing things on the device"), also when the person asked on
 * the watch. Android often ignores these without a word, so each one looks if it happened before it says so.
 */
internal class PhoneControls(
    context: Context,
    /** one of our own voices is speaking, which counts as sound too */
    private val speaking: () -> Boolean,
    /** opens a page, or offers it for a tap; says which, as in [DeviceDidBody.state] */
    private val open: (title: String, page: Intent) -> String,
    private val patienceMs: Long = 4_000,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val bell = context.getSystemService(NotificationManager::class.java)

    suspend fun act(d: DeviceDoBody): String = try {
        when (d.action) {
            "music" -> music(d)
            "volume" -> volume(d.percent)
            "quiet" -> quiet(d.on)
            else -> DeviceDidBody.CANT
        }
    } catch (e: SecurityException) {
        Log.w("OpenComs", "the phone doesn't allow ${d.action}", e)
        DeviceDidBody.CANT
    }

    private suspend fun music(d: DeviceDoBody): String {
        val find = d.find?.trim()
        if (find != null) {
            if (d.press != "play" || find.isEmpty()) return DeviceDidBody.CANT
            val before = playing()
            val search = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, find.take(200))
            val state = open("Play $find", search)
            // Something else played already, so sound says nothing about what they asked for. The app is in front of them.
            return if (state == DeviceDidBody.DONE && (before || !soon { playing() })) DeviceDidBody.WAITING else state
        }
        return when (d.press) {
            "play" -> heard { playing() || (key(KeyEvent.KEYCODE_MEDIA_PLAY) && soon { playing() }) }
            "pause" -> heard { !playing() || (key(KeyEvent.KEYCODE_MEDIA_PAUSE) && soon { !playing() }) }
            "next" -> heard { key(KeyEvent.KEYCODE_MEDIA_NEXT) && soon { playing() } }
            "previous" -> heard { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) && soon { playing() } }
            else -> DeviceDidBody.CANT
        }
    }

    /** The app that played last gets it, as from the button on a headset. */
    private fun key(code: Int): Boolean {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }

    private fun playing(): Boolean {
        val sounds = audio.activePlaybackConfigurations.map { it.audioAttributes }.filter { it.usage == AudioAttributes.USAGE_MEDIA || it.usage == AudioAttributes.USAGE_UNKNOWN }
        val ours = if (speaking() && sounds.any { it.contentType == AudioAttributes.CONTENT_TYPE_SPEECH }) 1 else 0
        return sounds.size > ours
    }

    private suspend fun volume(percent: Int?): String {
        if (percent == null || percent !in 0..100 || audio.isVolumeFixed) return DeviceDidBody.CANT
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        // A little isn't silence.
        val step = (percent * most / 100f).roundToInt().coerceAtLeast(if (percent > 0) 1 else 0)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, AudioManager.FLAG_SHOW_UI)
        return heard { soon { audio.getStreamVolume(AudioManager.STREAM_MUSIC) == step } }
    }

    private suspend fun quiet(on: Boolean?): String {
        if (on == null) return DeviceDidBody.CANT
        fun isOn() = bell.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
        if (isOn() == on) return DeviceDidBody.DONE
        if (bell.isNotificationPolicyAccessGranted) {
            bell.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
            if (soon { isOn() == on }) return DeviceDidBody.DONE
        }
        // Also when the person or a schedule switched it on: Android lets no other app end that.
        val state = open("Switch Do Not Disturb ${if (on) "on" else "off"}", Intent(QUIET_PAGE))
        return if (state == DeviceDidBody.DONE) DeviceDidBody.WAITING else state
    }

    private suspend fun heard(happened: suspend () -> Boolean) = if (happened()) DeviceDidBody.DONE else DeviceDidBody.CANT

    private suspend fun soon(done: () -> Boolean): Boolean {
        val until = System.nanoTime() + patienceMs * 1_000_000
        while (!done()) {
            if (System.nanoTime() > until) return false
            delay(100)
        }
        return true
    }

    companion object {
        val DOES = setOf("music", "volume", "quiet")
        const val QUIET_PAGE = "android.settings.ZEN_MODE_SETTINGS"
    }
}
