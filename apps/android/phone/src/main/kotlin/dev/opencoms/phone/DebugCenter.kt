package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.DebugWire
import dev.opencoms.protocol.LogBook
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * The debug log of phone and watches together: switched on here for all of them, and fetched from the watches only when
 * the person wants to send it.
 */
internal class DebugCenter(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Watches that can be reached now. */
    private val reachable: suspend () -> List<SeenWatch>,
    /** Every watch this phone knows. */
    private val known: () -> List<Watch>,
    /** How this phone is set up, for the top of the file. */
    private val setup: () -> SetupReport,
    /** Asks the computer how things stand there, for [setup]. */
    private val prepare: suspend () -> Unit = {},
) {
    private val prefs = context.getSharedPreferences("opencoms_debug", Context.MODE_PRIVATE)
    private val shelf = File(context.filesDir, "debug-watches")
    private val coming = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private val _on = MutableStateFlow(DebugLog.on)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _any = MutableStateFlow(hasAny())
    /** There is something to send. */
    val any: StateFlow<Boolean> = _any.asStateFlow()

    private fun hasAny() = DebugLog.on || !DebugLog.isEmpty || shelf.list().orEmpty().isNotEmpty()

    fun turn(now: Boolean) {
        DebugLog.turn(context, now)
        _on.value = now
        _any.value = hasAny()
        tellWatches()
    }

    /** Here and on every watch, also one that is away now: it hears of it later. */
    fun clear() {
        prefs.edit().putLong(CLEARED, System.currentTimeMillis()).apply()
        tellWatches()
        scope.launch(Dispatchers.IO) {
            DebugLog.clear()
            shelf.deleteRecursively()
            _any.value = hasAny()
        }
    }

    fun tellWatches() {
        scope.launch {
            try {
                val req = PutDataMapRequest.create(DebugWire.PATH_ON)
                req.dataMap.putBoolean(DebugWire.ON, DebugLog.on)
                req.dataMap.putLong(DebugWire.CLEARED, prefs.getLong(CLEARED, 0))
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't tell the watch", e)
            }
        }
    }

    /** One file with everything, and the watches whose newest part is missing in it. */
    class Collected(val file: File, val missing: List<String>)

    suspend fun collect(): Collected = withContext(Dispatchers.IO) {
        val there = try {
            reachable().filter { it.hasApp }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "can't look for watches", e)
            emptyList()
        }
        val got = coroutineScope {
            launch { prepare() }
            there.map { w -> async { w.id.takeIf { fetch(it) } } }.awaitAll()
        }.filterNotNull()
        val all = (there.map { it.id to it.name } + known().filter { it.link != WatchLink.NO_APP }.map { it.id to it.name }).distinctBy { it.first }
        write(all, got.toSet()).also { _any.value = hasAny() }
    }

    private suspend fun fetch(watch: String): Boolean {
        val wait = CompletableDeferred<Unit>()
        coming[watch] = wait
        return try {
            withTimeoutOrNull(FETCH_MS) {
                Wearable.getMessageClient(context).sendMessage(watch, DebugWire.PATH_GET, ByteArray(0)).await()
                wait.await()
            } != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "can't ask the watch", e)
            false
        } finally {
            coming.remove(watch, wait)
        }
    }

    /** A watch's log, gzipped. The old copy stays until the new one is whole. */
    fun receive(watch: String, input: InputStream) {
        shelf.mkdirs()
        val part = File(shelf, "${safe(watch)}.part")
        GZIPInputStream(input).use { i ->
            part.outputStream().use { o ->
                val buf = ByteArray(16_384)
                var size = 0L
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    size += n
                    if (size > MOST_BYTES) throw IOException("too long for a log")
                    o.write(buf, 0, n)
                }
            }
        }
        if (!part.renameTo(copyOf(watch))) throw IOException("can't keep it")
    }

    fun arrived(watch: String) { coming[watch]?.complete(Unit) }

    private fun safe(id: String) = id.filter { it.isLetterOrDigit() }
    private fun copyOf(watch: String) = File(shelf, "${safe(watch)}.log")

    internal fun write(watches: List<Pair<String, String>>, fresh: Set<String>, zone: ZoneId = ZoneId.systemDefault()): Collected {
        val logs = linkedMapOf("phone" to DebugLog.read())
        val about = mutableListOf("phone: ${DebugLog.device(context)}")
        val mine = setup()
        val wrong = mine.problems().toMutableList()
        val settings = mutableListOf("Settings of the phone" to mine.lines())
        for ((id, name) in watches) {
            val copy = copyOf(id).takeIf { it.exists() }
            var label = if (watches.size == 1) "watch" else name
            while (label in logs) label += "'"
            if (copy != null) {
                val (said, log) = LogBook.lift(DebugWire.SETTINGS, copy.readText())
                logs[label] = log
                val (bad, plain) = said.partition { it.startsWith(DebugWire.WRONG) }
                wrong += bad.map { "$name: ${it.removePrefix(DebugWire.WRONG)}" }
                if (said.isNotEmpty()) settings += "Settings of $name" to plain
            }
            about += "$label: $name, " + when {
                id in fresh -> "log complete"
                copy != null -> "not reached now, log until ${stamp.format(Instant.ofEpochMilli(copy.lastModified()).atZone(zone))}"
                else -> "not reached, no log"
            }
        }
        val now = Instant.now().atZone(zone)
        val dir = emptyShared(context)
        val file = dir.resolve("opencoms-log-${name.format(now)}.txt")
        file.writeText(
            "OpenComs debug log, ${stamp.format(now)} $zone\n" + about.joinToString("") { LogBook.scrub(it) + "\n" } +
                section("Needs a look", wrong.ifEmpty { listOf("nothing found") }) +
                settings.joinToString("") { (title, lines) -> section(title, lines) } +
                "\nLog\n" + LogBook.merge(logs, zone).ifEmpty { "nothing noted\n" },
        )
        return Collected(file, watches.filter { it.first !in fresh }.map { it.second })
    }

    private fun section(title: String, lines: List<String>) = "\n$title\n" + lines.joinToString("") { "$it\n" }

    fun toShare(file: File): Intent = lend(context, "text/plain", file)

    companion object {
        const val TAG = "OpenComsDebug"
        private const val CLEARED = "cleared"
        private const val FETCH_MS = 25_000L
        /** a [LogBook] holds two files of 1 MB */
        private const val MOST_BYTES = 4_000_000L
        private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        private val name = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")
    }
}

/** Takes the watch's debug log. */
class DebugChannelService : WearableListenerService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != DebugWire.PATH_LOG) return
        val debug = OpenComsApp.instance.hub.debug
        val client = Wearable.getChannelClient(applicationContext)
        // Stays in here until it's done, like RecordingChannelService.
        runBlocking(Dispatchers.IO) {
            try {
                client.getInputStream(channel).await().use { debug.receive(channel.nodeId, it) }
                debug.arrived(channel.nodeId)
                client.getOutputStream(channel).await().use { it.write(DebugWire.GOT) }
            } catch (e: Exception) {
                Log.w(DebugCenter.TAG, "the watch's log didn't arrive", e)
            }
        }
    }
}
