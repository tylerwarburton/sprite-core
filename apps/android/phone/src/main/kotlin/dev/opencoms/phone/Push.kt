package dev.opencoms.phone

import android.content.Context
import dev.opencoms.ui.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking

/**
 * Wakes the app when a message waits at the relay and the phone has put the app
 * to sleep. A push says only that: not from whom, not about what.
 */
object Push {
    /** Off in a build without a Firebase project (apps/android/firebase.properties). */
    fun start(context: Context, relay: RelayLink) {
        if (BuildConfig.FIREBASE_APP.isEmpty()) return
        runCatching {
            if (FirebaseApp.getApps(context).isEmpty()) {
                val options = FirebaseOptions.Builder()
                    .setProjectId(BuildConfig.FIREBASE_PROJECT)
                    .setApplicationId(BuildConfig.FIREBASE_APP)
                    .setApiKey(BuildConfig.FIREBASE_KEY)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER)
                    .build()
                FirebaseApp.initializeApp(context, options)
            }
            FirebaseMessaging.getInstance().token.addOnSuccessListener { relay.pushAddress = it }
        }.onFailure { Log.w("OpenComs", "no push on this phone", it) }
    }

    suspend fun arrived(relay: RelayLink): Boolean = relay.pair != null && relay.fetch()
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        OpenComsApp.instance.hub.relay.pushAddress = token
    }

    // Runs on its own thread, and the phone may sleep again once this returns.
    override fun onMessageReceived(message: RemoteMessage) {
        runBlocking { Push.arrived(OpenComsApp.instance.hub.relay) }
    }
}
