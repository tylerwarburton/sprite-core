package dev.opencoms.wear

import android.content.Context
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.DebugWire
import dev.opencoms.protocol.LogBook
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.zip.GZIPOutputStream

/** The watch's part of the debug log. The phone decides whether there is one, and asks for it ([DebugWire]). */
internal class WatchDebug(private val context: Context, private val scope: CoroutineScope, private val setup: () -> WatchSetup) {
    private val prefs = context.getSharedPreferences("opencoms_debug", Context.MODE_PRIVATE)
    private val onData = DataClient.OnDataChangedListener { events -> events.forEach { read(it.dataItem) } }

    init {
        scope.launch {
            try {
                val data = Wearable.getDataClient(context)
                data.addListener(onData).await()
                val items = data.dataItems.await()
                items.forEach(::read)
                items.release()
            } catch (e: Exception) {
                Log.w(TAG, "can't read whether to keep a log", e)
            }
        }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != DebugWire.PATH_ON) return
        val map = DataMapItem.fromDataItem(item).dataMap
        obey(map.getBoolean(DebugWire.ON), map.getLong(DebugWire.CLEARED))
    }

    @Synchronized
    internal fun obey(on: Boolean, cleared: Long) {
        if (cleared != prefs.getLong(CLEARED, 0)) {
            DebugLog.clear()
            prefs.edit().putLong(CLEARED, cleared).apply()
        }
        DebugLog.turn(context, on)
    }

    fun send(phone: String) {
        scope.launch {
            try {
                if (withTimeoutOrNull(SEND_MS) { deliver(phone) } == null) Log.w(TAG, "the phone didn't take the log in time")
            } catch (e: Exception) {
                Log.w(TAG, "log not sent", e)
            }
        }
    }

    private suspend fun deliver(phone: String) = withContext(Dispatchers.IO) {
        Log.i(TAG, "the phone asked for the log, battery ${DebugLog.battery(context)}%")
        val channels = Wearable.getChannelClient(context)
        val ch = channels.openChannel(phone, DebugWire.PATH_LOG).await()
        coroutineScope {
            // Reads and writes block, so giving up closes the channel to free them.
            val watcher = launch { try { awaitCancellation() } finally { channels.close(ch) } }
            try {
                val input = channels.getInputStream(ch).await()
                GZIPOutputStream(channels.getOutputStream(ch).await()).use { it.write(report().toByteArray()) }
                // Closing the channel before the phone has read it all would lose the rest.
                if (input.read() != DebugWire.GOT) Log.w(TAG, "the phone didn't keep the log")
            } finally {
                watcher.cancel()
            }
        }
    }

    /** The log, and how this watch is set up. */
    internal fun report(now: Long = System.currentTimeMillis()): String {
        val s = setup()
        val lines = s.problems().map { DebugWire.WRONG + it } + s.lines()
        return DebugLog.read() + lines.joinToString("") { "$now I ${DebugWire.SETTINGS}: ${LogBook.scrub(it)}\n" }
    }

    private companion object {
        const val TAG = "OpenComsDebug"
        const val CLEARED = "cleared"
        const val SEND_MS = 25_000L
    }
}
