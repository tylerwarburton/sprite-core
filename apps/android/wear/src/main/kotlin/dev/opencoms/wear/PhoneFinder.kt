package dev.opencoms.wear

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class PhoneLink { UNKNOWN, CONNECTED, NONE }

/**
 * Finds the phone, and keeps looking while the watch app is open.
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
    /** asks a phone that has answered whether it's still there */
    private val ping: suspend (String) -> Unit,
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
    private var held = false

    /** Look now, and keep looking until [close]. */
    @Synchronized
    fun open() {
        looking?.cancel()
        // What was true when the app was last open may not be now.
        if (recent() == null) _link.value = PhoneLink.UNKNOWN
        looking = scope.launch {
            var known: String? = null // has answered since this began, so its list of agents is here
            var misses = 0
            var gone = false
            while (true) {
                val found = safely { listed() }
                hold(found?.nearby == false || gone)
                val phones = found?.let { listOf(it.node) } ?: safely { nearby() }.orEmpty()
                val since = now()
                // The answer arrives through onHeard. Sending to a phone that is off can hang, and this must go on.
                phones.forEach {
                    val before = it == known
                    launch { safely { if (before) ping(it) else ask(it) } }
                }
                delay(LOOK_MS)
                val answer = heard?.takeIf { it.at >= since }
                if (answer != null) {
                    known = answer.node
                    misses = 0
                    gone = false
                    delay(CALM_MS - LOOK_MS)
                } else if (++misses >= if (phones.isEmpty()) 1 else SILENT) {
                    known = null
                    gone = true
                    _link.value = PhoneLink.NONE
                }
            }
        }
    }

    @Synchronized
    fun close() {
        looking?.cancel()
        looking = null
        hold(false)
    }

    /** Never after [close]: the loop may still be at its last step then. */
    @Synchronized
    private fun hold(on: Boolean) {
        val want = on && looking != null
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
        if (node == null) _link.value = PhoneLink.NONE
        return node
    }

    private fun recent() = heard?.takeIf { now() - it.at < HEARD_MS }?.node

    private suspend fun <T> safely(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        /** while there is no phone */
        const val LOOK_MS = 3_000L
        /** while there is one: only to notice that it left */
        const val CALM_MS = 10_000L
        /** so many looks without a word and the phone is gone; its app may have to start first */
        const val SILENT = 3
        /** a phone counts this long after it last said something; it's asked again well before that */
        const val HEARD_MS = 15_000L
    }
}
