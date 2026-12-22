package dev.opencoms.phone

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/** Latency breadcrumbs: `adb logcat -s OpenComsTiming` shows sent → first part → final per message. */
object Timing {
    private const val TAG = "OpenComsTiming"
    private val start = ConcurrentHashMap<String, Long>()

    fun mark(msgId: String, what: String) {
        val now = SystemClock.elapsedRealtime()
        val t0 = start.getOrPut(msgId) { now }
        Log.i(TAG, "$msgId $what +${now - t0}ms")
        if (what == "final") start.remove(msgId)
        if (start.size > 100) start.clear()
    }

    fun event(what: String) = Log.i(TAG, "$what at ${SystemClock.elapsedRealtime()}ms")
}
