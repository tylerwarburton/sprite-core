package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.opencoms.ui.Log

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
    /** Why nothing was heard, when that's known. Comes just before [onFinal]. */
    private val onProblem: (String) -> Unit = {},
    /** Whether words can come back while the person talks. */
    private val onLive: (Boolean) -> Unit = {},
    /** The connection failed: whom it was for, and all the sound. */
    private val onKept: (String, ByteArray) -> Unit = { _, _ -> },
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
    private var pressedAt = 0L

    fun start() {
        cancel()
        finished = false
        held = true
        kept = ""
        partial = ""
        failures = 0
        pressedAt = SystemClock.elapsedRealtime()
        if (phone.flags.stt) {
            Log.i(TAG, "talking: the phone listens")
            val to = agent()
            viaPhone = PhoneListener(context, to, onPartial, ::finish, onLevel, ::micOpen, onProblem, onLive, onKept = { onKept(to, it) }).also { it.start() }
            return
        }
        Log.i(TAG, "talking: the watch's own recognizer listens")
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = micOpen()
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

    /** The microphone opens a moment after the press, so a short tick says "talk now". */
    private fun micOpen() {
        if (pressedAt == 0L || !held) return
        Log.i(TAG, "microphone open ${SystemClock.elapsedRealtime() - pressedAt} ms after the press")
        pressedAt = 0L
        try {
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    private fun listen() {
        idle = false
        recognizer?.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS),
        )
    }

    private fun stretchDone(text: String) {
        if (finished) return
        kept = joined(kept, text)
        partial = ""
        if (!held) {
            finishAlone()
            return
        }
        idle = true
        if (failures < MAX_FAILURES) main.postDelayed({ if (held && !finished) listen() }, if (failures > 0) 200 else 0)
    }

    /** The watch's own recognizer is done. When it only failed, "I didn't catch that" would be wrong. */
    private fun finishAlone() {
        if (kept.isEmpty() && failures > 0) onProblem("The watch couldn't write that down by itself. Check its internet, then try again.")
        finish(kept)
    }

    /** Released the button: stop and deliver what we heard. */
    fun stop() {
        held = false
        viaPhone?.let { it.stop(); return }
        if (idle) {
            finishAlone()
            return
        }
        recognizer?.stopListening()
        main.postDelayed({ finish(joined(kept, partial)) }, 5_000)
    }

    /** The next message starts before the last one is through: that one goes on by itself. */
    fun setAside() {
        if (viaPhone != null) cancel() else finish(joined(kept, partial))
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

        /** Must be an Int: Google's recognizer ignores a Long and ends at the first short pause. */
        private const val SILENCE_MS: Int = 5_000

        internal fun joined(a: String, b: String): String = listOf(a.trim(), b.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
