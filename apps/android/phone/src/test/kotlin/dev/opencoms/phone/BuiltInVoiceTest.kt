package dev.opencoms.phone

import dev.opencoms.ui.BuiltInVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInVoiceTest {
    @Test fun `a text too long for Android is cut after a sentence, and nothing is lost`() {
        assertEquals(listOf("Hello."), BuiltInVoice.parts(" Hello. "))
        assertEquals(emptyList<String>(), BuiltInVoice.parts("  "))
        assertEquals(listOf("One two three.", "Four five six."), BuiltInVoice.parts("One two three. Four five six.", max = 20))
        assertEquals(listOf("one two three", "four five"), BuiltInVoice.parts("one two three four five", max = 14))
        val endless = "x".repeat(10_000)
        assertEquals(endless, BuiltInVoice.parts(endless).joinToString(""))
        assertTrue(BuiltInVoice.parts(endless).all { it.length <= 3_900 })
    }

    @Test fun `only a service that turns us away rests, and not forever`() {
        var now = 0L
        val r = Resting(forMs = 100) { now }
        assertFalse(r.failed("grok", "timeout"))
        assertFalse(r.failed("grok", "error 503"))
        assertEquals(emptySet<String>(), r.ids)
        assertTrue(r.failed("grok", "error 401"))
        assertFalse("already resting", r.failed("grok", "error 401"))
        assertEquals(setOf("grok"), r.ids)
        now = 100
        assertEquals(emptySet<String>(), r.ids)
        r.failed("grok", "error 402")
        assertTrue(r.works("grok"))
        assertEquals(emptySet<String>(), r.ids)
    }
}
