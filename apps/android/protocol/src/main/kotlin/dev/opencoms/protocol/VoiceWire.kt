package dev.opencoms.protocol

import kotlinx.serialization.Serializable

/**
 * Speech between watch and phone. The watch only records and plays; the phone
 * talks to the speech services and holds every key and setting.
 *
 * Audio runs on its own Data Layer channels, never inside envelopes:
 * - [PATH_STT]: the watch writes one [SpeechRequest] JSON line, then 16 kHz mono
 *   PCM16 until it closes its side. The phone answers with [HeardEvent] JSON lines.
 * - [PATH_TTS]: the watch writes one [SpeechRequest] JSON line. The phone answers
 *   [TTS_OK] and 24 kHz mono PCM16, or [TTS_FAILED] and the reason as UTF-8 text.
 * - [PATH_CONFIG]: a data item holding [VoiceFlags] JSON, so the watch knows
 *   before you press the button whether the phone is set up for speech. A short
 *   problem doesn't change it: the watch asks, and hears the reason.
 */
object VoiceWire {
    const val PATH_STT = "/opencoms/voice/stt"
    const val PATH_TTS = "/opencoms/voice/tts"
    const val PATH_CONFIG = "/opencoms/voice/config"
    const val CONFIG_KEY = "flags"
    const val MIC_RATE = 16_000
    const val VOICE_RATE = 24_000
    const val TTS_FAILED = 0
    const val TTS_OK = 1
}

@Serializable
data class SpeechRequest(val agent: String = "", val text: String = "")

/** Exactly one field is set. [partial] is everything heard so far, not only the new words. */
@Serializable
data class HeardEvent(val partial: String? = null, val final: String? = null, val error: String? = null)

@Serializable
data class VoiceFlags(val stt: Boolean = false, val tts: Boolean = false)

/** Turns arbitrary byte chunks into whole 16-bit samples, carrying an odd byte over. */
class SampleAligner {
    private var carry: Byte? = null

    fun align(chunk: ByteArray): ByteArray {
        val c = carry
        val all = if (c == null) chunk else byteArrayOf(c) + chunk
        carry = if (all.size % 2 == 1) all.last() else null
        return if (carry == null) all else all.copyOf(all.size - 1)
    }
}
