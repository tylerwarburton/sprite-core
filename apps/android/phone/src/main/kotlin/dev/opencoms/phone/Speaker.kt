package dev.opencoms.phone

import android.content.Context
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
 * the linked speech service ([VoiceCenter]); Android's own voice only fills in when that fails.
 */
class Speaker(context: Context) {
    data class Playing(val agent: String, val emotion: String?, val segment: Int)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing.asStateFlow()

    private val builtIn = BuiltInVoice(context)
    val available: Boolean get() = builtIn.available

    private val pipeline = SpeechPipeline(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        source = VoiceCenter.get(context),
        out = PcmPlayer(),
        builtIn = builtIn::say,
        onPlaying = { p -> _playing.value = p?.let { Playing(it.agent, it.emotion, it.index) } },
    )

    /**
     * append = queue after what's already playing (streamed reply parts) instead of interrupting.
     * agent = the contact id, which decides whose voice is used.
     */
    fun speak(body: MsgAgentBody, character: Character, append: Boolean = false, agent: String = character.id) {
        // An error, or a picture without words.
        if (body.problem != null || body.spoken.isBlank()) return
        if (!append) builtIn.stop()
        val segs = body.segments
        pipeline.speak(segs.mapIndexed { i, s -> SpeechPipeline.Piece(agent, s.text, s.emotion, i) }, append)
    }

    fun stop() {
        pipeline.stop()
        builtIn.stop()
    }
}
