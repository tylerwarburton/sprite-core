package dev.opencoms.phone

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentOrderTest {
    private var saved: String? = null
    private fun open() = AgentOrder(saved) { saved = it }
    private fun AgentOrder.sorted(vararg v: String) = v.sortedBy { rank(it) }

    @Test fun `a new agent goes to the end, and several at once come in the app's order`() {
        val o = open()
        o.saw(listOf("openrouter", "grok", "claude"))
        assertEquals(listOf("claude", "grok", "openrouter"), o.vendors.value)
        o.saw(listOf("chatgpt", "claude"))
        assertEquals(listOf("claude", "grok", "openrouter", "chatgpt"), o.vendors.value)
        assertEquals("kept for the next start", o.vendors.value, open().vendors.value)
    }

    @Test fun `the person's order stays when agents come and go`() {
        val o = open()
        o.saw(listOf("claude", "grok", "openrouter", "ollama"))
        // Grok is stopped meanwhile, so it isn't among the ones that were moved.
        o.arrange(listOf("ollama", "claude", "openrouter"))
        assertEquals(listOf("ollama", "grok", "claude", "openrouter"), o.vendors.value)
        o.saw(listOf("claude", "grok", "openrouter", "ollama", "gemini"))
        assertEquals(listOf("ollama", "grok", "claude", "openrouter", "gemini"), o.vendors.value)
        assertEquals("one nobody noted yet comes last", listOf("ollama", "claude", "something-new"), o.sorted("something-new", "claude", "ollama"))
    }

    @Test fun `what can't be read is no order`() {
        saved = "not json"
        assertEquals(listOf("claude", "openrouter"), open().sorted("openrouter", "claude"))
    }

    @Test fun `dragging passes a neighbour when the edge reaches its middle and goes back the same way`() {
        val r = Reorder(Orientation.Vertical)
        val all = listOf("a", "b", "c")
        fun laidOut() = r.of(all) { it }.forEachIndexed { i, id -> r.placed(id, Offset(0f, i * 100f), 300, 100) }
        laidOut(); r.start("a", all)
        r.move(Offset(0f, 40f)); assertEquals(all, r.of(all) { it })
        r.move(Offset(0f, 20f)); assertEquals(listOf("b", "a", "c"), r.of(all) { it })
        r.move(Offset.Zero); assertEquals("the old places don't move it back", listOf("b", "a", "c"), r.of(all) { it })
        laidOut(); assertEquals("it stays under the finger", -40f, r.shift("a"))
        r.move(Offset(0f, -20f)); assertEquals(all, r.of(all) { it })
        laidOut(); r.move(Offset(0f, 500f)); assertEquals(listOf("b", "c", "a"), r.drop())
        // Someone new meanwhile comes last.
        assertEquals(listOf("b", "c", "a", "d"), r.of(all + "d") { it })
        r.settled(); assertEquals(all, r.of(all) { it })
    }

    @Test fun `a wide one passes a small neighbour without going all the way over it`() {
        var moved = 0
        val r = Reorder(Orientation.Horizontal) { moved++ }
        r.placed("wide", Offset.Zero, 300, 50); r.placed("small", Offset(300f, 0f), 50, 50)
        r.start("wide", listOf("wide", "small"))
        r.move(Offset(20f, 0f)); assertEquals(0, moved)
        r.move(Offset(10f, 0f)); assertEquals(1, moved)
        r.placed("small", Offset.Zero, 50, 50); r.placed("wide", Offset(50f, 0f), 300, 50)
        r.move(Offset(1f, 0f)); assertEquals("it stays there", listOf("small", "wide"), r.drop()); assertEquals(1, moved)
    }
}
