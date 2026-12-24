package dev.opencoms.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SpeechRequest
import dev.opencoms.protocol.SpeechSource
import dev.opencoms.protocol.VoiceFlags
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** No phone in reach, over Bluetooth or the internet. */
class PhoneAway : java.io.IOException("phone not reachable")

/** The phone's speech, as seen from the watch: the watch holds no keys and makes no choices. */
class PhoneVoice private constructor(private val context: Context) : SpeechSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channels: ChannelClient = Wearable.getChannelClient(context)

    /** What the phone can do right now, from its data item, so no round trip is needed at press time. */
    @Volatile var flags = VoiceFlags()
        private set

    private val onData = DataClient.OnDataChangedListener { events -> events.forEach { read(it.dataItem) } }

    init {
        val data = Wearable.getDataClient(context)
        data.addListener(onData)
        scope.launch {
            try {
                val items = data.dataItems.await()
                items.forEach { read(it) }
                items.release()
            } catch (e: Exception) {
                Log.w(TAG, "can't read the phone's voice settings", e)
            }
        }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != VoiceWire.PATH_CONFIG) return
        val json = DataMapItem.fromDataItem(item).dataMap.getString(VoiceWire.CONFIG_KEY) ?: return
        flags = runCatching { Protocol.json.decodeFromString(VoiceFlags.serializer(), json) }.getOrDefault(VoiceFlags())
        Log.i(TAG, "the phone is set up for listening=${flags.stt}, talking=${flags.tts}")
    }

    suspend fun open(path: String): ChannelClient.Channel {
        val nodes = Wearable.getCapabilityClient(context).getCapability(WatchHub.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull() ?: throw PhoneAway()
        return channels.openChannel(node.id, path).await()
    }

    fun close(channel: ChannelClient.Channel) { channels.close(channel) }

    override suspend fun stream(agent: String, text: String, onAudio: suspend (ByteArray) -> Unit) = withContext(Dispatchers.IO) {
        if (!flags.tts) error("no AI voice is linked on the phone")
        val began = SystemClock.elapsedRealtime()
        val ch = open(VoiceWire.PATH_TTS)
        // Reads block, so an interrupted reply closes the channel to free them.
        val watcher = launch { try { awaitCancellation() } finally { close(ch) } }
        val output = channels.getOutputStream(ch).await()
        output.write((Protocol.json.encodeToString(SpeechRequest.serializer(), SpeechRequest(agent, text)) + "\n").toByteArray())
        output.flush()
        channels.getInputStream(ch).await().use { input ->
            if (input.read() != VoiceWire.TTS_OK) error(input.readBytes().decodeToString().ifBlank { "the phone gave no reason" })
            Log.i(TAG, "talking with the phone's voice after ${SystemClock.elapsedRealtime() - began} ms")
            val buf = ByteArray(4_800)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) onAudio(buf.copyOf(n))
            }
        }
        watcher.cancel()
    }

    companion object {
        private const val TAG = "OpenComsVoice"

        @Volatile private var instance: PhoneVoice? = null
        fun get(context: Context): PhoneVoice = instance ?: synchronized(this) {
            instance ?: PhoneVoice(context.applicationContext).also { instance = it }
        }
    }
}
