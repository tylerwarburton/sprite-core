package dev.opencoms.wear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.StatusBody
import dev.opencoms.protocol.StatusStates
import dev.opencoms.protocol.Types
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaitingTest {
    private var awake = false
    private var nudges = 0
    private fun TestScope.waiting() = Waiting(backgroundScope, { awake = it }, { nudges++ })
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun `stays awake and nudges the phone until the answer comes`() = runTest {
        val w = waiting()
        w.asked("q1")
        after(34_000)
        assertTrue(awake)
        assertEquals(8, nudges)
        assertTrue(w.isFor("q1"))
        w.over("q1")
        assertFalse(awake)
        after(60_000)
        assertEquals(8, nudges)
        assertFalse(w.isFor("q1"))
    }

    @Test fun `sleeps only when every question is answered`() = runTest {
        val w = waiting()
        w.asked("q1"); w.asked("q2")
        w.over("q1"); w.over("q1"); w.over(null)
        assertTrue(awake)
        w.over("q2")
        assertFalse(awake)
    }

    @Test fun `the answer to real work still comes, but isn't spoken out of nowhere`() = runTest {
        val w = waiting()
        w.asked("q1")
        after(Waiting.SPEAK_MS)
        assertFalse(w.isFor("q1"))
        assertTrue(awake)
        nudges = 0
        after(60_000)
        assertEquals(3, nudges)
        w.over("q1")
        assertFalse(awake)
    }

    @Test fun `gives up in the end`() = runTest {
        val w = waiting()
        w.asked("q1")
        after(Waiting.WAIT_MS)
        assertFalse(awake)
        assertFalse(w.isFor("q1"))
    }

    private val spoken = mutableListOf<String>()
    private val hub = WatchHub(ApplicationProvider.getApplicationContext<Application>()).also { h ->
        h.say = { body, _, _, _ -> spoken += body.spoken }
        h.open = true
        h.shown = "pc:chatgpt"
    }
    private fun answer(replyTo: String?) =
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply("It rains.", replyTo = replyTo), from = Senders.PHONE, agent = "pc:chatgpt"))

    @Test fun `a slow answer is spoken although the screen went off`() {
        hub.foreground = false
        hub.waiting.asked("q1")
        answer("q1")
        assertEquals(listOf("It rains."), spoken)
        // Once. The same id again is nothing anyone waits for.
        answer("q1")
        assertEquals(1, spoken.size)
    }

    @Test fun `with the screen off nothing else is spoken`() {
        hub.foreground = false
        answer(null)
        answer("asked on the phone")
        hub.waiting.asked("q1")
        hub.onEnvelope(Envelope.make(Types.STATUS, StatusBody(StatusStates.ERROR, ref = "q1"), from = Senders.PHONE, agent = "pc:chatgpt"))
        answer("q1")
        assertEquals(emptyList<String>(), spoken)
    }

    @Test fun `an answer never talks into the open microphone`() {
        hub.foreground = true
        hub.waiting.asked("q1")
        hub.micOpen = true
        answer("q1")
        assertEquals(emptyList<String>(), spoken)
        hub.micOpen = false
        assertEquals(listOf("It rains."), spoken)
        hub.micOpen = false
        assertEquals(1, spoken.size)
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) {
            assertTrue("never: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    @Test fun `what is said to a phone that is off is kept, and sent once when it's back`() {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Envelope>()
        hub.listed = { PhoneFinder.Listed("flip", true) }
        // Wear OS takes it, although nobody is there.
        hub.carry = { env, _ -> sent.add(env) }
        hub.ackMs = 300
        hub.sendText("pc:chatgpt", "Will it rain?")
        until("kept") { hub.unsent.waiting.value.isNotEmpty() }
        assertEquals(Unsent.SAVED, hub.states.value["pc:chatgpt"]?.status)
        assertEquals(PhoneLink.NONE, hub.phone.value)
        // It asks if the phone is there before it sends the words again.
        until("asked") { sent.any { it.type == Types.AGENTS_LIST } }
        assertEquals(1, sent.count { it.type == Types.MSG_USER })
        hub.onEnvelope(Envelope.make(Types.PONG, EmptyBody(), from = Senders.PHONE), "flip")
        until("tried again") { sent.count { it.type == Types.MSG_USER } > 1 }
        val id = sent.first { it.type == Types.MSG_USER }.id
        assertTrue(hub.unsent.waiting.value.isNotEmpty())
        hub.onEnvelope(Envelope.make(Types.STATUS, StatusBody(StatusStates.RECEIVED, ref = id), from = Senders.PHONE, agent = "pc:chatgpt"), "flip")
        until("gone") { hub.unsent.waiting.value.isEmpty() }
        assertEquals(setOf(id), sent.filter { it.type == Types.MSG_USER }.map { it.id }.toSet())
        assertEquals(PhoneLink.CONNECTED, hub.phone.value)
    }

    @Test fun `with two questions on their way no answer takes the place of the other`() {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Envelope>()
        hub.foreground = true
        hub.listed = { PhoneFinder.Listed("flip", true) }
        hub.carry = { env, _ -> sent.add(env) }
        hub.sendText("pc:chatgpt", "Will it rain?")
        until("sent") { sent.size == 1 }
        hub.sendText("pc:chatgpt", "And tomorrow?")
        until("sent too") { sent.size == 2 }
        val (first, second) = sent.map { it.id }
        answer(first)
        // It waits as a message, and the screen stays with the second question.
        assertEquals(listOf("It rains."), hub.messages.value.map { it.body.spoken })
        assertTrue(hub.states.value["pc:chatgpt"]!!.thinking)
        hub.onEnvelope(Envelope.make(Types.MSG_AGENT, Emotions.reply("Sunny.", replyTo = second), from = Senders.PHONE, agent = "pc:chatgpt"))
        assertEquals("Sunny.", hub.states.value["pc:chatgpt"]?.last?.spoken)
        assertEquals(1, hub.messages.value.size)
        hub.openMessage("pc:chatgpt")
        assertEquals("It rains.", hub.states.value["pc:chatgpt"]?.last?.spoken)
        assertTrue(hub.messages.value.isEmpty())
    }
}
