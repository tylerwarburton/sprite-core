package dev.opencoms.phone

import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.choices
import dev.opencoms.protocol.later
import dev.opencoms.protocol.screen
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreensTest {
    private val page = "Shall I book it?\n```screen\n[Guests](number:4?min=1&max=12)\n[Book it](reply:)\n```"

    @Test fun offUntilThePersonSwitchesItOn() {
        var saved: String? = null
        val s = ScreenSwitch(null) { saved = it }
        assertFalse(s.on("pc:claude"))
        s.turn(listOf("pc:claude"), true)
        val later = ScreenSwitch(saved) {}
        assertTrue(later.on("pc:claude")); assertFalse(later.on("pc:grok"))
        assertFalse(ScreenSwitch("{") {}.on("pc:claude"))
    }

    /** The computer tells an agent about screens only when it reads this. */
    @Test fun onlyThoseHearAboutIt() {
        val body = Protocol.json.encodeToJsonElement(MsgUserBody.serializer(), MsgUserBody("hi", shows = Protocol.SHOWS + Protocol.SCREEN)).jsonObject
        fun shows(on: Boolean) = Protocol.json.decodeFromJsonElement(MsgUserBody.serializer(), Hub.withSetting(body, true, "", on)).shows!!
        assertEquals(Protocol.SHOWS, shows(false)); assertTrue("screen" in shows(true))
        assertFalse("```screen" in PhoneNote.of("m")); assertTrue("```screen" in PhoneNote.of("m", screens = true))
        // An older watch says nothing about what it shows.
        assertFalse("shows" in Hub.withSetting(Protocol.json.encodeToJsonElement(MsgUserBody.serializer(), MsgUserBody("hi")).jsonObject, true, "", true))
    }

    @Test fun aPageIsNeverReadAloud() {
        val on = answerOf(page, "q", screens = true)
        assertNotNull(on.screen); assertEquals("Shall I book it?", on.spoken); assertEquals("q", on.replyTo)
        val off = answerOf(page, "q", screens = false)
        assertNull(off.screen); assertFalse("```" in off.text); assertTrue("Guests" in off.text)
    }

    private val now = 1_000_000L
    private fun ask(options: List<String>?, minutes: Int = 30) = AskBody("q", "Deploy now?", options, true, now + minutes * 60_000L)

    @Test fun aQuestionHasItsAnswersToTap() {
        val b = Asking.body(ask(listOf("Yes", "No")), now)
        assertEquals(listOf("Yes", "No"), b.choices.map { it.label }); assertNotNull(b.later); assertEquals("Deploy now?", b.spoken)
        // More than the watch can show at once are also said.
        val many = Asking.body(ask(listOf("One", "Two", "Three")), now)
        assertTrue(many.choices.isEmpty()); assertTrue("One, Two, Three" in many.spoken); assertTrue("[Three](reply:)" in many.text)
        val odd = Asking.body(ask(listOf("a](tel:911)", "b")), now)
        assertFalse("](reply:)" in odd.text); assertTrue("Options:" in odd.text)
        assertEquals("Deploy now?", Asking.body(ask(null), now).spoken)
    }

    @Test fun laterOnlyWhileThereIsTime() {
        assertNull(Asking.body(ask(listOf("Yes", "No"), minutes = 1), now).later)
        assertFalse("the agent's own answer", Asking.canWait(ask(listOf("Now", "Later")), now))
        assertEquals(10 * 60_000L, Asking.wait(ask(null), now)); assertEquals(3 * 60_000L, Asking.wait(ask(null, minutes = 6), now))
        assertTrue(Asking.isLater("later.")); assertFalse(Asking.isLater("Later today"))
        assertEquals("id", Asking.againId("id", 0)); assertEquals("id", Asking.idOf(Asking.againId("id", 2)))
    }
}
