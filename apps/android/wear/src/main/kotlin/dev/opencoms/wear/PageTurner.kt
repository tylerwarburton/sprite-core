package dev.opencoms.wear

import android.content.Context
import android.view.ViewConfiguration
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Turns the pages for the dial, the side buttons and drags along the edge.
 *
 * The pager's own animation starts over from standstill with every click, forgets clicks that come before it has
 * started, and jumps over pages that are far away. This is one movement for as long as clicks keep coming: a new
 * click only moves the goal, the speed stays, and every page on the way comes by.
 */
@Stable
internal class PageTurner(private val pager: PagerState, private val scope: CoroutineScope) {
    var pages: List<String> = emptyList()

    /** The page the movement started from, null when nothing turns. What isn't the page itself waits for the end. */
    var from by mutableStateOf<String?>(null)
        private set

    /** By name, because pages can come and go in front of it meanwhile. */
    private var goal: String? = null
    private var job: Job? = null

    /** Where it is going, or where it is. */
    val target: Int get() = pages.indexOf(goal).takeIf { it >= 0 } ?: pager.targetPage

    /** False when it is already there, or on its way there. */
    fun to(page: Int): Boolean {
        val next = page.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        if (next == target) return false
        goal = pages[next]
        if (from == null) from = pages.getOrNull(pager.currentPage)
        if (job?.isActive != true) job = scope.launch {
            // A finger on the page, or a jump to another one, ends this.
            try { turn() } finally {
                goal = null
                from = null
            }
        }
        return true
    }

    private suspend fun turn() {
        if (pager.layoutInfo.pageSize > 0) pager.scroll {
            var at = position()
            // pages per second
            var speed = 0f
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                val dt = if (last == 0L) FRAME else ((now - last) / 1e9f).coerceIn(0.001f, 2 * FRAME)
                last = now
                // The pager stops at whole pixels, so [at] is kept here, unless a page came or went.
                position().let { if (abs(it - at) > 0.05f) at = it }
                val to = target
                val off = at - to
                // A spring that never overshoots, worked out for exactly this frame.
                val pull = (speed + STIFF * off) * dt
                val left = exp(-STIFF * dt)
                val step = (to + (off + pull) * left - at).coerceIn(-MOST_PER_FRAME, MOST_PER_FRAME)
                speed = if (abs(step) < MOST_PER_FRAME) (speed - STIFF * pull) * left else step / dt
                val size = pager.layoutInfo.run { pageSize + pageSpacing }
                scrollBy(step * size)
                at += step
                if (abs(at - to) * size < 0.5f && target == to) break
            }
        }
        // Exactly on the page.
        pager.scrollToPage(target)
    }

    private fun position() = pager.currentPage + pager.currentPageOffsetFraction

    private companion object {
        const val FRAME = 1 / 60f
        /** Higher is quicker. One page takes about a third of a second. */
        const val STIFF = 24f
        /** No page goes by in fewer than three frames, or it would only flicker. */
        const val MOST_PER_FRAME = 0.3f
    }
}

/**
 * Pages to go for what the dial reports. A dial with clicks sends whole ones, several at once when it's turned fast.
 * A smooth crown sends small parts, which add up.
 */
internal class DialSteps(private val click: Float) {
    constructor(context: Context) : this(ViewConfiguration.get(context).scaledVerticalScrollFactor)

    private var sum = 0f

    fun add(pixels: Float): Int {
        if (click > SMOOTH_STEP && abs(pixels) > click * 0.9f) {
            sum = 0f
            return (pixels / click).roundToInt()
        }
        sum += pixels
        if (abs(sum) <= SMOOTH_STEP) return 0
        return (if (sum > 0) 1 else -1).also { sum = 0f }
    }

    private companion object { const val SMOOTH_STEP = 48f }
}
