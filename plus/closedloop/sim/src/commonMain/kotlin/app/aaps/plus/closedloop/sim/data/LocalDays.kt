package app.aaps.plus.closedloop.sim.data

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class TimeSpan(
    val label: String,
    val startMs: Long,
    val endMs: Long
)

object LocalDays {

    /** Calendar days in [zoneId], 23 or 25 hours long across a clock change; the first and last may be cut by the window. */
    fun split(startMs: Long, endMs: Long, zoneId: String, daysPerSpan: Int = 1): List<TimeSpan> {
        require(daysPerSpan > 0) { "A span needs at least one day, not $daysPerSpan" }
        if (startMs >= endMs) return emptyList()
        val zone = TimeZone.of(zoneId)
        var date = Instant.fromEpochMilliseconds(startMs).toLocalDateTime(zone).date
        val spans = mutableListOf<TimeSpan>()
        while (true) {
            val from = date.atStartOfDayIn(zone).toEpochMilliseconds()
            if (from >= endMs) return spans
            val nextDate = date.plus(DatePeriod(days = daysPerSpan))
            val to = nextDate.atStartOfDayIn(zone).toEpochMilliseconds()
            val label = if (daysPerSpan == 1) "$date" else "$date +${daysPerSpan}d"
            spans += TimeSpan(label, maxOf(from, startMs), minOf(to, endMs))
            date = nextDate
        }
    }
}
