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
    private val wifi = mutableListOf<Boolean>()

    /** Phones that are switched on and have OpenComs. */
    private var awake = setOf<String>()

    private fun TestScope.finder(): PhoneFinder {
        lateinit var f: PhoneFinder
        fun reach(node: String) { if (node in awake) f.onHeard(node) }
        f = PhoneFinder(
            backgroundScope, { listed?.let { PhoneFinder.Listed(it, near) } }, { nearby },
            { asked += it; reach(it) }, { wifi += it }, { currentTime },
        )
        return f
    }
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    private val untilNone = PhoneFinder.LOOK_MS * PhoneFinder.TRIES

    @Test fun onceItAnswersNothingMoreIsAsked() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("flip", f.node())
        after(10 * 60_000)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals(listOf("flip"), asked)
    }

    @Test fun aTapChecksAtOnce() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(60_000)
        awake = emptySet()
        f.check()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        after(untilNone)
        assertEquals(PhoneLink.NONE, f.link.value)
        awake = setOf("flip")
        f.check(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
    }

    @Test fun openingTheSettingsAsksOnlyWhenItIsAWhileAgo() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(5_000)
        f.refresh(); runCurrent()
        assertEquals(1, asked.size)
        after(60_000); awake = emptySet()
        f.refresh(); runCurrent()
        assertEquals(2, asked.size)
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
    }

    @Test fun aPhoneThatIsOffButStillListedIsNotConnected() = runTest {
        val f = finder()
        listed = "flip"
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        // Worth a try when there is something to send, but that proves nothing.
        assertEquals("flip", f.node())
        after(untilNone)
        assertEquals(PhoneLink.NONE, f.link.value)
        assertEquals("flip", f.node())
        assertEquals(PhoneLink.NONE, f.link.value)
        // Now and then it looks again, for a moment.
        after(PhoneFinder.PAUSE_MS)
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
        // charged and switched on again
        awake = setOf("flip"); after(PhoneFinder.PAUSE_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
    }

    @Test fun aPhoneListedLateIsStillFound() = runTest {
        val f = finder()
        f.open(); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
        listed = "flip"; awake = setOf("flip")
        f.onChange(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
    }

    @Test fun aPhoneThatIsNeverListedCountsWhenItAnswers() = runTest {
        val f = finder()
        nearby = listOf("flip"); awake = setOf("flip")
        f.open(); runCurrent()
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
        f.open(); after(untilNone)
        assertEquals(PhoneLink.NONE, f.link.value)
        assertNull(f.node())
    }

    @Test fun whenWearOsSeesAPhoneGoItIsAskedWithoutFlicker() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(60_000)
        awake = emptySet(); listed = null
        f.onChange(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun aMessageWithoutAnAnswerMeansItIsGone() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(60_000)
        awake = emptySet()
        f.onSilence()
        assertEquals(PhoneLink.NONE, f.link.value)
        awake = setOf("flip"); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
    }

    @Test fun aPhoneThatDiedWhileTheAppWasClosedIsNotGreenAtFirst() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); runCurrent(); f.close()
        awake = emptySet(); after(60_000)
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
    }

    @Test fun sendingThatHangsDoesNotKeepItLooking() = runTest {
        val f = PhoneFinder(backgroundScope, { PhoneFinder.Listed("flip", true) }, { listOf("flip") }, { awaitCancellation() }, now = { currentTime })
        f.open(); after(untilNone)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun reachTellsWhetherItAnswersWithTheAppClosed() = runTest {
        val f = finder()
        assertEquals(false, f.reach())
        listed = "flip"
        assertEquals(false, f.reach())
        awake = setOf("flip")
        assertEquals(true, f.reach())
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        // It spoke a moment ago.
        val before = asked.size
        assertEquals(true, f.reach())
        assertEquals(before, asked.size)
    }

    @Test fun oneLostAnswerIsNotTheEnd() = runTest {
        val f = finder()
        listed = "flip"
        f.open(); runCurrent()
        awake = setOf("flip"); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals(2, asked.size)
    }

    @Test fun wifiIsOnOnlyWhileBluetoothIsGone() = runTest {
        val f = finder()
        listed = "flip"; awake = setOf("flip")
        f.open(); after(60_000)
        assertEquals(emptyList<Boolean>(), wifi)
        listed = null; f.onChange(); after(PhoneFinder.LOOK_MS + PhoneFinder.PAUSE_MS)
        assertEquals(listOf(true), wifi)
        // the phone is there again, over the internet: that still needs Wi-Fi
        listed = "flip"; near = false; f.onChange(); after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals(listOf(true), wifi)
        near = true; f.onChange(); after(PhoneFinder.LOOK_MS)
        assertEquals(listOf(true, false), wifi)
        near = false; f.onChange(); runCurrent(); f.close(); after(60_000)
        assertEquals(listOf(true, false, true, false), wifi)
    }

    @Test fun closedMeansNoMoreLooking() = runTest {
        val f = finder()
        nearby = listOf("flip")
        f.open(); runCurrent(); f.close()
        f.check(); f.onChange(); f.refresh()
        after(60_000)
        assertEquals(1, asked.size)
    }
}
