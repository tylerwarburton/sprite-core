package dev.opencoms.wear

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.opencoms.ui.Log
import android.content.Context
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * One press of the talk button: records on the watch, and the phone turns it into
 * text ([SpeechToPhone]). Recording starts at once and is kept until the phone is
 * listening, so the first words aren't lost. Callbacks come on the main thread, onFinal exactly once.
 */
class PhoneListener(
    context: Context,
    private val agent: String,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String?) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onMicOpen: () -> Unit,
    /** Why there are no words, for the person to read. Comes just before onFinal. */
    private val onProblem: (String) -> Unit = {},
    /** Whether words can come back while the person talks. */
    private val onLive: (Boolean) -> Unit = {},
    /** The connection failed: here is all the sound, to send it later. Comes just before onFinal. */
    private val onKept: (ByteArray) -> Unit = {},
) {
    private val phone = PhoneVoice.get(context)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val speech = SpeechToPhone(
        scope, { phone.ear(agent) }, { t -> main.post { if (!over) onPartial(t) } }, SystemClock::elapsedRealtime,
        onLive = { on -> main.post { if (!over) onLive(on) } },
    )
    @Volatile private var recording = false
    private var over = false
    private var released = false
    @Volatile private var problem: String? = null
    /** Not one sample was above zero: Android gives silence when something blocks the microphone. */
    @Volatile private var silent = true

    fun start() {
        recording = true
        scope.launch { record() }
        scope.launch { finish(speech.run()) }
    }

    /** Button released: the phone finishes the sentence. */
    fun stop() {
        released = true
        // People let go while the last word is still being said.
        main.postDelayed({ recording = false }, TAIL_MS)
    }

    /** What was already let go isn't lost: it goes to [onKept]. */
    fun cancel() {
        if (over) return
        over = true
        release()
        if (released && problem == null) keep()
    }

    private fun keep(): Boolean {
        val all = speech.all()
        if (silent || all.size < SHORTEST) return false
        onKept(all)
        return true
    }

    private fun record() {
        try {
            var opens = 0
            // Now and then Android takes the microphone away in the middle. The person is still talking.
            while (recording || opens == 0) {
                if (opens++ >= MAX_OPENS || !listen()) break
            }
            if (silent && problem == null) problem = "The microphone is blocked. Check the watch's privacy settings."
        } catch (e: IllegalStateException) {
            Log.w(TAG, "microphone failed: ${e.message}")
            problem = MIC_BUSY
        } finally {
            // Without a microphone there's still a button to let go of, but nothing more to wait for.
            speech.end()
        }
    }

    /** Records until the button is released, or the microphone stops by itself. False when it didn't open. */
    @SuppressLint("MissingPermission") // WatchActivity asks before it starts
    private fun listen(): Boolean {
        val min = AudioRecord.getMinBufferSize(VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceWire.MIC_RATE),
        )
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) {
                // What was said before it went away still counts.
                if (silent) problem = MIC_BUSY
                return false
            }
            mic.startRecording()
            main.post { if (!over) onMicOpen() }
            val buf = ShortArray(VoiceWire.MIC_RATE / 10)
            while (recording) {
                val n = mic.read(buf, 0, buf.size)
                if (n <= 0) {
                    Log.w(TAG, "the microphone stopped by itself: $n")
                    break
                }
                val bytes = ByteArray(n * 2)
                var sum = 0.0
                for (i in 0 until n) {
                    val s = buf[i].toInt()
                    sum += s.toDouble() * s
                    bytes[2 * i] = s.toByte()
                    bytes[2 * i + 1] = (s shr 8).toByte()
                }
                if (sum > 0) silent = false
                speech.add(bytes)
                val db = 20 * log10(sqrt(sum / n) / 32768 + 1e-6)
                val level = ((db + 55) / 40).toFloat().coerceIn(0f, 1f)
                main.post { if (!over) onLevel(level) }
            }
            return true
        } finally {
            mic.release()
        }
    }

    private fun finish(text: String?) = main.post {
        if (over) return@post
        over = true
        release()
        val kept = text.isNullOrBlank() && problem == null && speech.again && keep()
        Log.i(TAG, "heard ${text?.length ?: 0} characters, kept for later=$kept")
        if (text.isNullOrBlank()) (if (kept && speech.away) Unsent.SAVED_NO_PHONE else if (kept) Unsent.SAVED else problem ?: speech.problem)?.let(onProblem)
        onFinal(text)
    }

    private fun release() {
        recording = false
        main.removeCallbacksAndMessages(null)
        scope.cancel()
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val TAIL_MS = 300L
        /** 0.3 s of sound. Less isn't a word. */
        private const val SHORTEST = 9_600
        private const val MAX_OPENS = 5
        private const val MIC_BUSY = "The microphone is busy. Try again."
    }
}
