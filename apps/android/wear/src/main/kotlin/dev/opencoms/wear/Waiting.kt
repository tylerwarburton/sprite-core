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
 * phone now and then. An answer that comes within [WAIT_MS] is spoken, whether the screen is on or not.
 */
internal class Waiting(private val scope: CoroutineScope, private val awake: (Boolean) -> Unit, private val nudge: suspend () -> Unit) {
    private val questions = ConcurrentHashMap<String, Job>()

    fun asked(id: String) {
        awake(true)
        questions[id] = scope.launch {
            repeat((WAIT_MS / NUDGE_MS).toInt()) {
                delay(NUDGE_MS)
                nudge()
            }
            over(id)
        }
    }

    fun isFor(replyTo: String?) = replyTo != null && questions.containsKey(replyTo)

    /** Answered, failed, or given up on. */
    fun over(replyTo: String?) {
        val job = questions.remove(replyTo ?: return) ?: return
        if (questions.isEmpty()) awake(false)
        job.cancel()
    }

    companion object {
        const val WAIT_MS = 120_000L
        /** Android freezes an app some seconds after it was last needed, ten by default. */
        const val NUDGE_MS = 4_000L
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
