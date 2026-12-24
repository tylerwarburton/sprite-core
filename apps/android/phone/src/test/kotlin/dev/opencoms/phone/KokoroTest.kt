package dev.opencoms.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** The download and the speaking, with a stand-in model that has Kokoro's inputs and output but hums a tone. */
class KokoroTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ready = CopyOnWriteArrayList<Boolean>()
    private val asked = CopyOnWriteArrayList<String>()

    private val model = File("src/test/resources/kokoro-stand-in.onnx").readBytes()
    /** Every row of the first voice is a little louder than the one before, so the test hears which row was used. */
    private val loud = voice { row -> 0.1f + row / 1000f }
    private val half = voice { 0.5f }
    private var sum = sha(model)
    private var cutAt: Int? = null

    private fun voice(level: (Int) -> Float) = ByteBuffer.allocate(510 * 256 * 4).order(ByteOrder.LITTLE_ENDIAN)
        .apply { for (r in 0 until 510) repeat(256) { putFloat(level(r)) } }.array()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                val range = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                asked += path + (range?.let { " from $it" } ?: "")
                val body = when (path) {
                    "/hub/voices/a.bin" -> loud
                    "/hub/voices/b.bin" -> half
                    // Like the real host: it knows the checksum, and another server has the bytes.
                    "/hub/onnx/model.onnx" -> return MockResponse().setResponseCode(302).setHeader("Location", "/files/model").setHeader("X-Linked-Etag", "\"$sum\"")
                    "/files/model" -> model
                    "/hub/onnx/model_quantized.onnx" -> model
                    else -> return MockResponse().setResponseCode(404)
                }
                val rest = body.copyOfRange(range ?: 0, body.size)
                val reply = MockResponse().setResponseCode(if (range != null) 206 else 200)
                val cut = cutAt.takeIf { path == "/files/model" }
                return if (cut == null) reply.setBody(Buffer().write(rest))
                else reply.setBody(Buffer().write(rest, 0, cut)).setHeader("Content-Length", rest.size).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END)
            }
        }
        server.start()
    }

    @After fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private val dir get() = File(folder.root, "kokoro")
    private var setups = listOf(Kokoro.Setup(Kokoro.MODEL, 2), Kokoro.Setup(Kokoro.MODEL, 4, shortWaits = true), Kokoro.Setup(Kokoro.SMALL, 2))

    private fun Kokoro.tuned() = runBlocking { withTimeout(20_000) { tuning.first { it?.running == false }!! } }

    private fun kokoro() = Kokoro(
        dir, scope, { File("src/main/assets/kokoro/us.txt").readBytes() }, OkHttpClient(), server.url("/hub").toString(), listOf("a", "b"), setups, { ready += it },
    )

    private fun Kokoro.settled() = runBlocking { withTimeout(10_000) { state.first { it !is Kokoro.State.Downloading } } }

    @Test fun `downloads everything once, and is there after a restart`() {
        val k = kokoro()
        assertEquals(Kokoro.State.Missing, k.state.value)
        k.get()
        assertEquals(Kokoro.State.Ready, k.settled())
        assertEquals(listOf("/hub/voices/a.bin", "/hub/voices/b.bin", "/hub/onnx/model.onnx", "/files/model"), asked.toList())
        k.tuned()
        assertEquals(setOf("a.bin", "b.bin", "model.onnx", "speeds.txt"), dir.list()!!.toSet())
        assertEquals(Kokoro.State.Ready, kokoro().state.value)
    }

    @Test fun `tries every setup once and remembers the fastest`() {
        val k = kokoro().also { it.get(); it.settled() }
        val t = k.tuned()
        // The full model is quick here, so the small one isn't even downloaded.
        assertEquals(setups.take(2), t.results.map { it.first })
        assertFalse(asked.any { "quantized" in it })
        assertEquals(t.best!!.first, kokoro().tuning.value!!.best!!.first)
        runBlocking { k.speak("b", "Hello there.") {} }
        k.tune()
        assertFalse(k.tuning.value!!.running)
        k.tune(again = true)
        assertTrue(k.tuning.value!!.running)
        k.tuned()
    }

    @Test fun `the small model is tried when there is nothing faster`() {
        setups = listOf(Kokoro.Setup(Kokoro.SMALL, 2))
        val k = kokoro().also { it.get(); it.settled() }
        assertEquals(setups, k.tuned().results.map { it.first })
        runBlocking { k.speak("b", "Hello there.") {} }
    }

    @Test fun `counts the fast cores`() {
        val root = folder.newFolder("cpu")
        val n = Runtime.getRuntime().availableProcessors()
        for (i in 0 until n) File(root, "cpu$i/cpufreq").apply { mkdirs() }.resolve("cpuinfo_max_freq").writeText(if (i == 0) "2016000\n" else "2803200\n")
        assertEquals(if (n > 1) n - 1 else 4, Kokoro.fastCores(root))
        assertEquals(4, Kokoro.fastCores(File(root, "nothing")))
    }

    @Test fun `a broken download goes on where it stopped`() {
        cutAt = 200
        val k = kokoro()
        k.get()
        assertTrue(k.settled() is Kokoro.State.Failed)
        assertEquals(200L, File(dir, "model.onnx.part").length())
        cutAt = null
        k.get()
        assertEquals(Kokoro.State.Ready, k.settled())
        assertEquals("/files/model from 200", asked.last())
        assertTrue(File(dir, "model.onnx").readBytes().contentEquals(model))
    }

    @Test fun `a file that isn't the published one is thrown away`() {
        sum = "0".repeat(64)
        val k = kokoro()
        k.get()
        assertTrue(k.settled() is Kokoro.State.Failed)
        assertFalse(File(dir, "model.onnx").exists())
        assertFalse(File(dir, "model.onnx.part").exists())
    }

    @Test fun `speaks in pieces with the voice that was picked`() = runBlocking {
        val k = kokoro().also { it.get(); it.settled() }
        val heard = mutableListOf<ByteArray>()
        k.speak("b", "Your meeting moved to three. Alex asked you to bring the new drawings, and the client wants to see the second floor again.") { heard += it }
        assertTrue(heard.size >= 2)
        assertEquals(0.5f, peak(heard[0]), 0.01f)
        // The style row goes by the number of sounds in the piece.
        val one = mutableListOf<ByteArray>()
        k.speak("a", "Hello there.") { one += it }
        val sounds = KokoroText.ids(KokoroText(SoundList(File("src/main/assets/kokoro/us.txt").readBytes())).pieces("Hello there.").single()).size
        assertEquals(0.1f + sounds / 1000f, peak(one.single()), 0.001f)
        assertTrue(k.pace.value!!.ratio < 1f)
    }

    private fun peak(pcm: ByteArray): Float =
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().let { b -> (0 until b.limit()).maxOf { b.get(it).toInt() } / 32767f }

    @Test fun `refuses what it can't do, so another voice takes over`() {
        val k = kokoro()
        refused { k.speak("a", "Hello") {} }
        k.get(); k.settled()
        refused { k.speak("a", "Привет, как дела?") {} }
    }

    private fun refused(f: suspend () -> Unit) {
        try { runBlocking { f() } } catch (_: IOException) { return }
        fail("it should have refused")
    }

    @Test fun `removing frees the space`() {
        val k = kokoro().also { it.get(); it.settled() }
        runBlocking { k.speak("a", "Hello there.") {} }
        // Also while it's still trying setups.
        k.tune(again = true)
        k.remove()
        runBlocking { withTimeout(5_000) { k.state.first { it == Kokoro.State.Missing } } }
        assertFalse(dir.exists())
        for (i in 1..50) { if (ready.size == 2) break; Thread.sleep(50) }
        assertEquals(listOf(true, false), ready.toList())
    }

    @Test fun `the silence around a piece is cut`() {
        val sound = FloatArray(48_000).also { for (i in 20_000 until 30_000) it[i] = 0.5f }
        assertEquals((20_000 - 1_200 until 29_999 + 4_800).count() * 2, Kokoro.pcm(FloatBuffer.wrap(sound)).size)
        assertEquals(0, Kokoro.pcm(FloatBuffer.wrap(FloatArray(100))).size)
    }
}
