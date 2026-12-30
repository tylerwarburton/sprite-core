package dev.opencoms.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Turns text into 24 kHz mono PCM16. Throws when it can't, and the built-in voice takes over. */
fun interface SpeechSource {
    suspend fun stream(agent: String, text: String, onAudio: suspend (ByteArray) -> Unit)
}

interface AudioOut {
    suspend fun write(pcm: ByteArray)
    /** Returns once everything written has been heard. */
    suspend fun drain()
    fun stop()
}

/**
 * Speaks pieces in order. The next piece is fetched while the current one plays,
 * so sentences follow each other without a gap. A piece the source can't voice is
 * read by [builtIn] instead, so a reply is never silent.
 */
class SpeechPipeline(
    private val scope: CoroutineScope,
    private val source: SpeechSource,
    private val out: AudioOut,
    private val builtIn: suspend (String) -> Unit,
    private val onPlaying: (Piece?) -> Unit,
    private val firstAudioTimeoutMs: Long = 8_000,
    /** Why the last piece needed [builtIn]; null once the source speaks again. */
    private val onFallback: (String?) -> Unit = {},
) {
    data class Piece(val agent: String, val text: String, val emotion: String?, val index: Int)

    private class Queued(val piece: Piece) {
        val audio = Channel<ByteArray>(Channel.UNLIMITED)
        @Volatile var problem: String? = null
    }

    private class Session(val fetch: Channel<Queued>, val play: Channel<Queued>, val waiting: AtomicInteger, val job: Job)

    private var session: Session? = null
    /** The source was too slow for this reply, so the rest of it doesn't wait that long again. */
    @Volatile private var slow = false

    /** append = queue after what's playing; otherwise interrupt it. */
    @Synchronized
    fun speak(pieces: List<Piece>, append: Boolean) {
        if (!append) stop()
        val s = session ?: open().also { session = it }
        for (p in pieces) {
            if (p.text.isBlank()) continue
            val q = Queued(p)
            s.waiting.incrementAndGet()
            s.fetch.trySend(q)
            s.play.trySend(q)
        }
    }

    @Synchronized
    fun stop() {
        session?.job?.cancel()
        session = null
        out.stop()
        onPlaying(null)
    }

    private fun open(): Session {
        slow = false
        val fetch = Channel<Queued>(Channel.UNLIMITED)
        val play = Channel<Queued>(Channel.UNLIMITED)
        val waiting = AtomicInteger()
        val job = scope.launch {
            launch { for (q in fetch) fetch(q) }
            launch {
                for (q in play) {
                    onPlaying(q.piece)
                    play(q)
                    if (waiting.decrementAndGet() == 0) onPlaying(null)
                }
            }
        }
        return Session(fetch, play, waiting, job)
    }

    private suspend fun fetch(q: Queued) {
        val aligner = SampleAligner()
        try {
            source.stream(q.piece.agent, q.piece.text) { chunk ->
                val whole = aligner.align(chunk)
                if (whole.isNotEmpty()) q.audio.trySend(whole)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            q.problem = e.message
            // Closing with nothing sent makes the built-in voice read this piece.
        } finally {
            q.audio.close()
        }
    }

    private suspend fun play(q: Queued) {
        val first = withTimeoutOrNull(if (slow) firstAudioTimeoutMs / 8 else firstAudioTimeoutMs) { q.audio.receiveCatching().getOrNull() }
        if (first == null) {
            q.audio.cancel()
            if (q.problem == null) slow = true
            onFallback(q.problem ?: "no sound in time")
            builtIn(q.piece.text)
            return
        }
        slow = false
        onFallback(null)
        out.write(first)
        for (chunk in q.audio) out.write(chunk)
        out.drain()
    }
}
