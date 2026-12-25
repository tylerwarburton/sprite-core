package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechServicesTest {
    private fun hear(d: SttDialect, vararg messages: String) =
        Transcript().also { t -> messages.forEach { d.onMessage(Protocol.json.parseToJsonElement(it).jsonObject, t) } }

    @Test fun `an AI with its own speech service uses it`() {
        val ready = setOf("grok", "gemini", "chatgpt")
        for (id in ready) assertEquals(id, VoicePlan.serviceFor(id, ready, elevenOn = false)?.id)
    }

    @Test fun `Claude borrows a linked account's voice, and not that AI's own one`() {
        for (s in listOf(GrokSpeech, GeminiSpeech, OpenAiSpeech)) {
            assertEquals(s, VoicePlan.serviceFor("claude", setOf(s.id), elevenOn = false))
            assertTrue(s.defaultVoice("claude") != s.defaultVoice(s.id))
        }
    }

    @Test fun `ElevenLabs is used only when turned on and linked`() {
        val ready = setOf("grok", "elevenlabs")
        assertEquals(GrokSpeech, VoicePlan.serviceFor("claude", ready, elevenOn = false))
        assertEquals(ElevenSpeech, VoicePlan.serviceFor("grok", ready, elevenOn = true))
        assertEquals(GrokSpeech, VoicePlan.serviceFor("grok", setOf("grok"), elevenOn = true))
        assertNull(VoicePlan.serviceFor("claude", setOf("elevenlabs"), elevenOn = false))
        assertNull(VoicePlan.serviceFor("claude", emptySet(), elevenOn = false))
    }

    @Test fun `one AI can use its own voice while ElevenLabs does the rest`() {
        val ready = setOf("grok", "gemini", "elevenlabs")
        assertEquals(GrokSpeech, VoicePlan.serviceFor("grok", ready, elevenOn = true, choice = "grok"))
        assertEquals(GeminiSpeech, VoicePlan.serviceFor("claude", ready, elevenOn = false, choice = "gemini"))
        // Unlinked since: back to the usual one.
        assertEquals(ElevenSpeech, VoicePlan.serviceFor("grok", ready - "grok", elevenOn = true, choice = "grok"))
        assertEquals(listOf(GrokSpeech, GeminiSpeech), VoicePlan.options(ready, elevenOn = false))
    }

    @Test fun `Kokoro speaks when nothing better is linked, and never listens`() {
        assertEquals(KokoroSpeech, VoicePlan.serviceFor("claude", setOf("kokoro"), elevenOn = false))
        assertNull(VoicePlan.listenerFor("claude", setOf("kokoro"), elevenOn = false))
        val ready = setOf("grok", "elevenlabs", "kokoro")
        assertEquals(GrokSpeech, VoicePlan.serviceFor("claude", ready, elevenOn = false))
        assertEquals(ElevenSpeech, VoicePlan.serviceFor("claude", ready, elevenOn = true))
        // Picked for one AI: the usual service still does the listening.
        assertEquals(KokoroSpeech, VoicePlan.serviceFor("claude", ready, elevenOn = true, choice = "kokoro"))
        assertEquals(ElevenSpeech, VoicePlan.listenerFor("claude", ready, elevenOn = true, choice = "kokoro"))
    }

    @Test fun `speech to text has its own choice`() {
        val ready = setOf("grok", "elevenlabs", "kokoro")
        // Picked for all listening, whoever speaks.
        assertEquals(GrokSpeech, VoicePlan.listenerFor("claude", ready, elevenOn = true, listener = "grok"))
        assertEquals(ElevenSpeech, VoicePlan.listenerFor("claude", ready, elevenOn = false, listener = "elevenlabs"))
        // Unlinked since: back to the usual one.
        assertEquals(ElevenSpeech, VoicePlan.listenerFor("claude", ready - "grok", elevenOn = true, listener = "grok"))
        // Switched off for speaking, ElevenLabs still listens when nothing else can, but only with a key on this phone.
        assertEquals(ElevenSpeech, VoicePlan.listenerFor("claude", ready - "grok", elevenOn = false, elevenKey = true))
        assertNull(VoicePlan.listenerFor("claude", ready - "grok", elevenOn = false))
        assertEquals(listOf(GrokSpeech, ElevenSpeech), VoicePlan.listeners(ready))
    }

    @Test fun `who has a voice of their own`() {
        assertEquals(listOf("chatgpt", "gemini", "grok"), Vendors.all.map { it.id }.filter { VoicePlan.ownService(it) != null })
        assertNull(VoicePlan.ownService("elevenlabs"))
    }

    @Test fun `every default voice exists`() {
        for (s in listOf(GrokSpeech, GeminiSpeech, OpenAiSpeech, KokoroSpeech)) for (ai in Vendors.all.map { it.id } + "something-new") {
            assertTrue(s.voices.any { it.id == s.defaultVoice(ai) })
        }
    }

    @Test fun `each AI sounds different with the free voice`() {
        val voices = Vendors.all.map { KokoroSpeech.defaultVoice(it.id) }
        assertEquals(minOf(voices.size, KokoroSpeech.voices.size), voices.distinct().size)
    }

    @Test fun `Grok corrections replace earlier words`() {
        val t = hear(
            GrokSpeech.listen(),
            """{"type":"transcript.partial","text":"what is","is_final":false,"start":0.0}""",
            """{"type":"transcript.partial","text":"What's on","is_final":true,"speech_final":false,"start":0.0}""",
            """{"type":"transcript.partial","text":"my list","is_final":false,"start":1.2}""",
        )
        assertEquals("What's on my list", t.text)
        GrokSpeech.listen().onMessage(Protocol.json.parseToJsonElement("""{"type":"transcript.done","text":"What's on my list today?"}""").jsonObject, t)
        assertEquals("What's on my list today?", t.text)
        assertTrue(t.done)
    }

    @Test fun `Gemini, OpenAI and ElevenLabs transcripts`() {
        assertEquals("Hello there you", hear(
            GeminiSpeech.listen(),
            """{"serverContent":{"inputTranscription":{"text":"Hello there"}}}""",
            """{"serverContent":{"interimInputTranscription":{"text":"you"}}}""",
        ).text)
        assertEquals("Hello.", hear(
            OpenAiSpeech.listen(),
            """{"type":"conversation.item.input_audio_transcription.delta","delta":"Hel"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","delta":"lo"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","transcript":"Hello."}""",
        ).text)
        assertEquals("Hello world", hear(
            ElevenSpeech.listen(),
            """{"message_type":"partial_transcript","text":"hello wor"}""",
            """{"message_type":"committed_transcript","text":"Hello world"}""",
        ).text)
        assertEquals("quota", hear(ElevenSpeech.listen(), """{"message_type":"quota_exceeded","error":"quota"}""").error)
    }

    @Test fun `Gemini audio events`() {
        assertArrayEquals(byteArrayOf(1, 2), GeminiSpeech.audioIn("""data: {"event_type":"step.delta","delta":{"type":"audio","data":"AQI="}}"""))
        assertNull(GeminiSpeech.audioIn("""data: {"event_type":"interaction.completed"}"""))
        assertNull(GeminiSpeech.audioIn("event: step.delta"))
        assertNull(GeminiSpeech.audioIn("data: [DONE]"))
    }

    @Test fun `the ElevenLabs key goes in a header, never in the address`() {
        val listen = ElevenSpeech.listen().request("sk_1")
        assertEquals("sk_1", listen.header("xi-api-key"))
        assertFalse("sk_1" in listen.url.toString())
    }

    @Test fun `ElevenLabs is told the language that will be spoken`() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("de", ElevenSpeech.listen().request("k").url.queryParameter("language_code"))
            // The voice test always speaks English.
            assertEquals("en", ElevenSpeech.listen("en").request("k").url.queryParameter("language_code"))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test fun `ElevenLabs voices and key problems`() {
        val v = ElevenSpeech.parseVoices("""{"voices":[{"voice_id":"a1","name":"Darian - Laid-back"},{"voice_id":"b2","name":"Talia","labels":{"accent":"american"}}]}""")
        assertEquals(listOf(VoiceOption("a1", "Darian", "Laid-back"), VoiceOption("b2", "Talia", "american")), v)
        assertTrue(ElevenSpeech.defaultVoice("claude", v) != ElevenSpeech.defaultVoice("chatgpt", v))
        assertTrue(ElevenSpeech.problem(401, """{"detail":{"status":"missing_permissions","message":"x"}}""").contains("access"))
        assertEquals(
            "This key needs access to Speech to Text.",
            ElevenSpeech.problem(401, """{"detail":{"status":"missing_permissions","message":"The API key you used is missing the permission speech_to_text to execute this operation."}}"""),
        )
    }

    @Test fun `resampling keeps length and level`() {
        val pcm = ByteArray(3_200) { if (it % 2 == 0) 0x10 else 0x00 }
        val out = resample(pcm, 16_000, 24_000)
        assertEquals(4_800, out.size)
        assertTrue((out.indices step 2).all { out[it] == 0x10.toByte() && out[it + 1] == 0.toByte() })
        assertArrayEquals(pcm, resample(pcm, 16_000, 16_000))
    }
}
