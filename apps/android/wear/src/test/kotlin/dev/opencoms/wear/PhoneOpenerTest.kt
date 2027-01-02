package dev.opencoms.wear

import dev.opencoms.protocol.OpenAnswer
import dev.opencoms.protocol.OpenRequest
import dev.opencoms.protocol.OpenWire
import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneOpenerTest {
    private val sent = mutableListOf<OpenRequest>()
    private val started = mutableListOf<Pair<String, String?>>()
    private var phone: String? = "z-flip"
    private var starts: suspend () -> Unit = {}

    // Unconfined: everything up to the answer has run when chat() returns.
    private val opener = PhoneOpener(
        CoroutineScope(Dispatchers.Unconfined), node = { phone },
        send = { path, data, _ -> assertEquals(OpenWire.PATH, path); sent += Protocol.json.decodeFromString(OpenRequest.serializer(), data.decodeToString()); true },
        start = { link, node -> starts(); started += link to node },
    )
    private val phase get() = opener.state.value?.phase

    private fun answer(locked: Boolean = false, app: String? = null, id: String = sent.last().id) =
        opener.onAnswer(Protocol.json.encodeToString(OpenAnswer.serializer(), OpenAnswer(id, locked, app)).encodeToByteArray())

    @Test fun opensOnThePhoneItAsked() {
        opener.chat("pc:claude")
        assertEquals(OnPhone.Phase.OPENING, phase); assertTrue(started.isEmpty())
        answer(app = "Claude")
        assertEquals(OnPhone.Phase.OPEN, phase); assertEquals("Claude", opener.state.value?.app)
        assertEquals(listOf("opencoms://open?chat=pc%3Aclaude" to "z-flip"), started)
    }

    @Test fun saysWhenThePhoneIsLocked() {
        opener.ask("7"); answer(locked = true)
        assertEquals(OnPhone.Phase.LOCKED, phase); assertEquals("opencoms://open?ask=7", started.single().first)
    }

    @Test fun opensWebPagesAndNothingElse() {
        opener.link("https://example.com/a"); answer()
        assertEquals("https://example.com/a" to "z-flip", started.single())
        opener.link("intent://x#Intent;end")
        assertEquals(OnPhone.Phase.FAILED, phase); assertEquals(1, sent.size)
    }

    /** A phone without OpenComs can't answer, so it isn't asked. */
    @Test fun getsTheAppOnAPhoneThatDoesNotHaveIt() {
        phone = null
        opener.getApp()
        assertEquals(OnPhone.Phase.OPEN, phase); assertTrue(sent.isEmpty())
        assertEquals(listOf<Pair<String, String?>>(PhoneOpener.GET_APP to null), started)
        starts = { error("no phone") }
        opener.getApp()
        assertEquals(OnPhone.Phase.UNREACHABLE, phase)
    }

    @Test fun saysWhenThereIsNoPhone() {
        phone = null
        opener.chat("pc:claude")
        assertEquals(OnPhone.Phase.UNREACHABLE, phase); assertTrue(sent.isEmpty())
    }

    @Test fun saysWhenItCannotOpen() {
        starts = { error("no") }
        opener.chat("pc:claude"); answer()
        assertEquals(OnPhone.Phase.FAILED, phase)
    }

    @Test fun aLateAnswerToAnOlderTapChangesNothing() {
        starts = { awaitCancellation() }
        opener.chat("pc:claude"); val old = sent.last().id
        opener.chat("pc:chatgpt"); answer(id = old, locked = true)
        assertEquals(OnPhone.Phase.OPENING, phase); assertEquals("pc:chatgpt", opener.state.value?.request?.chat)
        opener.close(); answer()
        assertEquals(null, opener.state.value)
    }
}
