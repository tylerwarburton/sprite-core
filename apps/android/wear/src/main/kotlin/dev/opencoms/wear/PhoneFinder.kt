package dev.opencoms.wear

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class PhoneLink { UNKNOWN, CONNECTED, NONE }

/**
 * Finds the phone. It asks when that matters: the app or its settings open, the person taps the status, a message gets
 * no answer, or Wear OS sees a phone come or go. Once a phone has answered nothing more is asked, to go easy on both
 * batteries. While there is none it looks again now and then, as long as the app is in front.
 *
 * Wear OS lists the phones that have OpenComs, but that list can lag behind: a phone may be missing after either app
 * was installed or updated, and one that is switched off may still be on it. So the list only says whom to ask, and
 * only what a phone sends proves it is there.
 */
class PhoneFinder(
    private val scope: CoroutineScope,
    /** the phone Wear OS lists as having OpenComs, or null */
    private val listed: suspend () -> Listed?,
    /** every phone in Bluetooth reach, with or without OpenComs */
    private val nearby: suspend () -> List<String>,
    /** asks a phone for its agents; OpenComs answers, a phone without it stays silent */
    private val ask: suspend (String) -> Unit,
    /** Keep Wi-Fi on, or let the watch decide again. Without Bluetooth, Wear OS reaches the phone over the internet. */
    private val wifi: (Boolean) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Listed(val node: String, val nearby: Boolean)
    private data class Heard(val node: String, val at: Long)

    private val _link = MutableStateFlow(PhoneLink.UNKNOWN)
    val link: StateFlow<PhoneLink> = _link.asStateFlow()

    @Volatile private var heard: Heard? = null
    private var looking: Job? = null
    private var isOpen = false
    private var held = false

    /** The app is in front. */
    @Synchronized
    fun open() {
        isOpen = true
        // What was true when the app was last open may not be now.
        if (recent() == null) _link.value = PhoneLink.UNKNOWN
        look()
    }

    @Synchronized
    fun close() {
        isOpen = false
        looking?.cancel()
        hold(false)
    }

    /** The person wants to know right now. */
    @Synchronized
    fun check() {
        if (!isOpen) return
        _link.value = PhoneLink.UNKNOWN
        look()
    }

    /** The status comes on screen. A phone that spoke a moment ago needn't be asked again. */
    @Synchronized
    fun refresh() {
        if (recent() == null && _link.value != PhoneLink.UNKNOWN) check()
    }

    /** Wear OS saw a phone come or go. "Connected" stays until it's clear that it isn't. */
    @Synchronized
    fun onChange() {
        if (isOpen) look()
    }

    /** A message got no answer. */
    fun onSilence() {
        if (recent() == null) lost()
    }

    @Synchronized
    private fun lost() {
        if (_link.value == PhoneLink.CONNECTED || !isOpen) _link.value = PhoneLink.NONE
        if (isOpen && looking?.isActive != true) look()
    }

    /** Asks until a phone answers: a few times in a row, then once in a while. UNKNOWN while it asks, NONE in between. */
    private fun look() {
        looking?.cancel()
        looking = scope.launch {
            var tries = 0
            while (true) {
                tries++
                _link.compareAndSet(PhoneLink.NONE, PhoneLink.UNKNOWN)
                val found = safely { listed() }
                hold(found?.nearby == false || tries > 1)
                val phones = found?.let { listOf(it.node) } ?: safely { nearby() }.orEmpty()
                val since = now()
                // The answer arrives through onHeard. Sending to a phone that is off can hang, and this must go on.
                val asking = phones.map { launch { safely { ask(it) } } }
                delay(LOOK_MS)
                asking.forEach { it.cancel() }
                if (heardSince(since)) {
                    hold(found?.nearby == false)
                    break
                }
                if (phones.isEmpty() || tries >= TRIES) {
                    _link.value = PhoneLink.NONE
                    delay(PAUSE_MS)
                }
            }
        }
    }

    /** Never after [close]: [look] may still be at its last step then. */
    @Synchronized
    private fun hold(on: Boolean) {
        val want = on && isOpen
        if (want == held) return
        held = want
        wifi(want)
    }

    /** A phone sent something, so it's there and has OpenComs. */
    fun onHeard(node: String) {
        heard = Heard(node, now())
        _link.value = PhoneLink.CONNECTED
    }

    /** Where to send to now, or null when no phone is in reach. Being listed is enough for a try, not to count as connected. */
    suspend fun node(): String? {
        val node = safely { listed() }?.node ?: recent()?.takeIf { it in safely { nearby() }.orEmpty() }
        if (node == null) lost()
        return node
    }

    /** Whether a phone answers right now. Changes nothing on screen, except that an answer means connected. */
    suspend fun reach(): Boolean {
        if (recent() != null) return true
        val node = node() ?: return false
        val since = now()
        return coroutineScope {
            val asking = launch { safely { ask(node) } }
            withTimeoutOrNull(REACH_MS) { while (!heardSince(since)) delay(100) }
            asking.cancel()
            heardSince(since)
        }
    }

    /** The clock of [heardSince]. */
    fun time() = now()

    fun heardSince(time: Long) = heard?.let { it.at >= time } == true

    private fun recent() = heard?.takeIf { now() - it.at < HEARD_MS }?.node

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        /** how long a phone gets to answer before it's asked again */
        const val LOOK_MS = 3_000L
        /** So many times without a word and the phone isn't there. Its app may have to start first. */
        const val TRIES = 3
        /** then it looks again after this long */
        const val PAUSE_MS = 10_000L
        /** Its app may have to start first. An answer that comes later still counts. */
        const val REACH_MS = 5_000L
        /** a phone counts this long after it last said something */
        const val HEARD_MS = 15_000L
    }
}
