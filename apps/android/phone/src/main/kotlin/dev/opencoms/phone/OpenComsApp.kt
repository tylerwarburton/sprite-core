package dev.opencoms.phone

import android.app.Application
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Protocol

class OpenComsApp : Application() {
    lateinit var hub: Hub
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        hub = Hub(this)
        VoiceCenter.get(this).tellWatch()
        Widgets.start(this, hub)
    }

    companion object {
        lateinit var instance: OpenComsApp
            private set
    }
}

/** Receives envelopes from the watch over the Wear Data Layer. */
class PhoneListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != Protocol.WEAR_PATH) return
        val env = try {
            Envelope.decode(event.data)
        } catch (e: Exception) {
            android.util.Log.w("OpenComs", "bad envelope from ${event.sourceNodeId}", e)
            return
        }
        OpenComsApp.instance.hub.handle(env, event.sourceNodeId)
    }
}
