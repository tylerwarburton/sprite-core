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
}
