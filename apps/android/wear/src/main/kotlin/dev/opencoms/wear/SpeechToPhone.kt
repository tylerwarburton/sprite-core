package dev.opencoms.wear

import dev.opencoms.ui.Log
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
 * quiet (Android can freeze the phone's app in the middle), a new one hears the whole message again. Nothing about the
 * connection ends a message before the button is released. After that it always comes to an end, whatever hangs.
 */
internal class SpeechToPhone(
    private val scope: CoroutineScope,
    private val connect: suspend () -> PhoneEar,
    private val onPartial: (String) -> Unit,
    private val now: () -> Long,
    /** Whether words can come back while the person talks. */
    private val onLive: (Boolean) -> Unit = {},
    /** After release, how long a phone that says it's still at it gets. */
    private val mostMs: Long = MOST_MS,
) {
    private val sound = ArrayList<ByteArray>()
    private val size = MutableStateFlow(0)
    private val ended = MutableStateFlow(false)
    private var last: String? = null
    @Volatile private var busyAt: Long? = null

    /** Why there are no words, for the person to read. */
    @Volatile var problem: String? = null
        private set

    /** There are no words because of the connection. The same sound may work later. */
    @Volatile var again = true
        private set

    /** No phone was there at the last try, or it couldn't be reached: a phone that is off can look as if it were there. */
    @Volatile var away = false
        private set

    fun add(pcm: ByteArray) = synchronized(sound) {
        sound += pcm
        size.value = sound.size
    }

    /** Everything said so far. */
    fun all(): ByteArray = synchronized(sound) {
        java.io.ByteArrayOutputStream().also { out -> sound.forEach(out::write) }.toByteArray()
    }

    /** Released, and all the sound is in. */
    fun end() { ended.value = true }

    /** The words, once the button is released. Null when there are none: then [again] says if it was the connection. */
    suspend fun run(): String? {
        val over = CompletableDeferred<Unit>()
        val tries = scope.launch { try { keepTrying() } finally { over.complete(Unit) } }
        val limit = scope.launch {
            ended.first { it }
            val released = now()
            delay(LIMIT_MS)
            // On a weak signal the phone can need longer, and says so.
            while (now() - released < mostMs && busyAt?.let { now() - it < BUSY_MS } == true) delay(1_000)
            over.complete(Unit)
        }
        try {
            over.await()
        } finally {
            tries.cancel()
            limit.cancel()
        }
        // Half a message can mean something else than all of it.
        return if (again) null else last
    }

    private suspend fun keepTrying() {
        var first = true
        var triesSinceEnd = 0
        var weak = false
        while (true) {
            var none = false
            if (ended.value) triesSinceEnd++
            try {
                attempt(first)
                again = false
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "phone speech to text failed after ${size.value} pieces of sound, released=${ended.value}: ${e.message}")
                none = e is PhoneAway
                away = none || e is Unreached
                weak = e is Weak
                problem = when (e) {
                    is PhoneAway, is Unreached -> WatchHub.NO_PHONE
                    is Weak -> "Your phone has no signal. Try again."
                    is Slow -> "Your phone took too long. Try again."
                    else -> "Lost the phone while you talked. Try again."
                }
            }
            onLive(false)
            first = false
            // The phone tried for a while already.
            if (triesSinceEnd >= 2 || ended.value && weak) return
            // Until the button is released there's time, and asking for a phone that is gone costs battery.
            if (none && !ended.value) withTimeoutOrNull(AWAY_MS) { ended.first { it } } else delay(AGAIN_MS)
            Log.i(TAG, "asking the phone again, with everything said so far")
        }
    }

    private class Unreached(why: String) : IOException(why)
    private class Slow(why: String) : IOException(why)
    /** The phone has the sound, but no signal itself. */
    private class Weak(why: String) : IOException(why)

    private suspend fun attempt(first: Boolean) {
        val ear = withTimeoutOrNull(CONNECT_MS) { connect() } ?: throw Unreached("no connection in time")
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
                    if (e.busy == true) {
                        busyAt = now()
                        if (answerBy.value != null) answerBy.value = now() + ANSWER_MS
                        onLive(false)
                    }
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
                    // To the phone a broken connection can look like the end of the message.
                    if (e.final != null && !ended.value) throw IOException("the phone stopped listening too early")
                    e.final?.let {
                        problem = null
                        if (it.isNotBlank()) last = it
                    }
                    e.error?.let {
                        Log.w(TAG, "phone: $it")
                        if (e.again == true) throw Weak(it)
                        // Nothing will come of this one, but that's no reason to interrupt.
                        ended.first { it }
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
        onLive(true)
        onPartial(text)
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val LOOK_MS = 250L
        private const val CONNECT_MS = 5_000L
        /** A tenth of a second of sound that takes this long isn't slow Bluetooth: nobody takes it. */
        const val STUCK_MS = 4_000L
        /** Unless the phone says that it's still at it. */
        const val ANSWER_MS = 10_000L
        private const val AGAIN_MS = 500L
        private const val AWAY_MS = 2_000L
        /** After the button is released, the person waits no longer than this, unless the phone says it's still at it. */
        const val LIMIT_MS = 20_000L
        const val MOST_MS = 60_000L
        /** The phone says so every few seconds. */
        private const val BUSY_MS = 8_000L
    }
}
