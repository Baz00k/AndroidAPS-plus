package app.aaps.plus.home.graph

import androidx.compose.runtime.Immutable
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.RunningModeSegment
import app.aaps.core.interfaces.overview.graph.TherapyEventType
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import app.aaps.plus.home.BASAL_STOPS_IN
import kotlin.math.abs

@Immutable
data class GraphPoint(val time: Long, val value: Double)

/** Each value holds from its time to the next one; the last one until [until]. After that it is not known. */
@Immutable
data class Steps(val points: List<GraphPoint>, val until: Long) {

    fun at(time: Long): Double? = if (time > until) null else points.lastOrNull { it.time <= time }?.value

    /** 0 from the start of each of [spans] to its end. What is not known stays so. */
    fun zeroIn(spans: List<Pair<Long, Long>>): Steps {
        if (spans.isEmpty()) return this
        val times = (points.map { it.time } + spans.flatMap { (from, to) -> listOf(from, to) }).filter { it <= until }.distinct().sorted()
        return copy(points = times.mapNotNull { time -> at(time)?.let { GraphPoint(time, if (spans.any { (from, to) -> time in from until to }) 0.0 else it) } })
    }

    companion object {

        val None = Steps(emptyList(), 0)
    }
}

@Immutable
data class TargetSpan(val from: Long, val to: Long, val low: Double, val high: Double)

@Immutable
data class Bolus(val time: Long, val units: Double, val automatic: Boolean)

@Immutable
data class CarbEntry(val time: Long, val grams: Double)

/** Given over the time [from] to [to], which lies ahead while it runs. It is not in the basal. */
@Immutable
data class ExtendedBolus(val from: Long, val to: Long, val units: Double)

/** Glucose measured in blood. */
@Immutable
data class BloodGlucose(val time: Long, val mgdl: Double, val calibration: Boolean)

enum class ForecastKind { CARBS, FASTER_CARBS, UNANNOUNCED_MEAL, INSULIN_ONLY, ZERO_BASAL }

@Immutable
data class OtherForecast(val kind: ForecastKind, val points: List<GraphPoint>)

/**
 * What the home graph knows, over all the time it can show. Glucose is in mg/dL whatever the user's unit, so that a
 * changed unit cannot mix two scales in one picture.
 */
@Immutable
data class GraphData(
    val now: Long,
    val lowMark: Double,
    val highMark: Double,
    /** Runs of readings without a gap, oldest first. */
    val glucose: List<List<GraphPoint>> = emptyList(),
    /** The newest reading is too old to act on. */
    val old: Boolean = false,
    /** Empty when there is none to trust. */
    val forecast: List<GraphPoint> = emptyList(),
    val target: List<TargetSpan> = emptyList(),
    val basal: Steps = Steps.None,
    val profileBasal: Steps = Steps.None,
    val boluses: List<Bolus> = emptyList(),
    val carbs: List<CarbEntry> = emptyList(),
    val insulinOnBoard: List<GraphPoint> = emptyList(),
    val carbsOnBoard: List<GraphPoint> = emptyList(),
    val extendedBoluses: List<ExtendedBolus> = emptyList(),
    val bloodGlucose: List<BloodGlucose> = emptyList(),
    val otherForecasts: List<OtherForecast> = emptyList(),
    val lanes: List<Lane> = emptyList()
) {

    val earliest: Long get() = now - HISTORY_MS
    val lastReading: GraphPoint? get() = glucose.lastOrNull()?.lastOrNull()

    companion object {

        val HISTORY_MS = T.hours(Constants.GRAPH_TIME_RANGE_HOURS.toLong()).msecs()
    }
}

/** A loop run's predictions; the first value of each list is the glucose at [date]. */
data class LoopForecast(val date: Long, val predictions: Predictions)

