package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.opencoms.ui.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Writes down what is said, and opens the microphone by itself. */
internal interface Ear {
    val available: Boolean
    /** Listens until [over] and gives all the words. Throws [EarProblem] when it can't. */
    suspend fun hear(over: () -> Boolean, onWords: (String) -> Unit, onLoud: (Float) -> Unit): String
}

/** [message] is for the person. */
internal class EarProblem(message: String) : IllegalStateException(message)

/**
 * The speech recognition that comes with the phone, for someone without a speech service. It ends itself at every pause,
 * so it is started again until the person is done. The watch does the same in VoiceInput.
 */
internal class PhoneEar(private val context: Context) : Ear {
    override val available: Boolean get() = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    /** How one stretch of speech is going. Everything here runs on the main thread, where Android wants it. */
    private class Stretch {
        var words = ""
        var ended = false
        var error: Int? = null
    }

    override suspend fun hear(over: () -> Boolean, onWords: (String) -> Unit, onLoud: (Float) -> Unit): String = withContext(Dispatchers.Main) {
        val sr = SpeechRecognizer.createSpeechRecognizer(context)
        try {
            var kept = ""
            var failures = 0
            while (!over()) {
                val now = Stretch()
                sr.setRecognitionListener(listener(now, { onWords(Dictation.join(kept, it)) }, onLoud))
                sr.startListening(ASK)
                var waited = 0L
                var stopped = false
                while (!now.ended && waited < LAST_WORDS_MS) {
                    delay(TICK_MS)
                    if (stopped) waited += TICK_MS
                    if (!stopped && over()) {
                        stopped = true
                        sr.stopListening()
                    }
                }
                kept = Dictation.join(kept, now.words)
                val error = now.error
                if (error == null || error in NOBODY_SPOKE) {
                    failures = 0
                    continue
                }
                if (over()) break
                Log.i(TAG, "the phone's recognizer stopped: error $error")
                if (++failures < MAX_FAILURES) delay(200) else if (kept.isEmpty()) throw EarProblem(why(error)) else break
            }
            kept
        } finally {
            sr.destroy()
        }
    }

    private fun listener(now: Stretch, onPart: (String) -> Unit, onLoud: (Float) -> Unit) = object : RecognitionListener {
        private fun first(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
        override fun onPartialResults(partialResults: Bundle?) {
            first(partialResults)?.let { now.words = it; onPart(it) }
        }
        override fun onResults(results: Bundle?) {
            first(results)?.let { now.words = it; onPart(it) }
            now.ended = true
        }
        override fun onError(error: Int) {
            now.error = error
            now.ended = true
        }
        override fun onRmsChanged(rmsdB: Float) = onLoud(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun why(error: Int) = when (error) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "No signal, and your phone needs it to write down what you say."
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The microphone is busy. Close other apps that use it."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Your phone's speech recognition may not use the microphone. Allow it in Android's settings."
        else -> "Your phone's speech recognition didn't work. Try again."
    }

    private companion object {
        const val TAG = "OpenComsVoice"
        const val TICK_MS = 50L
        /** How long the last words may take after the person is done. */
        const val LAST_WORDS_MS = 5_000L
        const val MAX_FAILURES = 3
        /** Must be an Int: Google's recognizer ignores a Long and ends at the first short pause. */
        const val SILENCE_MS: Int = 5_000
        val NOBODY_SPOKE = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        val ASK: Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
    }
}
