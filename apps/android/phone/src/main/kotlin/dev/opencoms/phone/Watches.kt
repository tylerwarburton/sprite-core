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
    /** was here before, can't be reached now */
    AWAY,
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

data class Watch(val id: String, val name: String, val link: WatchLink, val version: WatchVersion)

/** A watch that has answered once, and what it said last. */
@Serializable
data class KnownWatch(val id: String, val name: String, val about: AboutBody)

/**
 * The watches this phone can reach now, and those it knows from before, marked as not connected.
 * Looks only while the app is open and forgets every connection when it closes, so an old one is never shown.
 */
class Watches(
    private val scope: CoroutineScope,
    private val look: suspend () -> List<SeenWatch>,
    /** Asks one watch for its version. Throws when it can't be sent. */
    private val ask: suspend (String) -> Unit,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private var known: List<KnownWatch> = emptyList(),
    private val save: (List<KnownWatch>) -> Unit = {},
) {
    private class Talk(var askedAt: Long, var nearby: Boolean, var version: WatchVersion = WatchVersion.Asking, var timer: Job? = null)

    private var seen: List<SeenWatch>? = null
    private val talks = HashMap<String, Talk>()
    private var watching: Job? = null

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
        if (version is WatchVersion.Is) seen?.firstOrNull { it.id == id }?.let { keep(known.filter { k -> k.id != id } + KnownWatch(it.id, it.name, version.about)) }
        settle(id!!, talk, version)
    }

    private fun keep(new: List<KnownWatch>) {
        if (new.toSet() == known.toSet()) return
        known = new
        save(new)
    }

    /** For a watch that's gone for good. One that answers again comes back. */
    @Synchronized
    fun forget(id: String) {
        keep(known.filter { it.id != id })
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
            val last = known.firstOrNull { it.id == w.id }?.takeIf { version == WatchVersion.NoAnswer }
            Watch(w.id, w.name, link(w, version), last?.let { WatchVersion.Is(it.about) } ?: version)
        }
        val away = known.filter { k -> here.orEmpty().none { it.id == k.id } }.map { Watch(it.id, it.name, WatchLink.AWAY, WatchVersion.Is(it.about)) }
        _all.value = here?.let { it + away }?.sortedWith(compareByDescending<Watch> { it.link }.thenBy { it.name })
    }

    companion object {
        const val LOOK_MS = 3_000L
        const val ASK_MS = 30_000L
        const val ANSWER_MS = 10_000L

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
    WatchLink.AWAY -> "Not connected"
}

/** One line for all of them. */
internal fun watchLabel(all: List<Watch>?): String = when {
    all == null -> "Checking…"
    all.isEmpty() -> "Not connected"
    else -> watchLabel(all.first().link)
}

/** Always by name: with two watches and one out of reach, "Watch" would seem to mean the one on your wrist. */
internal fun watchName(w: Watch?) = w?.name?.ifBlank { null } ?: "Watch"
