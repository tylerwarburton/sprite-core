package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var finished = false

    /** The button is still down. */
    private var held = false
    /** The recognizer is between two stretches of speech, so there is nothing to wait for on release. */
    private var idle = false
    /** Speech from before a pause. The recognizer ends itself at every pause; the message only ends on release. */
    private var kept = ""
    private var partial = ""
    private var failures = 0

    fun start() {
        cancel()
        finished = false
        held = true
        kept = ""
        partial = ""
        failures = 0
        if (phone.flags.stt) {
            Log.i(TAG, "talking: the phone listens")
            viaPhone = PhoneListener(context, agent(), onPartial, ::finish, onLevel).also { it.start() }
            return
        }
        Log.i(TAG, "talking: the watch's own recognizer listens")
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                Log.i(TAG, "recognizer error $error, held=$held")
                // 6 and 7 only mean nobody spoke for a while.
                if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) failures++
                stretchDone(partial)
            }
            override fun onResults(results: Bundle?) {
                failures = 0
                stretchDone(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() } ?: partial)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { partial = it; onPartial(joined(kept, it)) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer = sr
        listen()
    }

    private fun listen() {
        idle = false
        recognizer?.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L),
        )
    }

    private fun stretchDone(text: String) {
        if (finished) return
        kept = joined(kept, text)
        partial = ""
        if (!held) {
            finish(kept)
            return
        }
        idle = true
        if (failures < MAX_FAILURES) main.postDelayed({ if (held && !finished) listen() }, if (failures > 0) 200 else 0)
    }

    /** Released the button: stop and deliver what we heard. */
    fun stop() {
        held = false
        viaPhone?.let { it.stop(); return }
        if (idle) {
            finish(kept)
            return
        }
        recognizer?.stopListening()
        main.postDelayed({ finish(joined(kept, partial)) }, 5_000)
    }

    fun cancel() {
        held = false
        finished = true
        main.removeCallbacksAndMessages(null)
        viaPhone?.cancel()
        viaPhone = null
        recognizer?.destroy()
        recognizer = null
    }

    private fun finish(text: String?) {
        if (finished) return
        finished = true
        main.removeCallbacksAndMessages(null)
        Log.i(TAG, "heard ${text?.length ?: 0} characters")
        onFinal(text)
        viaPhone = null
        recognizer?.destroy()
        recognizer = null
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val MAX_FAILURES = 3

        internal fun joined(a: String, b: String): String = listOf(a.trim(), b.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
