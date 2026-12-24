package dev.opencoms.wear

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Questions asked on this watch whose answer hasn't come yet. Some take half a minute, and by then Android has
 * frozen the phone's app, which brings the answer, and the screen may be off. So the watch stays [awake] and [nudge]s the
 * phone now and then. An answer that comes within [SPEAK_MS] is spoken, whether the screen is on or not. Real work takes
 * longer: until [WAIT_MS] its answer still comes by itself, with a buzz and a notification.
 */
internal class Waiting(private val scope: CoroutineScope, private val awake: (Boolean) -> Unit, private val nudge: suspend () -> Unit) {
    private val questions = ConcurrentHashMap<String, Job>()
    /** asked so recently that the person still listens for the answer */
    private val fresh = ConcurrentHashMap.newKeySet<String>()

    fun asked(id: String) {
        awake(true)
        fresh += id
        questions[id] = scope.launch {
            repeat((SPEAK_MS / NUDGE_MS).toInt()) {
                delay(NUDGE_MS)
                nudge()
            }
            fresh -= id
            repeat(((WAIT_MS - SPEAK_MS) / SLOW_NUDGE_MS).toInt()) {
                delay(SLOW_NUDGE_MS)
                nudge()
            }
            over(id)
        }
    }

    fun isFor(replyTo: String?) = replyTo != null && replyTo in fresh

    /** Answered, failed, or given up on. */
    fun over(replyTo: String?) {
        fresh -= replyTo ?: return
        val job = questions.remove(replyTo) ?: return
        if (questions.isEmpty()) awake(false)
        job.cancel()
    }

    companion object {
        const val SPEAK_MS = 120_000L
        const val WAIT_MS = 30 * 60_000L
        /** Android freezes an app some seconds after it was last needed, ten by default. */
        const val NUDGE_MS = 4_000L
        /** For a long wait: easy on both batteries, and the answer is never much later than this. */
        const val SLOW_NUDGE_MS = 20_000L
    }
}

/** Keeps the watch running while its screen is off, never longer than [maxMs] at a time. */
internal class StayAwake(context: Context, why: String, private val maxMs: Long) {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opencoms:$why").apply { setReferenceCounted(false) }

    fun set(on: Boolean) {
        if (on) lock.acquire(maxMs) else if (lock.isHeld) lock.release()
    }
}
