package dev.opencoms.phone

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.FileShelf
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareIntoTest {
    @get:Rule val rule = createComposeRule()
    private val hub = ApplicationProvider.getApplicationContext<OpenComsApp>().hub

    @Suppress("UNCHECKED_CAST")
    private val state = hub.relay.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(hub.relay) as MutableStateFlow<RelayState>

    @After fun stop() { state.value = RelayState.UNPAIRED }

    private val shot = Uri.parse("content://media/external/images/media/7")
    private fun send(vararg uris: Uri) =
        if (uris.size == 1) Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.toList()))

    private fun got(i: Intent) = sharedWithUs(i, "dev.opencoms")

    @Test fun `takes the pictures another app shares`() {
        assertEquals(listOf(shot), got(send(shot)))
        assertEquals(FileShelf.MAX_FILES, got(send(*Array(FileShelf.MAX_FILES + 3) { Uri.parse("content://media/$it") })).size)
        assertEquals("an ordinary start", emptyList<Uri>(), got(Intent(Intent.ACTION_MAIN)))
        assertEquals("text only", emptyList<Uri>(), got(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hi")))
        assertEquals("back through the recent apps", emptyList<Uri>(), got(send(shot).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
    }

    /** This app may read them and the one that shares may not, so it could get them sent somewhere. */
    @Test fun `never our own files`() {
        for (bad in listOf("file:///data/data/dev.opencoms/files/messages.json", "content://dev.opencoms.files/x", "content://0@dev.opencoms.files/x", "content://dev.opencoms/x", "content:///x", "https://example.com/a.png")) {
            assertEquals(bad, emptyList<Uri>(), got(send(Uri.parse(bad))))
            assertEquals(bad, listOf(shot), got(send(Uri.parse(bad), shot)))
        }
        assertEquals("another app whose name only begins alike", 1, got(send(Uri.parse("content://dev.opencomsx.files/x"))).size)
    }

    @Test fun `the person picks who sees it, among those that can`() {
        state.value = RelayState.ONLINE
        val agents = listOf(
            AgentInfo("claude-code", "Claude", "claude", "claude", true, vendor = "claude", takes = listOf("image", "file")),
            AgentInfo("grok-build", "Grok", "grok", "grok", true, vendor = "grok"),
        )
        hub.onRelayEnvelope(Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(agents), from = Senders.BRIDGE))
        var to: String? = null
        // The badge breathes for as long as it is on screen, so the clock only moves when told to.
        rule.mainClock.autoAdvance = false
        rule.setContent { OpenComsTheme { SharePage(hub, {}) { to = it.id } } }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Grok").assertDoesNotExist()
        rule.onNodeWithText("Claude").performClick()
        rule.mainClock.advanceTimeBy(500)
        assertEquals("pc:claude-code", to)
    }
}
