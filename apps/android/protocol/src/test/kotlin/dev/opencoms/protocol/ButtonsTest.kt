package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonsTest {
    private fun one(address: String) = AnswerButton.line("[x]($address)")?.single()
    private fun body(md: String) = MsgAgentBody(md, listOf(Segment("Which one?")), null, "Which one?")

    @Test fun eachKind() {
        assertEquals(listOf(AnswerButton.Reply("3:00"), AnswerButton.Reply("4:30")), AnswerButton.line("[3:00](reply:) [**4:30**](reply:)"))
        assertEquals("10 min", one("timer:600")!!.detail)
        assertEquals("1 h 30 s", one("timer:3630")!!.detail)
        assertEquals("+15550100", one("tel:+15550100")!!.detail)
        assertEquals("Corner Bakery, Main St", one("geo:0,0?q=Corner%20Bakery%2C%20Main%20St")!!.detail)
        assertEquals("40.7,-74.0", one("geo:40.7,-74.0")!!.detail)
    }

    /** What a tap uses can't be hidden, run a dialer code, or go anywhere else. */
    @Test fun nothingElse() {
        for (a in listOf("timer:0", "timer:x", "timer:90000", "tel:*21*555#", "tel:", "geo:0,0", "geo:0,0?q=", "https://a.com", "intent:x", "sms:1", "javascript:1")) assertNull(a, one(a))
        assertNull(AnswerButton.line("Call [Sam](tel:+15550100) now"))
        // the label stays as words
        assertEquals("x", (Markdown.parse("[x](tel:*21#)").single() as MdBlock.Paragraph).spans.single().text)
    }

    @Test fun rowsAreOneSet() {
        val b = Markdown.parse("Which one?\n[3:00](reply:)\n[4:30](reply:)\n\n[Dr. Lee](tel:+15550100)")
        assertEquals(2, b.size); assertEquals(3, (b[1] as MdBlock.Buttons).buttons.size)
        assertTrue(Markdown.parse("```\n[3:00](reply:)\n```").single() is MdBlock.Code)
    }

    @Test fun aQuestionCanWait() {
        val q = body("Which one?\n\n[7:10](reply:) [9:30](reply:) [Later](reply:later)")
        assertEquals(listOf("7:10", "9:30"), q.choices.map { it.label }); assertEquals("Later", q.later?.label); assertFalse(q.hasCards)
        assertNull(body("Which one?\n\n[7:10](reply:)").later)
    }

    @Test fun choicesSitUnderTheShortAnswer() {
        val two = body("Which one?\n\n[3:00](reply:) [4:30](reply:)")
        assertEquals(listOf("3:00", "4:30"), two.choices.map { it.label }); assertFalse(two.hasMore); assertFalse(two.hasCards)
        // too many or too long: behind "More"
        for (md in listOf("[a](reply:) [b](reply:) [c](reply:)", "[Tomorrow morning](reply:) [b](reply:)")) {
            val x = body("Which one?\n\n$md"); assertTrue(x.choices.isEmpty()); assertTrue(x.hasCards)
        }
        assertTrue(body("Which one?\n\n[a](reply:) [Dr. Lee](tel:+15550100)").hasCards)
    }
}
