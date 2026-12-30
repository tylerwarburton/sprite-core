package dev.opencoms.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

/** What the wave looks like while somebody talks. */
internal val SPOKEN = List(Dictation.BARS) { i -> ((sin(i * 0.9) * sin(i * 0.23) + 1) / 2 * (0.35 + 0.6 * sin(i * PI / 11).let { it * it })).toFloat() }

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictationTest {
    /** What the speech service writes down, or null for no signal. */
    private var service: () -> String? = { "hello there" }
    private var works = true
    private val one = Dispatchers.Default.limitedParallelism(1)
    private val dictation = Dictation(
        CoroutineScope(one),
        open = { _, onWords ->
            SpeechPress(open = { part, end, fail ->
                object : Listening {
                    override fun audio(pcm: ByteArray) = part("hello")
                    override fun finish() = service().let { if (it == null) fail("no connection") else end(it) }
                    override fun cancel() {}
                }
            }, onPartial = onWords, timeoutMs = 1_000)
        },
        mic = { over, sound ->
            if (works) sound(ByteArray(3_200))
            while (works && !over()) delay(2)
            works
        },
        patienceMs = 100,
    )
    private val sent = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun test(f: suspend () -> Unit) = runBlocking { withTimeout(15_000) { f() } }
    private suspend fun on(f: Dictation.() -> Unit) = withContext(one) { dictation.f() }
    private suspend fun until(f: () -> Boolean) { while (!f()) delay(5) }
    private suspend fun talk(onPage: Boolean = false) {
        on { start("claude", onPage) }
        until { dictation.now.value?.words == "hello" }
    }

    @Test fun `stop puts the words in the field`() = test {
        talk(); on { stop() }
        until { dictation.written.value != null }
        assertEquals("hello there", dictation.written.value)
        assertEquals(null, dictation.now.value)
        assertEquals(null, dictation.note.value)
    }

    @Test fun `send hands them over, and the next one can start right away`() = test {
        talk(); on { send { sent += it }; start("claude") }
        assertTrue(dictation.listening)
        until { sent.isNotEmpty() }
        assertEquals(listOf("hello there"), sent.toList())
        assertEquals(null, dictation.written.value)
    }

    @Test fun `send after stop still sends`() = test {
        service = { Thread.sleep(60); "hello there" }
        talk(); on { stop(); send { sent += it } }
        until { sent.isNotEmpty() }
        assertEquals(null, dictation.written.value)
    }

    @Test fun `without a signal it is kept and sent later, and the others after it`() = test {
        service = { null }
        repeat(2) { n ->
            talk(); on { send { sent += "$n $it" } }
            until { dictation.note.value?.fix == Dictation.Fix.SEND_AGAIN }
        }
        service = { "hello there" }
        on { again() }
        until { sent.size == 2 }
        assertEquals(listOf("0 hello there", "1 hello there"), sent.toList())
        until { dictation.note.value == null }
    }

    @Test fun `silence sends nothing and gives back what was typed`() = test {
        service = { " " }
        talk(); on { send(nothing = { write("typed before") }) { sent += it } }
        until { dictation.written.value != null }
        assertEquals("typed before", dictation.written.value)
        assertEquals("I didn't catch that", dictation.note.value?.text)
        assertTrue(sent.isEmpty())
    }

    @Test fun `slow words free the field and come later`() = test {
        service = { Thread.sleep(400); "hello there" }
        talk(); on { stop() }
        until { dictation.now.value == null }
        assertEquals("Writing it down…", dictation.note.value?.text)
        until { dictation.written.value == "hello there" }
    }

    @Test fun `only the widgets' page throws its recording away`() = test {
        talk(); on { drop() }
        assertTrue(dictation.listening)
        on { stop() }; until { dictation.written.value != null }
        on { taken() }
        talk(onPage = true); on { drop() }
        delay(100)
        assertEquals(null, dictation.now.value)
        assertEquals(null, dictation.written.value)
    }

    @Test fun `says so when the microphone is taken`() = test {
        works = false
        on { start("claude") }
        until { dictation.note.value != null }
        assertTrue(dictation.note.value!!.text.startsWith("The microphone is busy"))
        assertEquals(null, dictation.now.value)
    }

    /** Without a speech service, with the phone's own recognition doing what [heard] says. */
    private fun alone(works: Boolean = true, heard: suspend (over: () -> Boolean) -> String) = Dictation(
        CoroutineScope(one), open = { _, _ -> null },
        mic = { _, _ -> error("the phone's own recognition opens the microphone itself") },
        ear = object : Ear {
            override val available = works
            override suspend fun hear(over: () -> Boolean, onWords: (String) -> Unit, onLoud: (Float) -> Unit): String {
                onWords("hello"); onLoud(0.5f)
                return heard(over)
            }
        },
    )

    @Test fun `without a speech service the phone listens by itself`() = test {
        val d = alone { over -> while (!over()) delay(2); "hello there" }
        withContext(one) { d.start("claude") }
        until { d.now.value?.words == "hello" && d.loud.value == listOf(0.5f) }
        withContext(one) { d.stop() }
        until { d.written.value == "hello there" }
        assertEquals(null, d.note.value)
        withContext(one) { d.taken(); d.start("claude"); d.send { sent += it } }
        until { sent.toList() == listOf("hello there") }
    }

    @Test fun `says what went wrong with the phone's own recognition, or that there is none`() = test {
        val broken = alone { throw EarProblem("No signal.") }
        withContext(one) { broken.start("claude") }
        until { broken.note.value != null }
        assertEquals(Dictation.Note("No signal."), broken.note.value)
        val none = alone(works = false) { "never" }
        withContext(one) { none.start("claude") }
        until { none.note.value != null }
        assertEquals(Dictation.Fix.LINK, none.note.value?.fix)
    }

    @Test fun `with a speech service the phone's own recognition isn't used`() = test {
        val d = Dictation(
            CoroutineScope(one), open = dictation.open, mic = dictation.mic,
            ear = object : Ear {
                override val available: Boolean get() = error("asked although a service is linked")
                override suspend fun hear(over: () -> Boolean, onWords: (String) -> Unit, onLoud: (Float) -> Unit) = ""
            },
        )
        withContext(one) { d.start("claude") }
        delay(50)
        withContext(one) { d.stop() }
        until { d.written.value == "hello there" }
    }

    @Test fun `silence is flat and a voice isn't`() {
        assertEquals(0f, Dictation.loudness(ByteArray(3_200)))
        val voice = ByteArray(3_200) { i -> if (i % 2 == 1) (if (i / 2 % 40 < 20) 20 else -20).toByte() else 0 }
        assertTrue(Dictation.loudness(voice) > 0.7f)
    }
}
