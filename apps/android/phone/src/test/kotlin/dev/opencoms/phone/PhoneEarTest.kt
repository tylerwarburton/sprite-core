package dev.opencoms.phone

import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneEarTest {
    private var over = false
    private val words = mutableListOf<String>()
    private val loud = mutableListOf<Float>()

    private fun hear(): Deferred<String> {
        val ear = PhoneEar(ApplicationProvider.getApplicationContext())
        return CoroutineScope(SupervisorJob() + Dispatchers.Main).async { ear.hear({ over }, { words += it }, { loud += it }) }.also { pass() }
    }

    private fun pass(ms: Long = 100) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private val phone get() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun said(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    @Test fun `goes on after a pause, until the person is done`() {
        val all = hear()
        phone.triggerOnPartialResults(said("buy"))
        phone.triggerOnRmsChanged(4f)
        phone.triggerOnResults(said("buy milk")); pass()
        phone.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH); pass()
        phone.triggerOnPartialResults(said("and bread"))
        assertEquals("buy milk and bread", words.last())
        assertEquals(listOf(0.5f), loud)
        over = true; pass()
        assertTrue("the last words may still change", all.isActive)
        phone.triggerOnResults(said("and brown bread")); pass()
        assertEquals("buy milk and brown bread", all.getCompleted())
    }

    @Test fun `what was heard so far counts when the end never comes`() {
        val all = hear()
        phone.triggerOnPartialResults(said("hello"))
        over = true; pass(6_000)
        assertEquals("hello", all.getCompleted())
    }

    @Test fun `says why when it keeps failing`() {
        val all = hear()
        repeat(3) { phone.triggerOnError(SpeechRecognizer.ERROR_NETWORK); pass(500) }
        assertTrue(all.getCompletionExceptionOrNull().toString(), all.getCompletionExceptionOrNull() is EarProblem)
        assertTrue(all.getCompletionExceptionOrNull()!!.message!!.startsWith("No signal"))
    }
}
