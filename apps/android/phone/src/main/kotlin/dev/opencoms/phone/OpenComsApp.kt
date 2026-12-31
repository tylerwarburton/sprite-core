package dev.opencoms.phone

import android.app.Application
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.OpenAnswer
import dev.opencoms.protocol.OpenRequest
import dev.opencoms.protocol.OpenWire
import dev.opencoms.protocol.Protocol
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log

class OpenComsApp : Application() {
    lateinit var hub: Hub
        private set

    override fun onCreate() {
        super.onCreate()
        if (Assist.isHere()) return
        instance = this
        Brands.lettersOnly = BuildConfig.LETTERS_ONLY
        DebugLog.start(this)
        hub = Hub(this)
        VoiceCenter.get(this).tellWatch()
        hub.recorder.recover()
        hub.debug.tellWatches()
        Widgets.start(this, hub)
        Push.start(this, hub.relay)
    }

    companion object {
        lateinit var instance: OpenComsApp
            private set
    }
}

/** Receives envelopes from the watch over the Wear Data Layer. */
class PhoneListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == OpenWire.PATH) return onOpen(event)
        if (event.path != Protocol.WEAR_PATH) return
        val env = try {
            Envelope.decode(event.data)
        } catch (e: Exception) {
            Log.w("OpenComs", "bad envelope from ${event.sourceNodeId}", e)
            return
        }
        OpenComsApp.instance.hub.handle(env, event.sourceNodeId)
    }

    /** Only the watch that asked hears back. */
    private fun onOpen(event: MessageEvent) {
        try {
            val answer = OpenComsApp.instance.hub.openFromWatch.onRequest(Protocol.json.decodeFromString(OpenRequest.serializer(), event.data.decodeToString()))
            Wearable.getMessageClient(applicationContext)
                .sendMessage(event.sourceNodeId, OpenWire.ANSWER_PATH, Protocol.json.encodeToString(OpenAnswer.serializer(), answer).encodeToByteArray())
                .addOnFailureListener { Log.w("OpenComs", "can't answer the watch", it) }
        } catch (e: Exception) {
            Log.w("OpenComs", "bad open request from ${event.sourceNodeId}", e)
        }
    }
}
