package dev.opencoms.wear

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.Wearable
import android.content.Context
import dev.opencoms.protocol.HeardEvent
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SpeechRequest
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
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
) {
    private val phone = PhoneVoice.get(context)
    private val channels = Wearable.getChannelClient(context)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val speech = SpeechToPhone(scope, ::connect, { t -> main.post { if (!over) onPartial(t) } }, SystemClock::elapsedRealtime)
    @Volatile private var recording = false
    private var over = false
    @Volatile private var problem: String? = null
    /** Not one sample was above zero: Android gives silence when something blocks the microphone. */
    @Volatile private var silent = true

    fun start() {
        recording = true
        scope.launch { record() }
        scope.launch { finish(speech.run()) }
    }

    /** Button released: the phone finishes the sentence, or we use what we have after a few seconds. */
    fun stop() {
        // People let go while the last word is still being said.
        main.postDelayed({ recording = false }, TAIL_MS)
    }

    fun cancel() {
        over = true
        release()
    }

    @SuppressLint("MissingPermission") // WatchActivity asks before it starts
    private fun record() {
        val min = AudioRecord.getMinBufferSize(VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceWire.MIC_RATE),
        )
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) {
                problem = MIC_BUSY
                return
            }
            mic.startRecording()
            main.post { if (!over) onMicOpen() }
            val buf = ShortArray(VoiceWire.MIC_RATE / 10)
            while (recording) {
                val n = mic.read(buf, 0, buf.size)
                if (n <= 0) break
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
            if (silent && problem == null) problem = "The microphone is blocked. Check the watch's privacy settings."
        } catch (e: IllegalStateException) {
            Log.w(TAG, "microphone failed: ${e.message}")
            problem = MIC_BUSY
        } finally {
            mic.release()
            // Without a microphone there's still a button to let go of, but nothing more to wait for.
            speech.end()
        }
    }

    private suspend fun connect(): PhoneEar {
        val ch = phone.open(VoiceWire.PATH_STT)
        try {
            val output = channels.getOutputStream(ch).await()
            val input = channels.getInputStream(ch).await().bufferedReader()
            val ear = object : PhoneEar {
                override suspend fun write(pcm: ByteArray) {
                    output.write(pcm)
                    output.flush()
                }
                override suspend fun done() = output.close()
                override suspend fun read() = input.readLine()?.let { Protocol.json.decodeFromString(HeardEvent.serializer(), it) }
                override fun close() = phone.close(ch)
            }
            ear.write((Protocol.json.encodeToString(SpeechRequest.serializer(), SpeechRequest(agent)) + "\n").toByteArray())
            return ear
        } catch (e: Throwable) {
            phone.close(ch)
            throw e
        }
    }

    private fun finish(text: String?) = main.post {
        if (over) return@post
        over = true
        release()
        Log.i(TAG, "heard ${text?.length ?: 0} characters")
        if (text.isNullOrBlank()) (problem ?: speech.problem)?.let(onProblem)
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
        private const val MIC_BUSY = "The microphone is busy. Try again."
    }
}
