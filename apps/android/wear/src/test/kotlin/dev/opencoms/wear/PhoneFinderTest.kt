package dev.opencoms.wear

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneFinderTest {
    private var listed: String? = null
    private var nearby = listOf<String>()
    private var near = true
    private val asked = mutableListOf<String>()
    private val pinged = mutableListOf<String>()
    private val wifi = mutableListOf<Boolean>()

    /** Phones that are switched on and have OpenComs. */
    private var awake = setOf<String>()

    private fun TestScope.finder(): PhoneFinder {
        lateinit var f: PhoneFinder
        fun reach(node: String) { if (node in awake) f.onHeard(node) }
        f = PhoneFinder(
            backgroundScope, { listed?.let { PhoneFinder.Listed(it, near) } }, { nearby },
            { asked += it; reach(it) }, { pinged += it; reach(it) }, { wifi += it }, { currentTime },
        )
        return f
    }
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun aPhoneListedLateIsStillFound() = runTest {
        val f = finder()
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
        listed = "flip"; awake = setOf("flip"); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("flip", f.node())
        // its agents are asked for once, not at every look
        after(PhoneFinder.CALM_MS * 3)
        assertEquals(listOf("flip"), asked)
    }

    @Test fun aPhoneThatIsNeverListedCountsWhenItAnswers() = runTest {
        val f = finder()
        nearby = listOf("flip")
        f.open(); runCurrent()
        assertEquals(listOf("flip"), asked)
        f.onHeard("flip")
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("flip", f.node())
        // out of reach: nothing can be sent there, whatever it said before
        nearby = emptyList()
        assertNull(f.node())
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun aPhoneWithoutOpenComsStaysSilent() = runTest {
        val f = finder()
        nearby = listOf("other")
        f.open(); after(PhoneFinder.LOOK_MS * PhoneFinder.SILENT)
        assertEquals(PhoneLink.NONE, f.link.value)
        assertNull(f.node())
    }

    @Test fun aPhoneThatLeavesIsNoticed() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        listed = null; awake = emptySet()
        after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun aPhoneThatIsOffButStillListedIsNotConnected() = runTest {
        val f = finder()
        listed = "flip"
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        // Worth a try when there is something to send, but that proves nothing.
        assertEquals("flip", f.node())
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        after(PhoneFinder.LOOK_MS * PhoneFinder.SILENT)
        assertEquals(PhoneLink.NONE, f.link.value)
        assertEquals("flip", f.node())
        assertEquals(PhoneLink.NONE, f.link.value)
        // charged and switched on again
        awake = setOf("flip"); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
    }

    @Test fun aPhoneThatDiesWhileTheAppIsOpenIsNoticed() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(60_000)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        awake = emptySet()
        after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS * PhoneFinder.SILENT)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun aPhoneThatDiedWhileTheAppWasClosedIsNotGreenAtFirst() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent(); f.close()
        awake = emptySet(); after(60_000)
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
    }

    @Test fun sendingThatHangsDoesNotKeepItGreen() = runTest {
        lateinit var f: PhoneFinder
        val hang: suspend (String) -> Unit = { awaitCancellation() }
        f = PhoneFinder(
            backgroundScope, { PhoneFinder.Listed("flip", true) }, { listOf("flip") },
            { if (currentTime == 0L) f.onHeard(it) else hang(it) }, hang, now = { currentTime },
        )
        f.open(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS * PhoneFinder.SILENT)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun oneLostAnswerIsNotTheEnd() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent()
        awake = emptySet(); after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS)
        awake = setOf("flip"); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("only asked for its agents once", 1, asked.size)
    }

    @Test fun wifiIsOnOnlyWhileBluetoothIsGone() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent()
        assertEquals(emptyList<Boolean>(), wifi)
        listed = null; after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS)
        assertEquals(listOf(true), wifi)
        // the phone is there again, over the internet: that still needs Wi-Fi
        listed = "flip"; near = false; after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals(listOf(true), wifi)
        near = true; after(PhoneFinder.CALM_MS)
        assertEquals(listOf(true, false), wifi)
        near = false; after(PhoneFinder.CALM_MS); f.close(); after(60_000)
        assertEquals(listOf(true, false, true, false), wifi)
    }

    @Test fun closedMeansNoMoreLooking() = runTest {
        val f = finder()
        nearby = listOf("flip")
        f.open(); runCurrent(); f.close()
        after(60_000)
        assertEquals(1, asked.size)
    }
}
