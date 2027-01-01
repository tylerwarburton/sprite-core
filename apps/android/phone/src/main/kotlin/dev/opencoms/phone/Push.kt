package dev.opencoms.phone

import android.content.Context
import dev.opencoms.ui.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await

/**
 * Wakes the app when a message waits at the relay and the phone has put the app
 * to sleep. A push says only that: not from whom, not about what.
 */
object Push {
    /** What Google keeps for this phone. */
    interface Google {
        suspend fun address(): String
        /** Deletes this phone's ID and address. */
        suspend fun forget()
    }

    /** Off in a build without a Firebase project (apps/android/firebase.properties). */
    fun start(context: Context, relay: RelayLink) {
        if (BuildConfig.FIREBASE_APP.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch { follow(context, relay, Firebase(context)) }
    }

    /** Google knows this phone only while a computer is linked. What fails is tried again when the connection changes or the app starts. */
    suspend fun follow(context: Context, relay: RelayLink, google: Google) {
        val prefs = context.getSharedPreferences("opencoms_push", Context.MODE_PRIVATE)
        relay.state.collect { state ->
            try {
                if (state != RelayState.UNPAIRED) {
                    if (relay.pushAddress == null) {
                        prefs.edit().putBoolean(K_KNOWN, true).commit()
                        relay.pushAddress = google.address()
                    }
                } else if (prefs.getBoolean(K_KNOWN, false)) {
                    relay.pushAddress = null
                    google.forget()
                    prefs.edit().remove(K_KNOWN).apply()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OpenComs", "no answer from Google about push", e)
            }
        }
    }

    suspend fun arrived(relay: RelayLink): Boolean = relay.pair != null && relay.fetch()

    /** Google may know this phone, so there is something to delete after unlinking. */
    private const val K_KNOWN = "known"
}

private class Firebase(private val context: Context) : Push.Google {
    private val app by lazy {
        FirebaseApp.getApps(context).firstOrNull() ?: FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setProjectId(BuildConfig.FIREBASE_PROJECT)
                .setApplicationId(BuildConfig.FIREBASE_APP)
                .setApiKey(BuildConfig.FIREBASE_KEY)
                .setGcmSenderId(BuildConfig.FIREBASE_SENDER)
                .build(),
        )
    }

    override suspend fun address(): String {
        app
        return FirebaseMessaging.getInstance().token.await()
    }

    override suspend fun forget() {
        // The address first: the library keeps a copy of it, which wouldn't work any more without the ID.
        app
        FirebaseMessaging.getInstance().deleteToken().await()
        FirebaseInstallations.getInstance().delete().await()
    }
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
