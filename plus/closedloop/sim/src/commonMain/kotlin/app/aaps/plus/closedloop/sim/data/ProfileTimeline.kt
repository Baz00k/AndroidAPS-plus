package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.core.objects.extensions.blockValueBySeconds
import app.aaps.core.objects.extensions.highTargetBlockValueBySeconds
import app.aaps.core.objects.extensions.lowTargetBlockValueBySeconds
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A day schedule. [percentage] and [timeshiftHours] are still to be applied, as in a requested profile switch. */
data class ProfileSchedule(
    val name: String,
    val basalBlocks: List<Block>,
    val isfBlocks: List<Block>,
    val icBlocks: List<Block>,
    val targetBlocks: List<TargetBlock>,
    val glucoseUnit: GlucoseUnit,
    val iCfg: ICfg,
    val percentage: Int = 100,
    val timeshiftHours: Int = 0
) {

    val isUsable: Boolean
        get() = percentage > 0 && targetBlocks.isNotEmpty() &&
            basalBlocks.isNotEmpty() && basalBlocks.all { it.amount.isFinite() && it.amount >= 0.0 } &&
            isfBlocks.isNotEmpty() && isfBlocks.all { it.amount.isFinite() && it.amount > 0.0 } &&
            icBlocks.isNotEmpty() && icBlocks.all { it.amount.isFinite() && it.amount > 0.0 } &&
            targetBlocks.all { it.lowTarget.isFinite() && it.highTarget.isFinite() && it.lowTarget > 0.0 }

    fun basalUph(seconds: Int): Double = basalBlocks.blockValueBySeconds(seconds, percentage / 100.0, timeshiftHours)
    fun isfMgdl(seconds: Int): Double = toMgdl(isfBlocks.blockValueBySeconds(seconds, 100.0 / percentage, timeshiftHours))
    fun carbRatio(seconds: Int): Double = icBlocks.blockValueBySeconds(seconds, 100.0 / percentage, timeshiftHours)
    fun targetLowMgdl(seconds: Int): Double = toMgdl(targetBlocks.lowTargetBlockValueBySeconds(seconds, timeshiftHours))
    fun targetHighMgdl(seconds: Int): Double = toMgdl(targetBlocks.highTargetBlockValueBySeconds(seconds, timeshiftHours))

    /** The steps of the day, in the schedule's own hours when nothing is shifted and hourly otherwise. */
    fun basalSteps(): List<Pair<Int, Double>> {
        if (timeshiftHours != 0) return (0..23).map { it * 3600 to basalUph(it * 3600) }
        var start = 0L
        return basalBlocks.map { block -> ((start / 1000).toInt() to basalUph((start / 1000).toInt())).also { start += block.duration } }
    }

    private fun toMgdl(value: Double): Double =
        if (glucoseUnit == GlucoseUnit.MGDL) value else value * Constants.MMOLL_TO_MGDL
}

/** [endMs] counts only for derived profiles; a stored one runs until the next. */
data class DatedProfile(
    val startMs: Long,
    val schedule: ProfileSchedule,
    val endMs: Long = Long.MAX_VALUE
)

enum class ProfileOrigin { EFFECTIVE, REQUESTED, DERIVED, STATIC }

data class ActiveProfile(
    val origin: ProfileOrigin,
    val schedule: ProfileSchedule
)

/**
 * Which profile ran when: the pump-confirmed one, else the requested one, else one derived from earlier delivery, else
 * the export's static document.
 */
class ProfileTimeline(dataset: HistoricalDataset) {

    private val zone = TimeZone.of(dataset.zoneId)

    private val effective = dataset.effectiveProfiles.filter { it.isValid }.map {
        DatedProfile(
            it.timestamp,
            ProfileSchedule(it.originalCustomizedName, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg)
        )
    }.filter { it.schedule.isUsable }

    private val requested = dataset.profileSwitches.filter { it.isValid && it.percentage > 0 }.map {
        it to ProfileSchedule(
            it.profileName, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg, it.percentage,
            (it.timeshift / MS_PER_HOUR).toInt()
        )
    }.filter { it.second.isUsable }

    private val derived = dataset.derivedProfiles.filter { it.schedule.isUsable }

    private val static = dataset.staticProfiles.filter { it.schedule.isUsable }

    val firstEffectiveMs: Long? = effective.firstOrNull()?.startMs
    val firstStaticMs: Long? = static.firstOrNull()?.startMs

    private val minutesWithChange: Set<Long> =
        (effective.map { it.startMs } + requested.flatMap { (switch, _) -> listOf(switch.timestamp, switch.end) } + (derived + static).map { it.startMs } + derived.map { it.endMs })
            .filter { it % MS_PER_MINUTE != 0L }.map { it / MS_PER_MINUTE }.toSet()

    /** Whether another profile takes over inside epoch minute [minute], rather than at its start. */
    fun changesWithinMinute(minute: Long): Boolean = minute in minutesWithChange

    fun activeAt(timeMs: Long): ActiveProfile? {
        lastStarted(effective, timeMs) { it.startMs }?.let { return ActiveProfile(ProfileOrigin.EFFECTIVE, it.schedule) }
        // As `getProfileSwitchActiveAt`: once a timed switch runs out, an earlier one that still runs is back in force.
        var i = countStarted(requested, timeMs) { it.first.timestamp } - 1
        while (i >= 0) {
            val (switch, schedule) = requested[i--]
            if (switch.duration == 0L || switch.end > timeMs) return ActiveProfile(ProfileOrigin.REQUESTED, schedule)
        }
        lastStarted(derived, timeMs) { it.startMs }?.takeIf { it.endMs > timeMs }?.let { return ActiveProfile(ProfileOrigin.DERIVED, it.schedule) }
        val document = lastStarted(static, timeMs) { it.startMs } ?: static.firstOrNull() ?: return null
        return ActiveProfile(ProfileOrigin.STATIC, document.schedule)
    }

    fun secondsFromMidnight(timeMs: Long): Int {
        val local = Instant.fromEpochMilliseconds(timeMs).toLocalDateTime(zone)
        return local.hour * 3600 + local.minute * 60 + local.second
    }

    fun basalUphAt(timeMs: Long): Double? = activeAt(timeMs)?.schedule?.basalUph(secondsFromMidnight(timeMs))

    private companion object {

        const val MS_PER_MINUTE = 60_000L
        const val MS_PER_HOUR = 3_600_000L
    }
}

/** How many of the time-sorted [records] start at or before [timeMs]. */
internal fun <T> countStarted(records: List<T>, timeMs: Long, start: (T) -> Long): Int {
    var low = 0
    var high = records.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (start(records[mid]) <= timeMs) low = mid + 1 else high = mid
    }
    return low
}

internal fun <T> lastStarted(records: List<T>, timeMs: Long, start: (T) -> Long): T? =
    records.getOrNull(countStarted(records, timeMs, start) - 1)
