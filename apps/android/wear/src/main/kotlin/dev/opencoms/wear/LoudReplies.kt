package dev.opencoms.wear

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import dev.opencoms.ui.ReplySound

/**
 * Replies on the watch. They play as media because Galaxy watches keep a separate
 * assistant volume that apps can't reach (it was 0 on a Watch 7). Speech is mixed
 * much quieter than music, so it also gets a lift for the small speaker.
 */
class LoudReplies(context: Context) : ReplySound(context.getSystemService(AudioManager::class.java).generateAudioSessionId()) {
    // Kept here: it works for as long as something holds on to it.
    private val lift = runCatching {
        LoudnessEnhancer(session).apply {
            setTargetGain(LIFT_MB)
            enabled = true
        }
    }.onFailure { Log.w("OpenComsVoice", "no loudness lift on this watch", it) }.getOrNull()

    private companion object {
        /** 6 dB, in hundredths. The effect holds back peaks instead of clipping them. */
        const val LIFT_MB = 600
    }
}
