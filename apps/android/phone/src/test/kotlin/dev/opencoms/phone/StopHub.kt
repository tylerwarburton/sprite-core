package dev.opencoms.phone

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.rules.ExternalResource

/**
 * Ends what the hub still does when a test is over. A test sees an answer in the chat a moment before its notification:
 * without this, the notification came when the pretend phone was gone already, and the next test with a screen failed for it.
 */
class StopHub : ExternalResource() {
    override fun after() {
        val hub = ApplicationProvider.getApplicationContext<OpenComsApp>().hub
        val scope = Hub::class.java.getDeclaredField("scope").apply { isAccessible = true }.get(hub) as CoroutineScope
        runBlocking { withTimeoutOrNull(5_000) { scope.coroutineContext[Job]!!.cancelAndJoin() } }
    }
}
