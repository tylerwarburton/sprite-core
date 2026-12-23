package dev.opencoms.phone

import dev.opencoms.protocol.VoiceGetBody
import dev.opencoms.protocol.VoiceStateBody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class Pass(val spare: Int, val max: Int) { LISTEN(1, 3), SPEAK(3, 6) }

/**
 * Single-use passes for ElevenLabs, from a key that stays on the person's own
 * server (SPEC §3, `voice.*`). A few are kept ready so that nobody waits for one.
 */
class VoicePasses(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val waitMs: Long = 6_000,
    /** false = it never left the phone */
    private val send: suspend (VoiceGetBody) -> Boolean,
) {
    private class Ready(val pass: String, val until: Long)
    private class Stock {
        val ready = ArrayDeque<Ready>()
        val waiting = ArrayDeque<CompletableDeferred<String>>()
        var asked = 0
    }

    private val stocks = Pass.entries.associateWith { Stock() }
    private var askedAt = 0L
    private var asks = 0
    /** Every request up to this one has been answered or overtaken by an answer. */
    private var answered = 0
    private var triedAt = Long.MIN_VALUE / 2

    private val _down = MutableStateFlow<String?>(null)
    /** Why there are no passes right now; null while they work. */
    val down: StateFlow<String?> = _down.asStateFlow()

    /** Fill up, and get the list of voices. [spares] = whether passes will be used at all. */
    fun refresh(spares: Boolean) = ask(spares, voices = true)

    /** After a failure: try again now and then, when there is a sign that the computer is back. */
    fun retry() {
        synchronized(this) {
            if (_down.value == null || now() - triedAt < RETRY_MS) return
        }
        refresh(spares = true)
    }

    suspend fun take(kind: Pass): String {
        val stock = stocks.getValue(kind)
        val turn = CompletableDeferred<String>()
        synchronized(this) {
            prune()
            val ready = stock.ready.removeFirstOrNull()
            val why = _down.value
            when {
                ready != null -> turn.complete(ready.pass)
                // It just failed: say so now instead of keeping every sentence waiting.
                why != null && now() - triedAt < AGAIN_MS -> throw IOException(why)
                else -> stock.waiting.addLast(turn)
            }
        }
        ask(spares = true, voices = false)
        try {
            withTimeoutOrNull(waitMs) { turn.await() }?.let { return it }
        } finally {
            synchronized(this) { stock.waiting.remove(turn) }
        }
        val why = "Your computer didn't answer."
        failed(why)
        throw IOException(why)
    }

    fun onState(s: VoiceStateBody) {
        if (!s.available || s.note != null) return failed(s.note ?: "It isn't set up on your computer any more.")
        synchronized(this) {
            val until = now() + ((s.expiresIn ?: 300) - MARGIN_S).coerceAtLeast(0) * 1_000L
            for ((kind, stock) in stocks) {
                stock.asked = 0
                for (pass in if (kind == Pass.LISTEN) s.listen else s.speak) {
                    if (stock.waiting.removeFirstOrNull()?.complete(pass) == null) stock.ready.addLast(Ready(pass, until))
                }
            }
            answered = asks
            _down.value = null
        }
    }

    fun failed(why: String) {
        val left = synchronized(this) {
            _down.value = why
            stocks.values.flatMap { s -> s.asked = 0; s.waiting.toList().also { s.waiting.clear() } }
        }
        left.forEach { it.completeExceptionally(IOException(why)) }
    }

    @Synchronized
    fun clear() {
        stocks.values.forEach { it.ready.clear(); it.asked = 0 }
        _down.value = null
    }

    private fun ask(spares: Boolean, voices: Boolean) {
        val (mine, body) = synchronized(this) {
            prune()
            // An answer that never came doesn't count as on its way.
            if (now() - askedAt > waitMs) stocks.values.forEach { it.asked = 0 }
            fun need(kind: Pass): Int {
                val s = stocks.getValue(kind)
                return ((if (spares) kind.spare else 0) + s.waiting.size - s.ready.size - s.asked).coerceIn(0, kind.max).also { s.asked += it }
            }
            val listen = need(Pass.LISTEN)
            val speak = need(Pass.SPEAK)
            if (listen + speak == 0 && !voices) return
            askedAt = now()
            triedAt = askedAt
            ++asks to VoiceGetBody(listen, speak, if (voices) true else null)
        }
        scope.launch {
            // After a gap in the connection, a request can count as lost many seconds after the computer answered it.
            if (!send(body) && synchronized(this@VoicePasses) { answered < mine }) failed("Your computer isn't connected.")
        }
    }

    private fun prune() {
        stocks.values.forEach { s -> s.ready.removeAll { it.until <= now() } }
    }

    private companion object {
        /** A pass must still be good by the time ElevenLabs sees it. */
        const val MARGIN_S = 60
        const val RETRY_MS = 30_000L
        const val AGAIN_MS = 10_000L
    }
}

/** Keeps the sound while [open] is still getting its pass, so the first words aren't lost. */
class LateListening(scope: CoroutineScope, private val onError: (String) -> Unit, open: suspend () -> Listening) : Listening {
    private val early = ArrayDeque<ByteArray>()
    private var live: Listening? = null
    private var finishing = false
    private var over = false

    private val job = scope.launch {
        try {
            start(open())
        } catch (e: IOException) {
            val tell = synchronized(this@LateListening) { !over.also { over = true } }
            if (tell) onError(e.message ?: "no pass")
        }
    }

    @Synchronized
    private fun start(l: Listening) {
        if (over) return l.cancel()
        live = l
        while (early.isNotEmpty()) l.audio(early.removeFirst())
        if (finishing) l.finish()
    }

    @Synchronized
    override fun audio(pcm: ByteArray) {
        live?.audio(pcm) ?: early.addLast(pcm)
    }

    @Synchronized
    override fun finish() {
        finishing = true
        live?.finish()
    }

    @Synchronized
    override fun cancel() {
        over = true
        job.cancel()
        live?.cancel()
    }
}
