package dev.opencoms.phone

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import dev.opencoms.protocol.Character
import dev.opencoms.protocol.MsgAgentBody
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * On-device TTS that speaks a reply segment by segment and publishes which
 * segment (and so which emotion) is playing, so the face can animate along.
 */
class Speaker(context: Context) {
    data class Playing(val agent: String, val emotion: String?, val segment: Int)

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing.asStateFlow()

    @Volatile private var ready = false
    @Volatile var available = true
        private set
    private var pending: Pair<MsgAgentBody, Character>? = null
    private var current: Pair<MsgAgentBody, Character>? = null

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            pending?.let { (b, c) -> pending = null; speak(b, c) }
        } else {
            available = false
            Log.w(TAG, "TTS init failed: $status")
        }
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {
                val (body, c) = current ?: return
                val ix = utteranceId.substringAfterLast('#').toIntOrNull() ?: return
                _playing.value = Playing(c.id, body.segments.getOrNull(ix)?.emotion, ix)
            }

            override fun onDone(utteranceId: String) {
                val (body, _) = current ?: return
                val ix = utteranceId.substringAfterLast('#').toIntOrNull() ?: return
                if (ix >= body.segments.lastIndex) _playing.value = null
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                _playing.value = null
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                _playing.value = null
            }
        })
    }

    fun speak(body: MsgAgentBody, character: Character) {
        if (!ready) {
            pending = body to character
            return
        }
        current = body to character
        val voice = try {
            val voices = tts.voices.orEmpty()
            character.voiceIds.firstNotNullOfOrNull { id -> voices.firstOrNull { it.name == id } }
                ?: character.locale?.let { loc ->
                    voices.firstOrNull { it.locale.toLanguageTag().equals(loc, ignoreCase = true) && !it.isNetworkConnectionRequired }
                }
        } catch (e: Exception) {
            null
        }
        if (voice != null) tts.voice = voice else tts.language = Locale.getDefault()
        tts.setPitch(character.voicePitch)
        tts.setSpeechRate(character.voiceRate)
        val segs = body.segments.ifEmpty { listOf(dev.opencoms.protocol.Segment(body.text, "talking")) }
        segs.forEachIndexed { i, s ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts.speak(s.text, mode, Bundle(), "${body.hashCode()}#$i")
        }
    }

    fun stop() {
        tts.stop()
        _playing.value = null
    }

    companion object { private const val TAG = "OpenComsTts" }
}
