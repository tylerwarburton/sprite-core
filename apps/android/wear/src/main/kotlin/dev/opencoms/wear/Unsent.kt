package dev.opencoms.wear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.opencoms.ui.Log
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.writeWhole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Something that was said and couldn't be sent. [text] is null while only the sound of it is known. */
@Serializable
internal data class UnsentMessage(val id: String, val agent: String, val at: Long, val replyTo: String? = null, val text: String? = null, val tries: Int = 0)

/** What became of the sound of an [UnsentMessage]. */
internal sealed class Heard {
    data class Words(val text: String) : Heard()
    /** It will never work, and why. */
    data class Never(val why: String) : Heard()
    /** Not now. [away]: there was no phone, so it's worth a try as soon as there is one. */
    data class Later(val away: Boolean) : Heard()
}

/** Now and then while something waits, also with the app closed. Wear OS usually says when the phone is back, but not always. */
class UnsentAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Long enough for one try. When the phone answers, sending keeps the watch awake by itself.
        StayAwake(context, "unsent alarm", TRY_MS).set(true)
        val unsent = WatchApp.instance.hub.unsent
        if (unsent.waiting.value.isEmpty()) return
        set(context, true)
        unsent.kick(here = true)
    }

    companion object {
        private const val TRY_MS = 30_000L

        fun set(context: Context, on: Boolean) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(context, 0, Intent(context, UnsentAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (on) alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + Unsent.ALARM_MS, pi) else alarms.cancel(pi)
        }
    }
}

/**
 * Messages that found no phone or no signal. They are saved, oldest first, and go out by themselves: now and then for
 * a while, and whenever the phone shows up or the app is opened.
 */
