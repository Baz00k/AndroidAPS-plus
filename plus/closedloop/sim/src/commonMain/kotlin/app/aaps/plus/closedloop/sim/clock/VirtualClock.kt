package app.aaps.plus.closedloop.sim.clock

import app.aaps.core.data.datetime.parseIsoToEpochMillisOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

class VirtualClock(
    startEpochMs: Long,
    val zoneId: String
) {

    val timeZone: TimeZone = TimeZone.of(zoneId)

    var nowMs: Long = startEpochMs
        private set

    fun advanceByMs(deltaMs: Long): Long {
        require(deltaMs >= 0L) { "deltaMs must be non-negative: $deltaMs" }
        nowMs += deltaMs
        return nowMs
    }

    fun advanceByMinutes(minutes: Int): Long = advanceByMs(minutes * MS_PER_MINUTE)

    fun setNowMs(epochMs: Long) {
        nowMs = epochMs
    }

    fun secondsFromMidnight(epochMs: Long = nowMs): Int {
        val local = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone)
        return local.hour * 3600 + local.minute * 60 + local.second
    }

    fun minuteOfHour(epochMs: Long = nowMs): Int =
        Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone).minute

    fun formatUtcIso(epochMs: Long = nowMs): String =
        Instant.fromEpochMilliseconds(epochMs).toString()

    companion object {

        const val MS_PER_MINUTE: Long = 60_000L
        const val MS_PER_FIVE_MINUTES: Long = 5 * MS_PER_MINUTE

        fun parseIsoUtcMs(iso: String): Long =
            parseIsoToEpochMillisOrNull(iso)
                ?: throw IllegalArgumentException("Invalid ISO-8601 timestamp: $iso")
    }
}
