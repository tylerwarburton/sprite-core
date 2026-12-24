package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PartsTest {
    private fun p(seq: Int, t: String, r: String = "m1") = MsgAgentPartBody(r, seq, t)

    @Test fun speaksInOrderAndFinalSaysOnlyTheTail() {
        val t = PartTracker()
        assertEquals(listOf("Hi there."), t.onPart(p(0, "Hi there."))!!.speak.map { it.text })
        assertEquals("Hi there. How are you?", t.onPart(p(1, "How are you?"))!!.shown)
        assertEquals("Anything else?", t.onFinal("m1", "Hi there.  How are you? Anything else?"))
        assertNull(t.onPart(p(2, "late")))
    }

    @Test fun outOfOrderPartsWaitForTheGap() {
        val t = PartTracker()
        assertEquals(emptyList(), t.onPart(p(1, "Two."))!!.speak)
        assertEquals(listOf("One.", "Two."), t.onPart(p(0, "One."))!!.speak.map { it.text })
        assertNull(t.onPart(p(0, "One.")))
    }

    @Test fun finalWithoutPartsOrMismatch() {
        val t = PartTracker()
        assertEquals("Whole reply.", t.onFinal("m2", "Whole reply."))
        t.onPart(p(0, "Something else.", "m3"))
        assertEquals("", t.onFinal("m3", "Different text entirely."))
        assertEquals("No id.", t.onFinal(null, "No id."))
    }

    @Test fun missingFirstPartMeansFinalSpeaksEverything() {
        val t = PartTracker()
        t.onPart(p(1, "Second.", "m4"))
        assertEquals("First. Second.", t.onFinal("m4", "First. Second."))
    }

    @Test fun shortStopsInTimeAndTheFinalAddsNothing() {
        val t = PartTracker(short = true)
        assertEquals(listOf("One. Two."), t.onPart(p(0, "One. Two."))!!.speak.map { it.text })
        val u = t.onPart(p(1, "Three. Four."))!!
        assertEquals(listOf("Three."), u.speak.map { it.text })
        assertEquals("One. Two. Three.", u.shown)
        assertEquals(2, u.before)
        assertEquals(emptyList(), t.onPart(p(2, "Five."))!!.speak)
        assertEquals("", t.onFinal("m1", Emotions.reply("One. Two. Three. Four. Five. Six.").short().spoken))
    }

    /** "Let me check." and then a tool: only the text after it is in the final. */
    @Test fun answerAfterAPauseIsStillSaid() {
        val t = PartTracker(short = true)
        t.onPart(p(0, "Let me check."))
        t.onPause("m1")
        assertEquals("It's at 3.", t.onFinal("m1", "It's at 3."))

        t.onPart(p(0, "Let me check.", "m2"))
        t.onPause("m2")
        assertEquals(1, t.onPart(p(1, "It's at 3.", "m2"))!!.before)
        assertEquals("Shall I move it?", t.onFinal("m2", "It's at 3. Shall I move it?"))

        // however much was said along the way, the answer gets its own three sentences
        for ((i, s) in listOf("I'll write a script.", "I'll use the test runner. It's built in. That's enough.").withIndex()) {
            t.onPart(p(i, s, "m4"))
            t.onPause("m4")
        }
        assertEquals(listOf("Done.", "It's called primes. The test passed."), listOf(p(2, "Done.", "m4"), p(3, "It's called primes. The test passed.", "m4")).flatMap { t.onPart(it)!!.speak }.map { it.text })
        assertEquals("", t.onFinal("m4", "Done. It's called primes. The test passed."))

        // the pause can overtake the last words before it
        t.onPause("m3")
        t.onPart(p(0, "Let me check.", "m3"))
        assertEquals("It's at 3.", t.onFinal("m3", "It's at 3."))
    }
}