@Suppress("LongParameterList")
fun graphData(
    now: Long,
    lowMark: Double,
    highMark: Double,
    toMgdl: (Double) -> Double,
    readings: List<BgDataPoint>,
    buckets: List<BgDataPoint>,
    forecast: LoopForecast?,
    target: List<TargetSpan>,
    basal: BasalGraphData,
    treatments: TreatmentGraphData,
    insulinOnBoard: List<GraphDataPoint>,
    carbsOnBoard: List<GraphDataPoint>,
    runningModes: List<RunningModeSegment> = emptyList(),
    withOtherForecasts: Boolean = false,
    lanes: List<LaneSource> = emptyList()
): GraphData {
    val measured = readings.map { GraphPoint(it.timestamp, toMgdl(it.value)) }.sortedBy { it.time }
    val smoothed = buckets.map { GraphPoint(it.timestamp, toMgdl(it.value)) }.sortedBy { it.time }
    val runs = glucoseRuns(measured, smoothed)
    val old = runs.lastOrNull()?.lastOrNull()?.let { now - it.time >= OLD_MS } ?: true
    val trusted = forecast?.takeIf { !old && abs(now - it.date) < OLD_MS }
    val unread = unreadTimes(measured, now)
    return GraphData(
        now = now,
        lowMark = toMgdl(lowMark),
        highMark = toMgdl(highMark),
        glucose = runs,
        old = old,
        forecast = trusted?.let { run -> run.mainForecast()?.let { run.points(it) } }.orEmpty(),
        target = target,
        basal = steps(basal.actualBasal, now).zeroIn(withoutBasal(runningModes)),
        profileBasal = steps(basal.profileBasal, now),
        boluses = treatments.boluses.filter { it.isValid && it.amount > 0 }.map { Bolus(it.timestamp, it.amount, it.bolusType == BolusType.SMB) },
        carbs = treatments.carbs.filter { it.isValid && it.amount > 0 }.map { CarbEntry(it.timestamp, it.amount) },
        insulinOnBoard = insulinOnBoard.upTo(now),
        carbsOnBoard = carbsOnBoard.upTo(now).outside(unread),
        extendedBoluses = treatments.extendedBoluses.filter { it.amount > 0 && it.duration > 0 }.map { ExtendedBolus(it.timestamp, it.timestamp + it.duration, it.amount) },
        bloodGlucose = bloodGlucose(treatments, toMgdl).filter { it.time <= now },
        otherForecasts = if (withOtherForecasts) trusted?.otherForecasts().orEmpty() else emptyList(),
        lanes = lanes.map { lane(it, now, unread) }
    )
}

/**
 * Upstream's [buckets] are what the loop works with, but they run on through a gap with made-up values. Only the
 * [readings] show where the gaps are. Without buckets, as with fewer than three readings, the readings are drawn.
 */
internal fun glucoseRuns(readings: List<GraphPoint>, buckets: List<GraphPoint>): List<List<GraphPoint>> =
    runs(buckets.ifEmpty { readings }, gaps(readings), LONGEST_STEP_MS)

private fun gaps(readings: List<GraphPoint>): List<Pair<Long, Long>> =
    readings.zipWithNext().filter { (a, b) -> b.time - a.time > LONGEST_STEP_MS }.map { (a, b) -> a.time to b.time }

private fun List<GraphPoint>.outside(gaps: List<Pair<Long, Long>>) = filter { p -> gaps.none { (from, to) -> p.time > from && p.time < to } }

private fun runs(points: List<GraphPoint>, gaps: List<Pair<Long, Long>>, longestStep: Long): List<List<GraphPoint>> {
    val runs = mutableListOf<MutableList<GraphPoint>>()
    for (p in points.outside(gaps)) {
        val previous = runs.lastOrNull()?.last()
        val broken = previous == null || p.time - previous.time > longestStep || gaps.any { (from, to) -> previous.time <= from && p.time >= to }
        if (broken) runs.add(mutableListOf(p)) else runs.last().add(p)
    }
    return runs
}

/** The forecast the loop leans on: with carbs on board the one that counts them, else the one for a meal nobody entered. */
private fun LoopForecast.mainForecast(): ForecastKind? =
    listOf(ForecastKind.CARBS, ForecastKind.UNANNOUNCED_MEAL, ForecastKind.INSULIN_ONLY).firstOrNull { !values(it).isNullOrEmpty() }

private fun LoopForecast.otherForecasts(): List<OtherForecast> =
    (ForecastKind.entries - setOfNotNull(mainForecast())).map { OtherForecast(it, points(it)) }.filter { it.points.isNotEmpty() }

