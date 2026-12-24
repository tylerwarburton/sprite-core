package dev.opencoms.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import dev.opencoms.protocol.AudioOut
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** How replies sound: as media, the volume people know. The watch adds a lift of its own on a fixed [session]. */
open class ReplySound(val session: Int = AudioManager.AUDIO_SESSION_ID_GENERATE) {
    val attributes: AudioAttributes =
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
}

/** Plays 24 kHz mono PCM16 as it arrives. */
class PcmPlayer(private val sound: ReplySound = ReplySound()) : AudioOut {
    private var track: AudioTrack? = null
    private var written = 0

    @Synchronized
    private fun open(): AudioTrack = track ?: AudioTrack.Builder()
        .setAudioAttributes(sound.attributes)
        .setSessionId(sound.session)
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(VoiceWire.VOICE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setBufferSizeInBytes(maxOf(VoiceWire.VOICE_RATE, AudioTrack.getMinBufferSize(VoiceWire.VOICE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build().also {
            it.play()
            track = it
            written = 0
        }

    override suspend fun write(pcm: ByteArray) = withContext(Dispatchers.IO) {
        val t = open()
        var at = 0
        while (at < pcm.size) {
            coroutineContext.ensureActive()
            // Non-blocking, so stop() takes effect at once.
            val n = t.write(pcm, at, pcm.size - at, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) return@withContext
            at += n
            written += n / 2
            if (n == 0) delay(20)
        }
    }

    override suspend fun drain() {
        val t = synchronized(this) { track } ?: return
        try {
            // A short clip only starts once its buffer is full, unless the track is told no more is coming.
            t.stop()
            var last = -1
            var still = 0
            while (t.playbackHeadPosition < written && still < 25) {
                still = if (t.playbackHeadPosition == last) still + 1 else 0
                last = t.playbackHeadPosition
                delay(20)
            }
        } catch (_: IllegalStateException) {
            // stopped meanwhile
        }
        release(t)
    }

    override fun stop() {
        val t = synchronized(this) { track } ?: return
        try { t.pause(); t.flush() } catch (_: IllegalStateException) { }
        release(t)
    }

    @Synchronized
    private fun release(t: AudioTrack) {
        if (track === t) track = null
        t.release()
    }
}

/** Android's own voice. Only used when no speech service is linked or it fails. */
class BuiltInVoice(context: Context, private val sound: ReplySound = ReplySound()) {
    private val ready = CompletableDeferred<Boolean>()
    private val speaking = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    @Volatile var available = true
        private set

    private val tts = TextToSpeech(context.applicationContext) { status ->
        available = status == TextToSpeech.SUCCESS
        if (!available) Log.w("OpenComsTts", "TTS init failed: $status")
        ready.complete(available)
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) = end(id)
            override fun onStop(id: String, interrupted: Boolean) = end(id)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String) = end(id)
            override fun onError(id: String, errorCode: Int) = end(id)
        })
    }

    private fun end(id: String) { speaking.remove(id)?.complete(Unit) }

    suspend fun say(text: String) {
        if (!ready.await()) return
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        speaking[id] = done
        tts.language = Locale.getDefault()
        tts.setSpeechRate(1.05f)
        tts.setAudioAttributes(sound.attributes)
        val params = Bundle().apply {
            if (sound.session != AudioManager.AUDIO_SESSION_ID_GENERATE) putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, sound.session)
        }
        if (tts.speak(text, TextToSpeech.QUEUE_ADD, params, id) != TextToSpeech.SUCCESS) end(id)
        done.await()
    }

    fun stop() { if (ready.isCompleted) tts.stop() }
}
