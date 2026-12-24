package dev.opencoms.phone

import android.util.Log
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.HeardEvent
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SpeechRequest
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.InputStream
import java.io.OutputStream

/** Does speech for the watch, one Data Layer channel per sentence or per button press (see [VoiceWire]). */
class VoiceChannelService : WearableListenerService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != VoiceWire.PATH_STT && channel.path != VoiceWire.PATH_TTS) return
        val client = Wearable.getChannelClient(applicationContext)
        val voice = VoiceCenter.get(applicationContext)
        scope.launch {
            try {
                val input = client.getInputStream(channel).await()
                val output = client.getOutputStream(channel).await()
                input.use { i -> output.use { o -> if (channel.path == VoiceWire.PATH_TTS) speak(voice, i, o) else listen(voice, i, o) } }
            } catch (e: Exception) {
                Log.i(TAG, "watch voice channel ended: ${e.message}")
            }
        }
    }

    private suspend fun speak(voice: VoiceCenter, input: InputStream, output: OutputStream) {
        val req = Protocol.json.decodeFromString(SpeechRequest.serializer(), readLine(input))
        var started = false
        try {
            voice.stream(req.agent, req.text) { pcm ->
                if (!started) output.write(VoiceWire.TTS_OK)
                started = true
                output.write(pcm)
                output.flush()
            }
        } catch (e: Exception) {
            if (started) throw e
            output.write(VoiceWire.TTS_FAILED)
            output.write((e.message ?: "no answer").toByteArray())
        }
    }

    private suspend fun listen(voice: VoiceCenter, input: InputStream, output: OutputStream) {
        val req = Protocol.json.decodeFromString(SpeechRequest.serializer(), readLine(input))
        fun tell(e: HeardEvent) = synchronized(output) {
            runCatching {
                output.write((Protocol.json.encodeToString(HeardEvent.serializer(), e) + "\n").toByteArray())
                output.flush()
            }
        }
        val press = SpeechPress(
            open = { onPartial, onFinal, onError -> voice.listen(req.agent, onPartial, onFinal, onError) },
            onPartial = { tell(HeardEvent(partial = it)) },
        )
        try {
            val buf = ByteArray(3_200) // 0.1 s
            while (true) {
                var n = 0
                while (n < buf.size) {
                    val r = input.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                if (n > 1) press.audio(buf.copyOf(n - n % 2))
                if (n < buf.size) break
            }
            val heard = press.finish()
            Log.i(TAG, "heard ${press.millis} ms of speech as ${heard.getOrNull()?.length ?: 0} characters")
            heard.onSuccess { tell(HeardEvent(final = it)) }
                .onFailure { Log.w(TAG, "speech to text failed: ${it.message}"); tell(HeardEvent(error = voice.problem.value ?: Problems.voice(it.message))) }
        } finally {
            press.cancel()
        }
    }

    private fun readLine(input: InputStream): String {
        val line = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) return line.toString("UTF-8")
            line.write(b)
        }
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
