package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** One connection to a speech service, as [SpeechPress] uses it. */
interface Listening {
    fun audio(pcm: ByteArray)
    fun finish()
    fun cancel()
}

/**
 * One press of the talk button. Keeps the sound, so when the service drops out
 * halfway, a new connection hears the whole message again and nothing is lost.
 */
class SpeechPress(
    private val open: (onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit) -> Listening?,
    private val onPartial: (String) -> Unit,
    private val timeoutMs: Long = 9_000,
    // Connections report while holding their own lock, so their news is handled on another thread.
    private val events: ExecutorService = Executors.newSingleThreadExecutor(),
) {
    private val sound = java.io.ByteArrayOutputStream()
    private val result = CompletableDeferred<Result<String>>()
    private var live: Listening? = null
    private var tries = 0
    private var finishing = false
    private var best = ""
    /** Both connections broke while the person still talks: one more hears everything at the end. */
    private var broken = false

    val millis: Int get() = sound.size() / 32

    init { connect() }

    @Synchronized
    private fun connect() {
        tries++
        val mine = tries
        val l = open(
            { t -> later { partial(mine, t) } },
            { t -> later { if (mine == tries) result.complete(Result.success(t)) } },
            { why -> later { dropped(mine, why) } },
        )
        if (l == null) {
            result.complete(Result.failure(IOException("no speech service linked")))
            return
        }
        live = l
        val all = sound.toByteArray()
        for (at in all.indices step 3_200) l.audio(all.copyOfRange(at, minOf(at + 3_200, all.size)))
        if (finishing) l.finish()
    }

    @Synchronized
    private fun partial(from: Int, text: String) {
        if (from != tries) return
        // While a second connection catches up, the words already on screen stay.
        if (text.length >= best.length || from == 1) {
            best = text
            onPartial(text)
        }
    }

    @Synchronized
    private fun dropped(from: Int, why: String) {
        if (from != tries || result.isCompleted) return
        if (tries < 2) connect()
        else if (!finishing) broken = true
        else result.complete(if (best.isEmpty()) Result.failure(IOException(why)) else Result.success(best))
    }

    @Synchronized
    fun audio(pcm: ByteArray) {
        sound.write(pcm)
        live?.audio(pcm)
    }

    suspend fun finish(): Result<String> {
        synchronized(this) {
            finishing = true
            if (broken) connect() else live?.finish()
        }
        return withTimeoutOrNull(timeoutMs) { result.await() }
            ?: synchronized(this) { if (best.isEmpty()) Result.failure(IOException("the speech service didn't answer")) else Result.success(best) }
    }

    @Synchronized
    fun cancel() {
        live?.cancel()
        events.shutdown()
    }

    private fun later(f: () -> Unit) {
        // Refused after cancel(), when nobody is listening any more.
        try { events.execute(f) } catch (_: RejectedExecutionException) { }
    }
}

/**
 * One connection: feed 16 kHz audio with [audio], then call [finish].
 * Exactly one of [onFinal] / [onError] is called, unless it is cancelled first.
 */
class SttSession(
    private val dialect: SttDialect,
    key: String,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onError: (String) -> Unit,
) : Listening {
    private val heard = Transcript()
    private val timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    private val waiting = ArrayDeque<ByteArray>()
    private var ready = false
    private var finishing = false
    private var over = false
    private var quiet: java.util.concurrent.ScheduledFuture<*>? = null
    private var ws: WebSocket? = null

    // Callbacks take the same lock, so none of them runs before ws is set.
    init { synchronized(this) { ws = connect(key) } }

    private fun connect(key: String): WebSocket = speechHttp.newWebSocket(dialect.request(key), object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            dialect.hello.forEach { webSocket.send(it) }
            if (dialect.readyType == null) markReady(webSocket)
        }
        override fun onMessage(webSocket: WebSocket, text: String) = message(webSocket, text)
        // Google sends its JSON in binary frames.
        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = message(webSocket, bytes.utf8())
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = closed(response?.let { "error ${it.code}" } ?: t.message)
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(reason)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
    })

    @Synchronized
    override fun audio(pcm: ByteArray) {
        if (over || finishing) return
        if (ready) ws?.let { send(it, pcm) } else waiting += pcm
    }

    @Synchronized
    override fun finish() {
        if (over || finishing) return
        finishing = true
        heard.done = false
        if (ready) dialect.goodbye.forEach { ws?.send(it) }
        timer.schedule({ settle() }, 6, TimeUnit.SECONDS)
    }

    @Synchronized
    override fun cancel() {
        if (over) return
        over = true
        ws?.cancel()
        timer.shutdownNow()
    }

    private fun send(to: WebSocket, pcm: ByteArray) {
        val out = resample(pcm, 16_000, dialect.rate)
        val frame = dialect.audioFrame(out)
        if (frame != null) to.send(frame) else to.send(okio.ByteString.of(*out))
    }

    @Synchronized
    private fun markReady(to: WebSocket) {
        if (ready || over) return
        ready = true
        while (waiting.isNotEmpty()) send(to, waiting.removeFirst())
        if (finishing) dialect.goodbye.forEach { to.send(it) }
    }

    @Synchronized
    private fun message(from: WebSocket, text: String) {
        if (over) return
        val msg = runCatching { Protocol.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val type = dialect.readyType
        if (type != null && (msg.str("type") == type || msg.str("message_type") == type || type in msg)) {
            markReady(from)
            return
        }
        val before = heard.text
        val hadSettled = heard.hasSettled
        dialect.onMessage(msg, heard)
        val err = heard.error
        when {
            // Mid-message, an error is not the end of what is being said: the caller starts over with the sound it kept.
            err != null && (!finishing || heard.text.isEmpty()) -> end { onError(err) }
            err != null -> settle()
            finishing && heard.done -> settle()
            else -> {
                if (heard.text != before) onPartial(heard.text)
                // Services without a "that was all" message: done once they go quiet after the last words.
                if (finishing && (heard.hasSettled || hadSettled)) {
                    quiet?.cancel(false)
                    quiet = timer.schedule({ settle() }, 700, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    @Synchronized
    private fun closed(why: String?) {
        if (over) return
        if (finishing && (heard.text.isNotEmpty() || ready)) settle() else end { onError(why?.takeIf { it.isNotBlank() } ?: "connection closed") }
    }

    @Synchronized
    private fun settle() {
        if (!over) end { onFinal(heard.text) }
    }

    private fun end(report: () -> Unit) {
        over = true
        ws?.close(1000, null)
        timer.shutdown()
        report()
    }
}
