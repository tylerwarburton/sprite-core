package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Hold-to-talk speech recognition. When the phone has a speech service linked,
 * the watch only records and the phone listens ([PhoneListener]). Otherwise the
 * on-device recognizer is used; WatchActivity falls back to the system voice
 * input screen when the watch has none.
 */
class VoiceInput(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String?) -> Unit,
    private val onLevel: (Float) -> Unit,
    /** the contact being talked to, so the phone can use that AI's own speech service */
    private val agent: () -> String = { "" },
) {
    private val phone = PhoneVoice.get(context)
    private var viaPhone: PhoneListener? = null

    private val onWatch: Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(context)
    } catch (e: Exception) {
        false
    }

    val available: Boolean get() = phone.flags.stt || onWatch

    private var recognizer: SpeechRecognizer? = null
    private var lastPartial: String? = null
    private var finished = false

    fun start() {
        cancel()
        finished = false
        lastPartial = null
        if (phone.flags.stt) {
            viaPhone = PhoneListener(context, agent(), onPartial, ::finish, onLevel).also { it.start() }
            return
        }
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                Log.i(TAG, "recognizer error $error")
                finish(lastPartial)
            }
            override fun onResults(results: Bundle?) {
                finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: lastPartial)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { lastPartial = it; onPartial(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        sr.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L),
        )
        recognizer = sr
    }

    /** Released the button: stop and deliver what we heard. */
    fun stop() {
        viaPhone?.stop()
        recognizer?.stopListening()
    }

    fun cancel() {
        viaPhone?.cancel()
        viaPhone = null
        recognizer?.destroy()
        recognizer = null
    }

    private fun finish(text: String?) {
        if (finished) return
        finished = true
        onFinal(text)
        viaPhone = null
        recognizer?.destroy()
        recognizer = null
    }

    companion object { private const val TAG = "OpenComsVoice" }
}
