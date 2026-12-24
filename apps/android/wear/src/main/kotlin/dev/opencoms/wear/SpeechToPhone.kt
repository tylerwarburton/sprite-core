package dev.opencoms.wear

import android.util.Log
import dev.opencoms.protocol.HeardEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** One connection to the phone, which listens. */
internal interface PhoneEar {
    suspend fun write(pcm: ByteArray)
    /** That was all the sound. */
    suspend fun done()
    /** Null when the phone closed the connection. */
    suspend fun read(): HeardEvent?
    /** Also frees a [write] or [read] that is stuck. */
    fun close()
}

/**
 * Gets one message to the phone and its words back. The sound is kept, so when a connection breaks or goes
 * quiet (Android can freeze the phone's app in the middle), a new one hears the whole message again. After the
 * button is released it always comes to an end, whatever hangs.
 */
internal class SpeechToPhone(
    private val scope: CoroutineScope,
    private val connect: suspend () -> PhoneEar,
    private val onPartial: (String) -> Unit,
    private val now: () -> Long,
) {
    private val sound = ArrayList<ByteArray>()
    private val size = MutableStateFlow(0)
    private val ended = MutableStateFlow(false)
    private var last: String? = null

    /** Why there are no words, for the person to read. */
    @Volatile var problem: String? = null
        private set

    fun add(pcm: ByteArray) = synchronized(sound) {
        sound += pcm
        size.value = sound.size
    }

    /** Released, and all the sound is in. */
    fun end() { ended.value = true }

    /** The words, or the best there is. Only returns before [end] when no phone is there to listen. */
    suspend fun run(): String? {
        val over = CompletableDeferred<Unit>()
        val tries = scope.launch { try { keepTrying() } finally { over.complete(Unit) } }
        val limit = scope.launch {
            ended.first { it }
            delay(LIMIT_MS)
            over.complete(Unit)
        }
        try {
            over.await()
        } finally {
            tries.cancel()
            limit.cancel()
        }
        return last
    }

    private suspend fun keepTrying() {
        var first = true
        var triesSinceEnd = 0
        while (true) {
            if (ended.value) triesSinceEnd++
            try {
                attempt(first)
                return
            } catch (e: PhoneAway) {
                Log.w(TAG, "phone speech to text failed: ${e.message}")
                problem = WatchHub.NO_PHONE
                // Nobody is there to hear it, so say so now and not after a long message.
                if (first) return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "phone speech to text failed: ${e.message}")
                problem = if (e is Slow) "Your phone took too long. Try again." else "Lost the phone while you talked. Try again."
            }
            first = false
            if (triesSinceEnd >= 2) return
            delay(AGAIN_MS)
            Log.i(TAG, "asking the phone again, with everything said so far")
        }
    }

    private class Slow(why: String) : IOException(why)

    private suspend fun attempt(first: Boolean) {
        val ear = withTimeoutOrNull(CONNECT_MS) { connect() } ?: throw IOException("no connection in time")
        val answer = CompletableDeferred<HeardEvent>()
        val writingSince = MutableStateFlow<Long?>(null)
        val answerBy = MutableStateFlow<Long?>(null)
        val writer = scope.launch {
            try {
                var i = 0
                while (true) {
                    val pcm = synchronized(sound) { sound.getOrNull(i) }
                    if (pcm == null) {
                        if (ended.value && i == size.value) break
                        combine(size, ended) { n, end -> n > i || end }.first { it }
                        continue
                    }
                    writingSince.value = now()
                    ear.write(pcm)
                    writingSince.value = null
                    i++
                }
                writingSince.value = now()
                ear.done()
                writingSince.value = null
                answerBy.value = now() + ANSWER_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sending sound stopped: ${e.message}")
                writingSince.value = null
                // The phone may have said why before it stopped taking sound.
                answerBy.value = now() + 1_000
            }
        }
        val reader = scope.launch {
            try {
                while (true) {
                    val e = ear.read() ?: throw IOException("the phone closed the connection")
                    e.partial?.let { heard(it, first) }
                    if (e.final != null || e.error != null) {
                        answer.complete(e)
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                answer.completeExceptionally(e)
            }
        }
        try {
            while (true) {
                val e = withTimeoutOrNull(LOOK_MS) { answer.await() }
                if (e != null) {
                    e.final?.let { if (it.isNotBlank()) last = it }
                    e.error?.let {
                        Log.w(TAG, "phone: $it")
                        problem = "Speech to text failed. $it"
                    }
                    return
                }
                writingSince.value?.let { if (now() - it > STUCK_MS) throw IOException("the phone stopped taking sound") }
                answerBy.value?.let { if (now() > it) throw Slow("no answer in time") }
            }
        } finally {
            writer.cancel()
            reader.cancel()
            ear.close()
        }
    }

    private fun heard(text: String, first: Boolean) {
        // While a new connection catches up, the words already on screen stay.
        if (!first && text.length < (last?.length ?: 0)) return
        last = text
        onPartial(text)
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val LOOK_MS = 250L
        private const val CONNECT_MS = 5_000L
        /** A tenth of a second of sound that takes this long isn't slow Bluetooth: nobody takes it. */
        const val STUCK_MS = 4_000L
        /** The phone itself gives up after nine seconds. */
        const val ANSWER_MS = 10_000L
        private const val AGAIN_MS = 500L
        /** After the button is released, this is the end, with whatever was heard. */
        const val LIMIT_MS = 20_000L
    }
}
