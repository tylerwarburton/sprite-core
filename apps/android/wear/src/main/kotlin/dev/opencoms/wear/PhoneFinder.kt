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
 * Wear OS lists the phones that have OpenComs, but that list can lag behind, for example after either app was
 * installed or updated. So a phone that is nearby but not listed is asked directly, and whatever a phone sends
 * proves it is there.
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
    private var held = false

    /** Look now, and keep looking until [close]. */
    @Synchronized
    fun open() {
        looking?.cancel()
        looking = scope.launch {
            var asked: String? = null // has its list of agents been asked for since this began?
            var misses = 0
            while (true) {
                val found = safely { listed() }
                val node = found?.node
                if (node != null) {
                    misses = 0
                    _link.value = PhoneLink.CONNECTED
                    if (node != asked) safely { ask(node) }
                    asked = node
                } else {
                    asked = null
                    // Its answer arrives through onHeard.
                    safely { nearby() }.orEmpty().forEach { safely { ask(it) } }
                    // The first miss may only mean that Wear OS isn't done yet.
                    if (recent() != null) misses = 0 else if (++misses > 1) _link.value = PhoneLink.NONE
                }
                hold(if (found != null) !found.nearby else misses > 1)
                delay(if (node != null) CALM_MS else LOOK_MS)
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

    /** Where to send to now, or null when no phone is in reach. */
    suspend fun node(): String? {
        val node = safely { listed() }?.node ?: recent()?.takeIf { it in safely { nearby() }.orEmpty() }
        _link.value = if (node != null) PhoneLink.CONNECTED else PhoneLink.NONE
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
        /** a phone that isn't listed counts this long after it last said something; it's asked again well before that */
        const val HEARD_MS = 15_000L
    }
}
