package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTest {
    private val clock = { m: Int -> "%d:%02d".format(m / 60, m % 60) }
    private fun number(address: String) = Screen.of("[x](number:$address)")?.fields?.single() as Screen.Number?
    private fun shown(address: String) = number(address)!!.let { it.shown(it.start, clock) }

    @Test fun everythingOnItGoesBack() {
        val s = Screen.of("# Dinner\n[**Guests**](number:4?min=1&max=12&unit=people)\n[At](time:19:00)\n[Table](pick:Inside | Outside)\n- [ ] High chair\n- [x] Parking\n[Book it](reply:) [Not now](reply:)")!!
        assertTrue((s.parts.first() as Screen.Show).block is MdBlock.Heading)
        assertEquals(listOf("Book it", "Not now"), s.buttons)
        assertEquals("Guests: 4 people\nAt: 19:00\nTable: Inside\n☐ High chair\n☑ Parking\nBook it", s.answer(s.fields.map { it.start }, "Book it", clock))
        assertEquals("Guests: 6 people\nAt: 19:30\nTable: Outside\n☑ High chair\n☐ Parking", s.answer(listOf(5, 1170, 1, 1, 0), null, clock))
    }

    @Test fun numbers() {
        assertEquals("40", shown("40"))
        assertEquals("7.5 km", shown("7.5?min=0&max=20&step=0.5&unit=km"))
        assertEquals("-$5", shown("-5?min=-10&max=10&unit=$"))
        assertEquals("68°F", shown("68?min=50&max=90&unit=°F"))
        assertEquals(101, number("0")!!.count)
        for (bad in listOf("", "x", "5?max=4", "1?step=0", "1?min=9&max=2", "1?max=99999", "1e9", "1?min=x")) assertNull(bad, number(bad))
    }

    @Test fun thingsToLookAt() {
        val s = Screen.of("Almost there\n[Backup](progress:60)\n![Front](file:f_1)\n[Tea](timer:180)")!!
        assertEquals(Screen.Progress("Backup", 60), s.parts[1])
        assertEquals(Screen.Picture("Front", "f_1"), s.parts[2])
        assertTrue((s.parts[3] as Screen.Show).block is MdBlock.Buttons)
        assertTrue(s.fields.isEmpty() && s.buttons.isEmpty())
    }

    /** One wrong line and it is ordinary text, so nobody fills in something other than what was meant. */
    @Test fun mistakes() {
        for (bad in listOf("", "\n", "[At](time:25:00)", "[At](time:7 PM)", "[T](pick:One)", "[T](pick:A | A)", "[B](progress:120)", "[a](number:1) [b](number:2)", "[T](pick:A (old) | B)", "[x](number:1)\n[y](number:z)", "- [ ] a\n".repeat(41))) assertNull(bad, Screen.of(bad))
    }

    private val dinner = "How many?\n\n```screen\n# Dinner\n[Guests](number:4?min=1&max=12)\n[Table](pick:Inside | Outside)\n[Backup](progress:60)\n- [ ] High chair\n![Front](file:f_1)\n[Book it](reply:)\n```"
    private fun body(md: String) = MsgAgentBody(md, listOf(Segment("How many?")), null, "How many?")

    @Test fun anAnswerWithAScreen() {
        val b = body(dinner).tidyScreens(true)
        assertEquals(dinner, b.text)
        assertEquals("Dinner", b.screen!!.title)
        assertEquals("How many?", b.withoutScreen.text)
        assertNull(body("Hi").screen)
    }

    /** Off, broken or one too many: still readable, and no button that would send half of it. */
    @Test fun aScreenAsText() {
        val plain = "How many?\n\n# Dinner\n- Guests: 4\n- Table: Inside, Outside\n- Backup: 60%\n- [ ] High chair"
        assertEquals(plain, body(dinner).tidyScreens(false).text)
        val two = body("$dinner\n\n$dinner").tidyScreens(true)
        assertEquals("$dinner\n\n$plain", two.text)
        val broken = body("Hm\n```screen\n[Guests](number:many)\nThe rest\n```").tidyScreens(true)
        assertNull(broken.screen)
        assertEquals("Hm\n[Guests](number:many)\nThe rest", broken.text)
        assertEquals("Hi\n```\n[a](number:1)\n```", body("Hi\n```\n[a](number:1)\n```").tidyScreens(false).text)
    }

    @Test fun aValueOutsideTheFieldStaysInside() {
        val s = Screen.of("[Table](pick:Inside | Outside)")!!
        assertEquals("Table: Outside", s.answer(listOf(99), null, clock))
    }
}
