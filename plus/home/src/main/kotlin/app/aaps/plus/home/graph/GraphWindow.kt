package app.aaps.plus.home.graph

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.aaps.core.data.time.T

enum class GraphRange(val hours: Int, futureMinutes: Long, val hourMarks: Int) {

    H3(3, 90, 1), H6(6, 180, 2), H12(12, 180, 3), H24(24, 180, 6);

    val past: Long = T.hours(hours.toLong()).msecs()
    val future: Long = T.mins(futureMinutes).msecs()
    val span: Long = past + future

    companion object {

        fun of(hours: Int): GraphRange = entries.firstOrNull { it.hours == hours } ?: H6
    }
}

/** The time the graph shows, for everything drawn on its time axis. It follows the present until the user drags back. */
@Stable
class GraphWindow(range: GraphRange) {

    var range by mutableStateOf(range)
        private set

    private var heldStart by mutableStateOf<Long?>(null)

    /** The moment the user reads out by holding the graph. */
    var inspected by mutableStateOf<Long?>(null)

    val live: Boolean get() = heldStart == null

    fun start(now: Long): Long = heldStart ?: (now - range.past)

    /** Moves the view [ms] later, or earlier when negative. Returns how far it went. */
    fun moveBy(ms: Long, now: Long): Long {
        val before = start(now)
        val present = now - range.past
        val after = (before + ms).coerceIn(minOf(now - GraphData.HISTORY_MS, present), present)
        heldStart = after.takeIf { it < present }
        return after - before
    }

    /** Keeps the middle of what the user looks at in the past. */
    fun show(newRange: GraphRange, now: Long) {
        val middle = start(now) + range.span / 2
        val wasLive = live
        range = newRange
        if (!wasLive) {
            heldStart = null
            moveBy(middle - newRange.span / 2 - start(now), now)
        }
    }

    fun toPresent() {
        heldStart = null
    }
}