internal class Unsent(
    private val dir: File,
    private val scope: CoroutineScope,
    private val hear: suspend (UnsentMessage, ByteArray) -> Heard,
    /** Hands the words to the phone. False when it isn't there. */
    private val send: suspend (UnsentMessage, String) -> Boolean,
    private val tell: (agent: String, what: String) -> Unit,
    /** Something waits, so the watch shouldn't sleep for a while. */
    private val awake: (Boolean) -> Unit = {},
    /** Whether the phone answers. Asked before each try: a phone that is off can look as if it were there. */
    private val reach: suspend () -> Boolean = { true },
    /** Something waits, so look again even if the watch sleeps or Android ends the app. */
    private val alarm: (Boolean) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _waiting = MutableStateFlow(load())
    val waiting: StateFlow<List<UnsentMessage>> = _waiting.asStateFlow()

    /** true = the person is here and waits, false = the phone was heard */
    private val wake = Channel<Boolean>(Channel.CONFLATED)
    private var working = false

    /** What still waits from before the app was started. */
    fun start() {
        if (_waiting.value.isNotEmpty()) alarm(true)
        work()
    }

    private fun meta(id: String) = File(dir, "$id.json")
    private fun sound(id: String) = File(dir, "$id.pcm")

    private fun load(): List<UnsentMessage> {
        val files = dir.listFiles().orEmpty()
        val all = files.filter { it.extension == "json" }
            .mapNotNull { f -> runCatching { Protocol.json.decodeFromString(UnsentMessage.serializer(), f.readText()) }.getOrNull() }
        // Sound without its page: the app ended before it was all saved.
        files.filter { f -> all.none { it.id == f.nameWithoutExtension } }.forEach { it.delete() }
        return all.sortedBy { it.at }
    }

    fun add(agent: String, sound: ByteArray, replyTo: String?) = put(UnsentMessage(UUID.randomUUID().toString(), agent, now(), replyTo), sound)

    /** [id]: the one it was first sent with, if it was. */
    fun add(agent: String, text: String, replyTo: String?, id: String = UUID.randomUUID().toString()) = put(UnsentMessage(id, agent, now(), replyTo, text), null)

    /** The phone has it after all. */
    fun arrived(id: String) {
        _waiting.value.firstOrNull { it.id == id }?.let(::remove)
    }

    /** Saved before this returns: the app may be on its way out. */
    private fun put(m: UnsentMessage, pcm: ByteArray?) {
        try {
            dir.mkdirs()
            pcm?.let { p -> FileOutputStream(sound(m.id)).use { it.write(p); it.fd.sync() } }
            save(m)
        } catch (e: java.io.IOException) {
            Log.w(TAG, "can't save a message", e)
            sound(m.id).delete()
            tell(m.agent, "No room to save that. Say it again later.")
            return
        }
        Log.i(TAG, "kept a message for later: ${pcm?.let { "${it.size / 32} ms of sound" } ?: "${m.text?.length} characters"}")
        _waiting.update { it + m }
        while (_waiting.value.size > MOST) remove(_waiting.value.first())
        awake(true)
        alarm(true)
        work()
    }

    private fun save(m: UnsentMessage) = meta(m.id).writeWhole(Protocol.json.encodeToString(UnsentMessage.serializer(), m))

    private fun change(m: UnsentMessage) {
        runCatching { save(m) }.onFailure { Log.w(TAG, "can't save a message", it) }
        _waiting.update { all -> all.map { if (it.id == m.id) m else it } }
    }

    private fun remove(m: UnsentMessage) {
        meta(m.id).delete()
        sound(m.id).delete()
        _waiting.update { all -> all.filterNot { it.id == m.id } }
    }

    /** The phone is there ([here] = false), or the person opened the app. */
    fun kick(here: Boolean) {
        if (_waiting.value.isNotEmpty()) wake.trySend(here)
    }

    @Synchronized
    private fun work() {
        if (working || _waiting.value.isEmpty()) return
        working = true
        scope.launch(Dispatchers.IO) {
            var pause = FIRST_MS
            while (true) {
                val m = next() ?: break
                val later = attempt(m)
                if (later == null) {
                    pause = FIRST_MS
                    continue
                }
                withTimeoutOrNull(pause) {
                    // Whatever just failed, not again in the same second.
                    delay(LEAST_MS)
                    while (!wake.receive() && !later.away) Unit
                }
                pause = (pause * 2).coerceAtMost(if (later.away) AWAY_MS else SLOW_MS)
            }
        }
    }

    @Synchronized
    private fun next(): UnsentMessage? = _waiting.value.firstOrNull().also {
        if (it == null) {
            working = false
            awake(false)
            alarm(false)
        }
    }

    /** Null when [m] is dealt with. */
    private suspend fun attempt(m: UnsentMessage): Heard.Later? {
        if (now() - m.at > KEEP_MS || m.tries >= MOST_TRIES) return giveUp(m, "An earlier message couldn't be sent. Say it again.")
        if (!reach()) return Heard.Later(away = true)
        val heard = m.text?.let { Heard.Words(it) } ?: try {
            hear(m, sound(m.id).readBytes())
        } catch (e: java.io.IOException) {
            Log.w(TAG, "a saved message is gone", e)
            return giveUp(m, "An earlier message couldn't be sent. Say it again.")
        }
        return when (heard) {
            is Heard.Never -> giveUp(m, heard.why)
            is Heard.Later -> {
                // Only a phone that listened costs something, so only that counts.
                if (!heard.away) change(m.copy(tries = m.tries + 1))
                heard
            }
            is Heard.Words -> {
                // Written down once is enough, also when the phone goes away right now.
                val known = m.copy(text = heard.text)
                if (known != m) change(known)
                if (send(known, heard.text)) {
                    Log.i(TAG, "a kept message went out after ${(now() - m.at) / 1000} s")
                    remove(m)
                    null
                } else {
                    Heard.Later(away = true)
                }
            }
        }
    }

    private fun giveUp(m: UnsentMessage, why: String): Heard.Later? {
        Log.w(TAG, "gave up on a kept message: $why")
        remove(m)
        tell(m.agent, why)
        return null
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        const val SAVED = "Message saved. It'll be sent when the connection is back."
        private const val MOST = 20
        private const val MOST_TRIES = 30
        /** Later than this, what was said may no longer be meant. */
        const val KEEP_MS = 12 * 60 * 60_000L
        /** How long the watch stays awake for it. After that it waits for the phone or the person. */
        const val AWAKE_MS = 30 * 60_000L
        const val FIRST_MS = 5_000L
        private const val LEAST_MS = 3_000L
        const val SLOW_MS = 60_000L
        /** Without a phone it only asks if one is there, which costs little. */
        const val AWAY_MS = 20_000L
        const val ALARM_MS = 15 * 60_000L
    }
}
