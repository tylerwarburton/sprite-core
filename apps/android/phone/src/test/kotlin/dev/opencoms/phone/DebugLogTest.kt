package dev.opencoms.phone

import androidx.test.core.app.ApplicationProvider
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.UnknownHostException
import java.time.ZoneOffset
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DebugLogTest {
    private val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val debug = app.hub.debug

    @Before fun keys() = FakeKeyStore.install()

    @After fun off() {
        DebugLog.turn(app, false)
        DebugLog.clear()
    }

    private fun zipped(text: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()

    @Test fun keepsNothingUntilItIsOn() {
        Log.w("Test", "too early")
        assertTrue(DebugLog.isEmpty)
        debug.turn(true)
        Log.w("Test", "no answer", UnknownHostException("api.example.com"))
        val text = DebugLog.read()
        assertFalse("too early" in text)
        assertTrue(text, "OpenComsDebug: started" in text)
        // Android's own log leaves this one out.
        assertTrue(text, "UnknownHostException: api.example.com" in text)
        debug.turn(false)
        Log.w("Test", "too late")
        assertFalse("too late" in DebugLog.read())
        assertTrue("what is there can still be sent", debug.any.value)
    }

    @Test fun oneFileWithBothDevices() {
        freshFileProvider()
        debug.turn(true)
        Log.i("Test", "on the phone")
        debug.receive("node/1", zipped("1798485678000 I Voice: on the watch\n").inputStream())
        val got = debug.write(listOf("node/1" to "Galaxy Watch8", "n2" to "Old watch"), fresh = setOf("node/1"), ZoneOffset.UTC)
        val text = got.file.readText()
        assertTrue(text, Regex("Galaxy Watch8 +I Voice: on the watch").containsMatchIn(text))
        assertTrue(text, Regex("phone +I Test: on the phone").containsMatchIn(text))
        assertTrue(text, "Old watch: Old watch, not reached, no log" in text)
        assertEquals(listOf("Old watch"), got.missing)
        assertTrue(got.file.name.endsWith(".txt"))
        assertTrue(debug.toShare(got.file).hasExtra(android.content.Intent.EXTRA_STREAM))
    }

    @Test fun theSettingsGoAlongWithoutKeys() {
        freshFileProvider()
        val key = "sk-or-v1-0123456789abcdef0123456789abcdef"
        app.hub.connect(Connection("openrouter", key, "openrouter/qwen3-coder-30b-a3b-instruct-q4_K_M", "low"))
        try {
            debug.receive("n1", zipped("1798485678000 I Voice: here\n1798485679000 I OpenComsSettings: ! It is muted.\n1798485679000 I OpenComsSettings: volume 0%\n").inputStream())
            val text = debug.write(listOf("n1" to "My watch"), setOf("n1"), ZoneOffset.UTC).file.readText()
            assertTrue(text, "with a key on this phone, key saved: yes, model openrouter/qwen3-coder-30b-a3b-instruct-q4_K_M, thinking low" in text)
            assertFalse(text, key in text)
            assertTrue(text, "\nMy watch: It is muted.\n" in text)
            assertTrue(text, "\nSettings of My watch\nvolume 0%\n" in text)
            assertFalse("only the log below", "OpenComsSettings" in text)
            assertTrue(text, text.indexOf("Needs a look") < text.indexOf("Settings of the phone") && text.indexOf("Settings of My watch") < text.indexOf("Voice: here"))
        } finally {
            app.hub.disconnect("openrouter")
        }
    }

    @Test fun aKeyPastedAsTheModelStaysHere() {
        val key = "gibberish-that-is-a-key"
        app.hub.connect(Connection("openrouter", key, "model $key"))
        try {
            assertFalse(SetupReport.of(app, app.hub).lines().any { key in it })
        } finally {
            app.hub.disconnect("openrouter")
        }
    }

    @Test fun aTornCopyDoesNotReplaceTheLastGoodOne() {
        debug.receive("n1", zipped("1798485678000 I Voice: whole\n").inputStream())
        val torn = zipped("1798485679000 I Voice: torn, and long enough to be cut\n").let { it.copyOf(it.size / 2) }
        assertTrue(runCatching { debug.receive("n1", torn.inputStream()) }.exceptionOrNull() is EOFException)
        assertTrue("whole" in debug.write(listOf("n1" to "W"), emptySet(), ZoneOffset.UTC).file.readText())
    }
}
