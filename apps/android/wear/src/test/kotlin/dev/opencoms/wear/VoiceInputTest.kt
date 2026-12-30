package dev.opencoms.wear

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.util.concurrent.TimeUnit

/** The watch's own recognizer ends at every pause; the message must not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceInputTest {
    private val partials = mutableListOf<String>()
    private val finals = mutableListOf<String?>()
    private val problems = mutableListOf<String>()
    private val voice = VoiceInput(ApplicationProvider.getApplicationContext<Context>(), { partials += it }, { finals += it }, {}, onProblem = { problems += it })

    private fun words(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
    private fun recognizer() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun `a pause while holding doesn't send the message`() {
        voice.start(); idle()
        recognizer().triggerOnResults(words("remind me to call Sam")); idle()
        assertTrue(finals.isEmpty())
        recognizer().triggerOnPartialResults(words("and buy"))
        assertEquals("remind me to call Sam and buy", partials.last())
        voice.stop(); idle()
        recognizer().triggerOnResults(words("and buy milk")); idle()
        assertEquals(listOf<String?>("remind me to call Sam and buy milk"), finals)
    }

    @Test fun `silence at the end keeps what was said`() {
        voice.start(); idle()
        recognizer().triggerOnResults(words("what's next")); idle()
        voice.stop(); idle()
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH); idle()
        assertEquals(listOf<String?>("what's next"), finals)
    }

    @Test fun `a recognizer that never answers still sends the words heard`() {
        voice.start(); idle()
        recognizer().triggerOnPartialResults(words("hello there"))
        voice.stop()
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
        assertEquals(listOf<String?>("hello there"), finals)
    }

    @Test fun `says so when the watch's own recognizer only fails`() {
        voice.start(); idle()
        repeat(3) { recognizer().triggerOnError(SpeechRecognizer.ERROR_NETWORK); shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS) }
        voice.stop(); idle()
        assertEquals(1, problems.size)
        assertEquals(listOf<String?>(""), finals)
    }

    @Test fun `the pause length is an Int, or Google's recognizer ignores it`() {
        voice.start(); idle()
        val sent = recognizer().lastRecognizerIntent
        for (key in listOf(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS)) {
            assertEquals(5_000, sent.getIntExtra(key, 0))
        }
    }
}
