package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardsTest {
    private fun table(vararg rows: Pair<String, String>) = "| Day | Sales |\n|---|---|\n" + rows.joinToString("\n") { "| ${it.first} | ${it.second} |" }
    private fun one(md: String) = Cards.of(md).single()

    @Test fun amountsAreCompared() {
        val n = one(table("Mon" to "$500", "Tue" to "$1,000", "Wed" to "$250.50")) as Card.Numbers
        assertEquals("Sales", n.title)
        assertEquals(listOf("Mon", "Tue", "Wed"), n.rows.map { it.name })
        assertEquals(listOf("$500", "$1,000", "$250.50"), n.rows.map { it.shown })
        assertEquals(listOf(0.5f, 1f, 0.2505f), n.rows.map { it.part })
        assertTrue(one(table("a" to "20%", "b" to "80 %")) is Card.Numbers)
        assertTrue(one(table("a" to "12 km", "b" to "8 km")) is Card.Numbers)
    }

    @Test fun otherTablesStayRows() {
        for (t in listOf(
            table("a" to "$5", "b" to "€5"), table("a" to "5 MB", "b" to "1 GB"), table("a" to "3:00", "b" to "4:30"),
            table("a" to "2024", "b" to "2026"), table("a" to "0", "b" to "0"), table("a" to "5"), table("a" to "5", "b" to ""),
            table("a" to "-5", "b" to "5"), "| A | B | C |\n|---|---|---|\n| 1 | 2 | 3 |\n| 1 | 2 | 3 |",
        )) assertTrue(t, one(t) is Card.Rows)
    }

    @Test fun linksGetTheirOwnCard() {
        assertEquals(Card.Link(WebLink("https://www.rtings.com/a?b=1", "Best earbuds")), one("- [Best **earbuds**](https://www.rtings.com/a?b=1)"))
        assertEquals("rtings.com", WebLink("https://www.rtings.com/a?b=1", "").site)
        assertEquals(Card.Link(WebLink("https://a.com/x", "")), one("https://a.com/x"))
        // words around it stay
        val c = Cards.of("Read [this](https://a.com) and [that](https://b.com), then [this](https://a.com).")
        assertEquals(3, c.size); assertTrue(c[0] is Card.Words)
        assertEquals(listOf("a.com", "b.com"), c.drop(1).map { (it as Card.Link).link.site })
    }

    @Test fun onlyWebPagesOpen() {
        for (a in listOf("mailto:a@b.com", "javascript:alert(1)", "file:///etc/passwd", "tel:123", "https://")) {
            assertTrue(a, Cards.of("[x]($a)").none { it is Card.Link })
        }
    }

    @Test fun aLinkIsMoreToSee() {
        assertTrue(MsgAgentBody("See [this](https://a.com).", listOf(Segment("See this.")), null, "See this.").hasCards)
        assertFalse(MsgAgentBody("All done.", listOf(Segment("All done.")), null, "All done.").hasCards)
    }
}