private fun LoopForecast.values(kind: ForecastKind): List<Int>? = when (kind) {
    ForecastKind.CARBS            -> predictions.COB
    ForecastKind.FASTER_CARBS     -> predictions.aCOB
    ForecastKind.UNANNOUNCED_MEAL -> predictions.UAM
    ForecastKind.INSULIN_ONLY     -> predictions.IOB
    ForecastKind.ZERO_BASAL       -> predictions.ZT
}

private fun LoopForecast.points(kind: ForecastKind): List<GraphPoint> =
    values(kind).orEmpty().mapIndexed { i, mgdl -> GraphPoint(date + i * FORECAST_STEP_MS, mgdl.toDouble()) }

/** In the user's unit. Beyond 40 and 400 mg/dL a loop's forecast only says "or lower" and "or higher". */
internal fun forecastText(mgdl: Double, fromMgdl: (Double) -> String): String = when {
    mgdl < LOWEST_KNOWN  -> "<" + fromMgdl(LOWEST_KNOWN)
    mgdl > HIGHEST_KNOWN -> ">" + fromMgdl(HIGHEST_KNOWN)
    else                 -> fromMgdl(mgdl)
}

private const val LOWEST_KNOWN = 40.0
private const val HIGHEST_KNOWN = 400.0

private fun bloodGlucose(treatments: TreatmentGraphData, toMgdl: (Double) -> Double): List<BloodGlucose> {
    val measured = treatments.therapyEvents.filter { it.eventType == TherapyEventType.FINGER_STICK || it.eventType == TherapyEventType.MBG }
        .mapNotNull { event -> event.glucoseUserUnits?.takeIf { it > 0 }?.let { BloodGlucose(event.timestamp, toMgdl(it), calibration = false) } }
    return measured + treatments.calibrations.filter { it.isValid }.map { BloodGlucose(it.timestamp, toMgdl(it.fingerstickUserUnits), calibration = true) }
}

/** The times without readings. Upstream goes on calculating through them, and repeats its last result after the last reading. */
private fun unreadTimes(readings: List<GraphPoint>, now: Long): List<Pair<Long, Long>> {
    if (readings.isEmpty()) return listOf(Long.MIN_VALUE to Long.MAX_VALUE)
    val end = readings.last().time.takeIf { now - it > LONGEST_STEP_MS }?.let { it to Long.MAX_VALUE }
    return listOf(Long.MIN_VALUE to readings.first().time) + gaps(readings) + listOfNotNull(end)
}

private fun lane(source: LaneSource, now: Long, unread: List<Pair<Long, Long>>): Lane {
    val gaps = if (source.kind.fromReadings) unread else emptyList()
    // How far apart heart rates may be depends on the watch, which upstream has allowed for.
    val longestStep = if (source.kind == LaneKind.HEART_RATE) Long.MAX_VALUE else LONGEST_STEP_MS
    fun runs(points: List<GraphPoint>) = runs(points.filter { it.time <= now }, gaps, longestStep)
    return Lane(source.kind, source.stretches.flatMap(::runs), runs(source.second))
}

/** Upstream draws the modes no further than its axis went then. The last one still runs. */
private fun withoutBasal(modes: List<RunningModeSegment>): List<Pair<Long, Long>> =
    modes.filter { it.mode == BASAL_STOPS_IN }.map { it.startTime to if (it == modes.last()) Long.MAX_VALUE else it.endTime }

private fun steps(points: List<GraphDataPoint>, now: Long): Steps =
    if (points.isEmpty()) Steps.None
    // Upstream's last point only repeats the last value, at the end of its own axis.
    else Steps(points.map { GraphPoint(it.timestamp, it.value) }.filter { it.time <= now }, until = minOf(now, points.last().timestamp))

private fun List<GraphDataPoint>.upTo(now: Long) = filter { it.timestamp <= now }.map { GraphPoint(it.timestamp, it.value) }

/** One missed reading, at five minutes each, is no gap. */
private val LONGEST_STEP_MS = T.mins(11).msecs()
private val OLD_MS = T.mins(Constants.OLD_BG_MINUTES.toLong()).msecs()
internal val STEP_MS = T.mins(5).msecs()
internal val FORECAST_STEP_MS = STEP_MS
