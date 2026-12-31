package dev.opencoms.phone

import android.content.Context
import dev.opencoms.ui.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.tasks.await

/** Finds the watches in reach and hands them messages over Wear OS. */
internal class WatchSender(private val context: Context) {
    private suspend fun watchesWithApp() = Wearable.getCapabilityClient(context)
        .getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes

    suspend fun look(): List<SeenWatch> {
        val nodes = Wearable.getNodeClient(context).connectedNodes.await()
        if (nodes.isEmpty()) return emptyList()
        val withApp = watchesWithApp().map { it.id }.toSet()
        return nodes.map { SeenWatch(it.id, it.displayName, it.isNearby, it.id in withApp) }
    }

    /** To the watch that asked. Without one: to every watch, or with [announce] only to those the person has around. True if one got it. */
    suspend fun send(env: Envelope, preferredNode: String?, announce: Boolean = false): Boolean {
        val targets = try {
            when {
                preferredNode != null -> listOf(preferredNode)
                announce -> Watches.audience(watchesWithApp().map { SeenWatch(it.id, it.displayName, it.isNearby, true) })
                else -> watchesWithApp().map { it.id }
            }
        } catch (e: Exception) {
            Log.w(TAG, "can't look for watches", e)
            return false
        }
        if (targets.isEmpty()) Log.i(TAG, "no watch reachable for ${env.type}")
        var sent = false
        for (node in targets) {
            // One watch out of reach must not keep it from the next.
            try {
                sendTo(node, env)
                sent = true
            } catch (e: Exception) {
                Log.w(TAG, "send to watch failed", e)
            }
        }
        return sent
    }

    /** How a message gets to a watch. A test listens here. */
    @Volatile internal var carry: suspend (node: String, env: Envelope) -> Unit = { node, env ->
        Wearable.getMessageClient(context).sendMessage(node, Protocol.WEAR_PATH, env.encode().toByteArray(Charsets.UTF_8)).await()
    }

    suspend fun sendTo(node: String, env: Envelope) = carry(node, env)

    private companion object {
        const val TAG = "OpenComsHub"
        const val CAPABILITY = "opencoms_watch"
    }
}
