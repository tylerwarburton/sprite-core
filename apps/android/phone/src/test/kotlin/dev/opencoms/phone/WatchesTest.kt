package dev.opencoms.phone

import dev.opencoms.protocol.AboutBody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchesTest {
    private var list = listOf<SeenWatch>()
    private val asked = mutableListOf<String>()
    private var look: suspend () -> List<SeenWatch> = { list }
    private val is7 = WatchVersion.Is(AboutBody("0.1.130", 130))
    private val is8 = WatchVersion.Is(AboutBody("0.1.140", 140))

    private fun seen(id: String, nearby: Boolean = true, hasApp: Boolean = true) = SeenWatch(id, id, nearby, hasApp)
    private fun TestScope.watches() = Watches(backgroundScope, { look() }, { asked += it }, { currentTime })
    private fun Watches.links() = all.value?.associate { it.id to it.link }
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun aWatchFarAwayCountsOnlyOnceItAnswers() = runTest {
        val w = watches()
        list = listOf(seen("w7", nearby = false))
        w.open(); runCurrent()
        assertEquals(mapOf("w7" to WatchLink.CHECKING), w.links())
        w.onAnswer("w7", is7)
        assertEquals(mapOf("w7" to WatchLink.ONLINE), w.links())
        // still listed, but it no longer answers
        after(Watches.ASK_MS + Watches.ANSWER_MS + Watches.LOOK_MS)
        assertEquals(mapOf("w7" to WatchLink.SILENT), w.links())
        w.onAnswer("w7", is7)
        assertEquals(mapOf("w7" to WatchLink.ONLINE), w.links())
    }

    @Test fun walkingAwayIsNoticedWithTheAppOpen() = runTest {
        val w = watches()
        list = listOf(seen("w7"))
        w.open(); runCurrent(); w.onAnswer("w7", is7)
        assertEquals(mapOf("w7" to WatchLink.NEARBY), w.links())
        list = listOf(seen("w7", nearby = false)); after(Watches.LOOK_MS)
        assertEquals(mapOf("w7" to WatchLink.CHECKING), w.links())
        assertEquals(listOf("w7", "w7"), asked)
        list = emptyList(); after(Watches.LOOK_MS)
        assertEquals(mapOf("w7" to WatchLink.AWAY), w.links())
    }

    @Test fun nothingIsKeptOnceTheAppCloses() = runTest {
        val w = watches()
        list = listOf(seen("w7"))
        w.open(); runCurrent(); w.onAnswer("w7", is7)
        w.close()
        assertNull(w.links())
        // a look that was still running, and a late answer
        val slow = CompletableDeferred<List<SeenWatch>>()
        look = { slow.await() }
        w.open(); runCurrent(); w.close()
        slow.complete(list); runCurrent()
        w.onAnswer("w7", is7)
        assertNull(w.links())
    }

    /** Shown as not connected until it's back, also after the phone app was closed and opened again. */
    @Test fun aKnownWatchStaysWhileItIsAway() = runTest {
        var saved = emptyList<KnownWatch>()
        fun again() = Watches(backgroundScope, { look() }, { asked += it }, { currentTime }, saved, { saved = it })
        val first = again()
        list = listOf(seen("w8"))
        first.open(); runCurrent(); first.onAnswer("w8", is8)
        list = emptyList(); after(Watches.LOOK_MS)
        assertEquals(mapOf("w8" to WatchLink.AWAY), first.links())
        first.close(); assertNull(first.links())
        val w = again()
        w.open(); runCurrent()
        assertEquals(listOf(Watch("w8", "w8", WatchLink.AWAY, is8)), w.all.value)
        assertEquals("Not connected", watchLabel(w.all.value))
        assertEquals(PartStatus(PartState.UNKNOWN, "Version 0.1.140", "Not connected now"), watchStatus(w.all.value!!.single(), "0.1.150", 150))
        // listed again, but it doesn't answer: its version stays too
        list = listOf(seen("w8")); after(Watches.LOOK_MS)
        assertEquals(mapOf("w8" to WatchLink.CHECKING), w.links())
        after(Watches.ANSWER_MS)
        assertEquals(listOf(Watch("w8", "w8", WatchLink.SILENT, is8)), w.all.value)
        assertEquals(PartStatus(PartState.UNKNOWN, "Version 0.1.140", "Not answering now"), watchStatus(w.all.value!!.single(), "0.1.150", 150))
        w.onAnswer("w8", is8)
        assertEquals(mapOf("w8" to WatchLink.NEARBY), w.links())
        list = emptyList(); after(Watches.LOOK_MS)
        w.forget("w8")
        assertEquals(emptyMap<String, WatchLink>(), w.links()); assertEquals(emptyList<KnownWatch>(), saved)
    }

    @Test fun eachWatchKeepsItsOwnVersion() = runTest {
        val w = watches()
        list = listOf(seen("w7", nearby = false), seen("w8"), seen("new", hasApp = false))
        w.open(); runCurrent()
        assertEquals(listOf("w7", "w8"), asked)
        w.onAnswer("w7", is7); w.onAnswer("w8", is8)
        assertEquals(listOf("w8" to is8, "w7" to is7, "new" to WatchVersion.Asking), w.all.value!!.map { it.id to it.version })
        assertEquals(WatchLink.NO_APP, w.links()!!["new"])
        assertEquals("Connected nearby", watchLabel(w.all.value))
    }

    @Test fun oneSilentWatchDoesNotHideTheOther() = runTest {
        val w = watches()
        list = listOf(seen("w7"), seen("w8"))
        w.open(); runCurrent()
        w.onAnswer("w8", is8)
        after(Watches.ANSWER_MS)
        assertEquals(mapOf("w7" to WatchVersion.NoAnswer, "w8" to is8), w.all.value!!.associate { it.id to it.version })
    }

    /** Seen on a real phone: the watch had lost its link, and the phone still said it was connected. */
    @Test fun aListedWatchThatDoesNotAnswerIsNotConnected() = runTest {
        val w = watches()
        list = listOf(seen("w8"))
        w.open(); runCurrent()
        assertEquals(mapOf("w8" to WatchLink.CHECKING), w.links())
        after(Watches.ANSWER_MS)
        assertEquals("Not answering", watchLabel(w.all.value))
        // back, and later gone again without the list noticing
        after(Watches.ASK_MS); w.onAnswer("w8", is8)
        assertEquals(mapOf("w8" to WatchLink.NEARBY), w.links())
        after(Watches.ASK_MS + Watches.LOOK_MS + Watches.ANSWER_MS)
        assertEquals(mapOf("w8" to WatchLink.SILENT), w.links())
    }

    @Test fun aSingleWatchGoesByItsName() {
        assertEquals("Galaxy Watch7", watchName(Watch("w7", "Galaxy Watch7", WatchLink.NEARBY, is7)))
        assertEquals("Watch", watchName(null))
    }

    @Test fun asksAgainWhenTold() = runTest {
        val w = watches()
        list = listOf(seen("w7"))
        w.open(); runCurrent(); w.onAnswer("w7", is7)
        after(Watches.LOOK_MS * 2)
        assertEquals(1, asked.size) // not at every look
        w.askAgain(); after(Watches.LOOK_MS)
        assertEquals(2, asked.size)
        assertEquals(is7, w.all.value!!.single().version)
    }

    @Test fun unaskedMessagesGoToTheWatchAround() {
        assertEquals(listOf("w8"), Watches.audience(listOf(seen("w7", nearby = false), seen("w8"))))
        assertEquals(listOf("w7", "w8"), Watches.audience(listOf(seen("w7", nearby = false), seen("w8", nearby = false))))
        assertEquals(emptyList<String>(), Watches.audience(emptyList()))
    }
}
