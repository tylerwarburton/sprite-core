package dev.opencoms.phone

import dev.opencoms.protocol.Problems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Whether a speech service really talks and listens with what is linked. Null = not tried yet. */
data class VoiceCheck(val talks: Part? = null, val hears: Part? = null) {
    sealed interface Part
    data object Busy : Part
    data object Works : Part
    /** It isn't meant to do this. */
    data object Unused : Part
    data class Failed(val why: String) : Part

    val busy get() = talks == Busy || hears == Busy
    val works get() = talks == Works && (hears == Works || hears == Unused)
    val failed get() = talks is Failed || hears is Failed

    companion object {
        fun failed(why: String?) = Failed(Problems.voice(why))
    }
}

/**
 * Tries both directions for real: the service says a few words, then has to understand its own recording.
 * [say] gives 24 kHz sound; [open] starts listening and calls back once; null = it only speaks.
 */
internal suspend fun tryOut(
    say: suspend (String, suspend (ByteArray) -> Unit) -> Unit,
    open: (((String) -> Unit, (String) -> Unit) -> Listening)?,
    waitMs: Long = 20_000,
): VoiceCheck {
    val sound = ByteArrayOutputStream()
    try {
        withTimeoutOrNull(waitMs) { say("Hello, can you hear me?") { sound.write(it) } } ?: throw IOException("No answer.")
        if (sound.size() < 9_600) throw IOException("No sound came back.")
    } catch (e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        // What a dropped call says when it took too long.
        return VoiceCheck(VoiceCheck.failed(e.message.takeIf { it != "Canceled" }), null)
    }
    if (open == null) return VoiceCheck(VoiceCheck.Works, VoiceCheck.Unused)
    val heard = CompletableDeferred<Result<String>>()
    val session = open({ heard.complete(Result.success(it)) }, { heard.complete(Result.failure(IOException(it))) })
    try {
        // Half a second of silence, so the last word isn't cut off.
        val pcm = resample(sound.toByteArray(), 24_000, 16_000) + ByteArray(16_000)
        for (at in pcm.indices step 3_200) {
            session.audio(pcm.copyOfRange(at, minOf(at + 3_200, pcm.size)))
            delay(30)
        }
        session.finish()
        val result = withTimeoutOrNull(waitMs) { heard.await() } ?: Result.failure(IOException("No answer."))
        return VoiceCheck(
            VoiceCheck.Works,
            result.fold({ if (it.isBlank()) VoiceCheck.failed("It didn't understand the test words.") else VoiceCheck.Works }, { VoiceCheck.failed(it.message) }),
        )
    } finally {
        session.cancel()
    }
}
