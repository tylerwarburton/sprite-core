package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShortReplyTest {
    private fun said(t: String) = Emotions.reply(t).short().spoken

    @Test fun shortAnswersStayAsTheyAre() {
        val t = "Two things left: the dentist at 3 p.m. today, and Dr. Lee at 7. Move one?"
        assertEquals(t, said(t))
        assertFalse(Emotions.reply(t).short().hasMore)
    }

    @Test fun longAnswersStopAfterThreeSentences() {
        val body = Emotions.reply("<<<happy>>>One. Two! <<<sad>>>Three? Four. Five.").short()
        assertEquals(listOf("One.", "Two!", "Three?"), body.segments.map { it.text })
        assertEquals(listOf("happy", "happy", "sad"), body.segments.map { it.emotion })
        assertEquals("One. Two! Three? Four. Five.", body.text)
        assertTrue(body.hasMore)
    }

    @Test fun numbersEndSentencesButDontStartThem() {
        assertEquals(listOf("It moved to 3.", "OK?", "1. Call Sam.", "2. Go."), ShortReply.sentences("It moved to 3. OK? 1. Call Sam. 2. Go.").toList())
    }

    @Test fun longSentencesStopEarlier() {
        val s = "word ".repeat(40).trim() + "."
        assertEquals(s, said("$s $s"))
        // nobody can listen to this either
        val endless = said("word ".repeat(400))
        assertTrue(endless.length <= ShortReply.MAX_CHARS + 1 && endless.endsWith("word…"), endless)
    }

    @Test fun addressesBecomeTheSitesName() {
        assertEquals("See example.com. Then (docs.x.io), ok?", said("See https://www.example.com/a/b?c=d. Then (https://docs.x.io/y), ok?"))
        assertFalse(Emotions.reply("See https://www.example.com/a/b?c=d.").short().hasMore)
    }

    @Test fun formattingAloneIsNotMore() {
        fun body(md: String, say: String) = MsgAgentBody(md, listOf(Segment(say)), summary = say)
        assertFalse(body("**Yes**, use `git pull`.", "Yes, use git pull.").hasMore)
        assertTrue(body("Yes.\n\n## Why\n- faster", "Yes.").hasMore)
        assertTrue(body("```\nls -la\n```", "Here it is").hasMore)
        assertFalse(body("", "Sent a picture").hasMore)
    }

    @Test fun hugeAnswersAreQuick() {
        val t0 = System.nanoTime()
        val b = Emotions.reply("A sentence of some words. ".repeat(4_000)).short()
        assertEquals(3, b.segments.size)
        assertTrue(b.hasMore)
        assertTrue((System.nanoTime() - t0) / 1e9 < 5)
    }
}
