package dev.opencoms.phone

import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.NoteStateBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WishesTest {
    private var saved: String? = null
    private val sent = mutableListOf<Pair<String, JsonObject>>()
    private fun wishes() = Wishes(CoroutineScope(Dispatchers.Unconfined), saved, { saved = it }) { t, b -> sent.add(t to b) }

    @Test fun oneAgentGetsBothAndItsOwnComeLast() {
        val w = wishes()
        assertEquals("", w.words.value.of("pc:claude"))
        w.write(null, " Be friendly. ")
        w.write("pc:claude", "Answer in German.")
        assertEquals("Be friendly.\nAnswer in German.", w.words.value.of("pc:claude"))
        assertEquals("Be friendly.", w.words.value.of("pc:grok"))
        // kept when the app closes
        assertEquals(w.words.value, wishes().words.value)
        w.write(null, ""); w.write("pc:claude", "")
        assertEquals(OwnWords(), wishes().words.value)
    }

    @Test fun neverLongerThanAMessageMayCarry() {
        val w = wishes()
        w.write(null, "x".repeat(9_000)); w.write("a", "y".repeat(9_000))
        assertTrue(w.words.value.of("a").length <= 4_000)
    }

    @Test fun unreadableIsLikeNone() {
        saved = "{"
        assertEquals(OwnWords(), wishes().words.value)
    }

    @Test fun showsWhatTheComputerSaysOrThatItIsTooOld() {
        val w = wishes()
        w.ask("claude-code")
        assertEquals(Types.NOTE_GET to JsonObject(mapOf("agent" to JsonPrimitive("claude-code"))), sent.single())
        w.onUnsupported(Types.MODELS_GET); assertFalse(w.tooOld.value)
        w.onUnsupported(Types.NOTE_GET); assertTrue(w.tooOld.value)
        w.onNote(NoteStateBody("claude-code", "You are…")); assertFalse(w.tooOld.value)
        assertEquals("You are…", w.notes.value["claude-code"]?.note)
        w.clear(); assertTrue(w.notes.value.isEmpty())
    }

    /** A field this app doesn't know, from a newer watch, goes on to the computer. */
    @Test fun aMessageSaysWhereItCameFrom() {
        val body = JsonObject(mapOf("text" to JsonPrimitive("hi"), "later" to JsonPrimitive(1)))
        val out = Hub.withSetting(body, fromWatch = true, wishes = "Be brief", screens = false)
        assertEquals(JsonPrimitive(1), out["later"])
        val said = Protocol.json.decodeFromJsonElement(MsgUserBody.serializer(), out)
        assertEquals(listOf("hi", "watch", "Be brief"), listOf(said.text, said.device, said.wishes))
        assertEquals("phone", Protocol.json.decodeFromJsonElement(MsgUserBody.serializer(), Hub.withSetting(body, false, "", false)).device)
    }

    @Test fun aKeyOnThisPhoneIsToldTheSame() {
        assertEquals("hi\n\n[watch]", PhoneNote.mark("hi", fromWatch = true))
        assertEquals("hi", PhoneNote.mark("hi", fromWatch = false))
        assertTrue("the model grok-4.7." in PhoneNote.of("grok-4.7"))
        assertTrue("OpenRouter picks" in PhoneNote.of("openrouter/auto"))
        val note = PhoneNote.of("m")
        assertEquals(note, PhoneNote.withWishes(note, ""))
        assertTrue(PhoneNote.withWishes(note, "Be brief").endsWith("follow these:\nBe brief"))
    }
}
