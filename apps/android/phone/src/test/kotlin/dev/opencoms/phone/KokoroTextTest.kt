package dev.opencoms.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KokoroTextTest {
    // The real list, which goes into the app as it is.
    private val list = SoundList(File("src/main/assets/kokoro/us.txt").readBytes())
    private val kokoro = KokoroText(list)

    @Test fun `finds words anywhere in the list`() {
        assertEquals("ænd", list.find("and"))
        val lines = File("src/main/assets/kokoro/us.txt").readLines()
        for (line in listOf(lines.first(), lines[1], lines[lines.size / 2], lines[lines.size - 2], lines.last())) {
            assertEquals(line.substringAfter('\t'), list.find(line.substringBefore('\t')))
        }
        assertNull(list.find("zzzz"))
        assertNull(list.find(""))
        assertNull(SoundList(ByteArray(0)).find("and"))
    }

    @Test fun `numbers, money and times become words`() {
        fun said(s: String) = KokoroText.spellOut(s).replace(Regex("\\s+"), " ").trim()
        assertEquals("nineteen eighty four", said("1984"))
        assertEquals("twenty twenty six", said("2026"))
        assertEquals("two thousand five", said("2005"))
        assertEquals("one thousand two hundred thirty four", said("1,234"))
        assertEquals("three point one four", said("3.14"))
        assertEquals("zero point one point one eighty three", said("0.1.183").replace("one hundred eighty three", "one eighty three"))
        assertEquals("three dollars and fifty cents", said("$3.50"))
        assertEquals("one dollar", said("$1"))
        assertEquals("two point five million dollars", said("$2.5M"))
        assertEquals("twenty five percent", said("25%"))
        assertEquals("at three thirty P M", said("at 3:30 PM"))
        assertEquals("three P M", said("3:00pm"))
        assertEquals("five P M", said("5pm"))
        assertEquals("seven o'clock", said("7:00"))
        assertEquals("nine oh five", said("9:05"))
        assertEquals("the twenty first", said("the 21st"))
        assertEquals("December thirtieth", said("December 30th"))
        assertEquals("five five five one two three four", said("5551234"))
        assertEquals("ten to fifteen kilometers", said("10-15 km"))
        assertEquals("minus five degrees Celsius", said("-5°C"))
        assertEquals("I am here", said("I am here"))
    }

    @Test fun `little words follow the sound after them`() {
        assertEquals("ði ˈæpᵊl", kokoro.sounds("the apple"))
        assertTrue(kokoro.sounds("the house").startsWith("ðə h"))
        assertTrue(kokoro.sounds("go to work").contains(" tə w"))
        assertTrue(kokoro.sounds("I used to go").contains("jˈust"))
        assertTrue(kokoro.sounds("I live here").contains("lˈɪv"))
        assertTrue(kokoro.sounds("a live show").contains("lˈIv"))
    }

    @Test fun `endings that aren't in the list`() {
        assertEquals("ɡɹˈɑks", kokoro.word("groks"))
        assertEquals("ˈæps", kokoro.word("apps"))
        assertTrue(kokoro.word("Alex's").endsWith("ᵻz"))
        assertTrue(kokoro.word("texted").endsWith("ᵻd"))
    }

    @Test fun `names, abbreviations and made-up words are never dropped`() {
        assertEquals("ʧˈætʤˌipˌitˌi", kokoro.word("ChatGPT"))
        assertEquals("jˌuˌɛsbˈi", kokoro.word("USB"))
        for (w in listOf("Maribel", "Kubernetes", "Anthropic", "blorptastic", "xylqt", "Nguyen", "JSON", "npm", "Wranglerize", "OpenComs", "McFlurbin", "zzyzx")) {
            val s = kokoro.word(w)
            assertTrue("$w gave nothing", s.isNotEmpty())
            assertEquals("$w has sounds Kokoro doesn't know: $s", s.length, KokoroText.ids(s).size)
        }
    }

    @Test fun `every sound in the list is one Kokoro knows`() {
        val odd = File("src/main/assets/kokoro/us.txt").readLines().map { it.substringAfter('\t') }.filter { KokoroText.ids(it).size != it.length }
        assertTrue(odd.take(5).toString(), odd.isEmpty())
    }

    @Test fun `a whole sentence`() {
        val s = kokoro.sounds("Hi, this is how Claude will sound.")
        assertEquals("hˈI, ðɪs ɪz hˌW klˈɔd wɪl sˈWnd.", s)
    }

    @Test fun `speech starts with a short piece and nothing gets lost`() {
        val text = "Your meeting moved to three. Alex asked you to bring the new drawings, and the client wants to see the second floor again before the holidays start next week.\n\n" +
            "- Call the plumber\n- Order paint\n\nThe rest of the day is free, so I'd use it to finish the estimate for the kitchen, which is due on Friday at noon, and to answer the two emails that came in this morning."
        val pieces = KokoroText.cut(KokoroText.clean(text))
        assertTrue(pieces.first().length <= 60)
        assertTrue(pieces.all { it.length <= 240 })
        fun words(s: String) = Regex("\\w+").findAll(s).map { it.value }.toList()
        assertEquals(words(text), words(pieces.joinToString(" ")))
    }

    @Test fun `no piece is more than Kokoro takes`() {
        val hard = "1234567890".repeat(60) + " " + "a".repeat(900)
        val pieces = kokoro.pieces(hard)
        assertTrue(pieces.isNotEmpty())
        assertTrue(pieces.all { KokoroText.ids(it).size <= KokoroText.MOST })
        assertEquals(emptyList<String>(), kokoro.pieces("... 🎉 —"))
    }

    @Test fun `links and emoji aren't read out`() {
        assertEquals("See link now", KokoroText.clean("See https://example.com/a?b=c now"))
        assertFalse(kokoro.sounds("Done 🎉").contains("🎉"))
    }

    @Test fun `other languages go to the phone's own voice`() {
        assertTrue(KokoroText.canRead("The café is open."))
        assertFalse(KokoroText.canRead("今日はいい天気ですね"))
        assertFalse(KokoroText.canRead("Привет, как дела?"))
        assertFalse(KokoroText.canRead("Você já está aí? Não há ninguém à espera."))
        for (s in listOf("Das ist nicht schlimm, ich mache es morgen.", "Je ne sais pas, mais je regarde.", "No sé, pero yo creo que es una buena idea.", "Il treno parte alle otto e non si ferma.", "Dat weet ik niet, maar ik kijk even.")) {
            assertFalse(s, KokoroText.canRead(s))
        }
        for (s in listOf("Your table at La Table des Amis is booked.", "Flights to Los Angeles and Las Vegas leave at nine.", "El Paso, Los Angeles", "Done. Booked.")) {
            assertTrue(s, KokoroText.canRead(s))
        }
        assertTrue(KokoroText.canRead("42"))
    }
}
