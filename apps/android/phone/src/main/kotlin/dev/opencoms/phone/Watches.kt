package dev.opencoms.phone

import dev.opencoms.protocol.AboutBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A watch as Wear OS lists it. It lists watches it reaches over the internet too, and those can be anywhere. The list can also be out of date. */
data class SeenWatch(val id: String, val name: String, val nearby: Boolean, val hasApp: Boolean)

/** How the phone reaches one watch, best last. */
enum class WatchLink {
    /** it answered before, and now Wear OS doesn't list it at all: the watch has lost its link to this phone */
    LOST,
    NO_APP,
    /** listed, but it hasn't answered */
    SILENT,
    CHECKING,
    /** answered, but not over Bluetooth */
    ONLINE,
    /** answered, over Bluetooth */
    NEARBY;

    val connected get() = this >= ONLINE
}

/** A watch that has answered, kept so the app can tell a lost link from no watch at all. [at]: when it last answered, [about]: what it said. */
@Serializable
data class KnownWatch(val id: String, val name: String, val at: Long, val about: AboutBody? = null)

data class Watch(val id: String, val name: String, val link: WatchLink, val version: WatchVersion)

/**
 * The watches this phone can reach now, and the ones it has lost. Several can be there at once. Looks only while
 * the app is open and forgets how each one was doing when it closes, so nothing old is ever shown.
 */
class Watches(
    private val scope: CoroutineScope,
    private val look: suspend () -> List<SeenWatch>,
    /** Asks one watch for its version. Throws when it can't be sent. */
    private val ask: suspend (String) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    known: List<KnownWatch> = emptyList(),
    private val keep: (List<KnownWatch>) -> Unit = {},
    private val date: () -> Long = System::currentTimeMillis,
) {
    private class Talk(var askedAt: Long, var nearby: Boolean, var version: WatchVersion = WatchVersion.Asking, var timer: Job? = null)

    private var seen: List<SeenWatch>? = null
    private val talks = HashMap<String, Talk>()
    private var watching: Job? = null
    private var known = known.filter { date() - it.at < FORGET_MS }

    private val _all = MutableStateFlow<List<Watch>?>(null)
    /** Best connected first; null until the phone has looked. */
    val all: StateFlow<List<Watch>?> = _all.asStateFlow()

    @Synchronized
    fun open() {
        watching?.cancel()
        watching = scope.launch {
            while (true) {
                refresh()
                delay(LOOK_MS)
            }
        }
    }

    @Synchronized
    fun close() {
        watching?.cancel()
        watching = null
        talks.values.forEach { it.timer?.cancel() }
        talks.clear()
        seen = null
        show()
    }

    /** Asks every watch again, e.g. after one was updated. */
    @Synchronized
    fun askAgain() {
        talks.values.forEach { it.askedAt = Long.MIN_VALUE }
    }

    private suspend fun refresh() {
        val found = try {
            look()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        update(found)
    }

    @Synchronized
    private fun update(found: List<SeenWatch>) {
        if (watching == null) return // closed while looking
        seen = found
        val reachable = found.filter { it.hasApp }
        (talks.keys - reachable.map { it.id }.toSet()).forEach { talks.remove(it)?.timer?.cancel() }
        for (w in reachable) {
            val old = talks[w.id]
            when {
                old == null -> Talk(now(), w.nearby).also { talks[w.id] = it; send(w.id, it) }
                // The list can lag behind, so make sure now and then that it still answers.
                old.nearby != w.nearby || old.askedAt == Long.MIN_VALUE || now() - old.askedAt >= ASK_MS -> {
                    if (old.nearby && !w.nearby) old.version = WatchVersion.Asking
                    old.nearby = w.nearby
                    old.askedAt = now()
                    send(w.id, old)
                }
            }
        }
        show()
    }

    private fun send(id: String, talk: Talk) {
        talk.timer?.cancel()
        talk.timer = scope.launch {
            val sent = try {
                ask(id)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (sent) delay(ANSWER_MS)
            settle(id, talk, WatchVersion.NoAnswer)
        }
    }

    /** What a watch said when asked. */
    @Synchronized
    fun onAnswer(id: String?, version: WatchVersion) {
        val talk = talks[id] ?: return
        talk.timer?.cancel()
        remember(id!!, (version as? WatchVersion.Is)?.about)
        settle(id, talk, version)
    }

    private fun remember(id: String, about: AboutBody?) {
        val name = seen?.firstOrNull { it.id == id }?.name ?: return
        val old = known.firstOrNull { it.id == id }
        if (old != null && old.name == name && old.about == about && date() - old.at < DAY_MS) return
        // A watch that was reset comes back under a new id.
        known = known.filter { it.id != id && it.name != name } + KnownWatch(id, name, date(), about)
        keep(known)
    }

    /** For a watch that's gone for good. One that answers again comes back. */
    @Synchronized
    fun forget(id: String) {
        known = known.filter { it.id != id }
        keep(known)
        show()
    }

    @Synchronized
    private fun settle(id: String, talk: Talk, version: WatchVersion) {
        if (talks[id] !== talk) return
        talk.version = version
        show()
    }

    private fun show() {
        val here = seen?.map { w ->
            val version = talks[w.id]?.version ?: WatchVersion.Asking
            // Listed but silent: what it said last is still the best guess.
            val last = if (version == WatchVersion.NoAnswer) known.firstOrNull { it.id == w.id }?.about else null
            Watch(w.id, w.name, link(w, version), last?.let { WatchVersion.Is(it) } ?: version)
        }
        val lost = known.filter { k -> seen.orEmpty().none { it.id == k.id || it.name == k.name } }
            .map { Watch(it.id, it.name, WatchLink.LOST, it.about?.let { a -> WatchVersion.Is(a) } ?: WatchVersion.NoAnswer) }
        _all.value = here?.plus(lost)?.sortedWith(compareByDescending<Watch> { it.link }.thenBy { it.name })
    }

    companion object {
        const val LOOK_MS = 3_000L
        const val ASK_MS = 30_000L
        const val ANSWER_MS = 10_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        /** a watch not heard from this long isn't lost, it's gone */
        const val FORGET_MS = 30 * DAY_MS

        private fun link(w: SeenWatch, version: WatchVersion): WatchLink = when {
            !w.hasApp -> WatchLink.NO_APP
            version == WatchVersion.Asking -> WatchLink.CHECKING
            version == WatchVersion.NoAnswer -> WatchLink.SILENT
            w.nearby -> WatchLink.NEARBY
            else -> WatchLink.ONLINE
        }

        /**
         * Who gets something nobody on a watch asked for: the watches nearby, so one left at home stays quiet.
         * With none nearby, all of them.
         */
        fun audience(reachable: List<SeenWatch>): List<String> =
            (reachable.filter { it.nearby }.ifEmpty { reachable }).map { it.id }
    }
}

internal fun watchLabel(link: WatchLink) = when (link) {
    WatchLink.NEARBY -> "Connected nearby"
    WatchLink.ONLINE -> "Connected over the internet"
    WatchLink.CHECKING -> "Checking…"
    WatchLink.SILENT -> "Not answering"
    WatchLink.NO_APP -> "App not installed"
    WatchLink.LOST -> "Not connected"
}

/** One line for all of them. */
internal fun watchLabel(all: List<Watch>?): String = when {
    all == null -> "Checking…"
    all.isEmpty() -> "Not connected"
    else -> watchLabel(all.first().link)
}

/** Always by name: with two watches and one out of reach, "Watch" would seem to mean the one on your wrist. */
internal fun watchName(w: Watch?) = w?.name?.ifBlank { null } ?: "Watch"
