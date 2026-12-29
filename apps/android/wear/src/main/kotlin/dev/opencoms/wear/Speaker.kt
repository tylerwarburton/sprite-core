package dev.opencoms.wear

import android.content.Context
import dev.opencoms.ui.Log
import dev.opencoms.protocol.Character
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.SpeechPipeline
import dev.opencoms.ui.BuiltInVoice
import dev.opencoms.ui.PcmPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Speaks a reply segment by segment and publishes which segment (and so which
 * emotion) is playing, so the face can animate along. The voice comes from
 * the phone ([PhoneVoice]); Android's own voice only fills in when that fails.
 */
class Speaker(context: Context) {
    data class Playing(val agent: String, val emotion: String?, val segment: Int)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing.asStateFlow()

    private val _fallback = MutableStateFlow<String?>(null)
    /** Why the watch had to use its own voice last time; null when the phone's voice worked. */
    val fallback: StateFlow<String?> = _fallback.asStateFlow()

    private val sound = LoudReplies(context)
    private val builtIn = BuiltInVoice(context, sound)
    val available: Boolean get() = builtIn.available

    /** Enough for the longest short answer; released as soon as it's quiet. */
    private val awake = StayAwake(context, "talking", 120_000)

    private val pipeline = SpeechPipeline(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        source = PhoneVoice.get(context),
        out = PcmPlayer(sound),
        builtIn = builtIn::say,
        onPlaying = { p ->
            _playing.value = p?.let { Playing(it.agent, it.emotion, it.index) }
            awake.set(p != null)
        },
        onFallback = {
            if (it != null) Log.w("OpenComsVoice", "talking with the watch's own voice: $it")
            _fallback.value = it
        },
    )

    /**
     * append = queue after what's already playing (streamed reply parts) instead of interrupting.
     * agent = the contact id, which decides whose voice is used.
     * first = how many segments of the same answer were spoken before these.
     */
    fun speak(body: MsgAgentBody, character: Character, append: Boolean = false, agent: String = character.id, first: Int = 0) {
        // An error, or a picture without words.
        if (body.problem != null || body.spoken.isBlank()) return
        if (!append) builtIn.stop()
        val segs = body.segments
        pipeline.speak(segs.mapIndexed { i, s -> SpeechPipeline.Piece(agent, s.text, s.emotion, first + i) }, append)
        // Already now, before the first sound: whoever kept the watch awake for this answer lets go.
        awake.set(true)
    }

    fun stop() {
        pipeline.stop()
        builtIn.stop()
    }
}
