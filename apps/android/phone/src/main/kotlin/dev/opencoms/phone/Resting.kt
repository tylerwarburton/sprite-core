package dev.opencoms.phone

import dev.opencoms.protocol.Problems

/**
 * Speech services that turned us away: a refused key, no credit left. They aren't asked again for a while, so what is
 * linked besides them, or the phone and the watch by themselves, do the work. Bad signal doesn't count: it passes.
 */
internal class Resting(private val forMs: Long = 10 * 60_000L, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val until = mutableMapOf<String, Long>()

    val ids: Set<String>
        @Synchronized get() {
            until.values.removeAll { it <= now() }
            return until.keys.toSet()
        }

    /** True when it rests from now on. */
    @Synchronized
    fun failed(id: String, why: String?): Boolean {
        if (Problems.voiceMayPass(why)) return false
        return until.put(id, now() + forMs) == null
    }

    @Synchronized
    fun works(id: String): Boolean = until.remove(id) != null

    /** The person changed something, which may be just what was wrong. */
    @Synchronized
    fun clear() = until.clear()

    val pauseMs get() = forMs
}
