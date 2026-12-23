package app.aaps.plus.home.graph

import androidx.compose.runtime.Immutable
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import kotlin.math.abs

@Immutable
data class GraphPoint(val time: Long, val value: Double)

/** Each value holds from its time to the next one; the last one until [until]. After that it is not known. */
@Immutable
data class Steps(val points: List<GraphPoint>, val until: Long) {

    fun at(time: Long): Double? = if (time > until) null else points.lastOrNull { it.time <= time }?.value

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
    val carbsOnBoard: List<GraphPoint> = emptyList()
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
    carbsOnBoard: List<GraphDataPoint>
): GraphData {
    val measured = readings.map { GraphPoint(it.timestamp, toMgdl(it.value)) }.sortedBy { it.time }
    val smoothed = buckets.map { GraphPoint(it.timestamp, toMgdl(it.value)) }.sortedBy { it.time }
    val runs = glucoseRuns(measured, smoothed)
    val old = runs.lastOrNull()?.lastOrNull()?.let { now - it.time >= OLD_MS } ?: true
    return GraphData(
        now = now,
        lowMark = toMgdl(lowMark),
        highMark = toMgdl(highMark),
        glucose = runs,
        old = old,
        forecast = forecast?.takeIf { !old && abs(now - it.date) < OLD_MS }?.let(::mainForecast).orEmpty(),
        target = target,
        basal = steps(basal.actualBasal, now),
        profileBasal = steps(basal.profileBasal, now),
        boluses = treatments.boluses.filter { it.isValid && it.amount > 0 }.map { Bolus(it.timestamp, it.amount, it.bolusType == BolusType.SMB) },
        carbs = treatments.carbs.filter { it.isValid && it.amount > 0 }.map { CarbEntry(it.timestamp, it.amount) },
        insulinOnBoard = insulinOnBoard.upTo(now),
        carbsOnBoard = carbsOnBoard.upTo(now)
    )
}

/**
 * Upstream's [buckets] are what the loop works with, but they run on through a gap with made-up values. Only the
 * [readings] show where the gaps are. Without buckets, as with fewer than three readings, the readings are drawn.
 */
internal fun glucoseRuns(readings: List<GraphPoint>, buckets: List<GraphPoint>): List<List<GraphPoint>> {
    val gaps = readings.zipWithNext().filter { (a, b) -> b.time - a.time > LONGEST_STEP_MS }.map { (a, b) -> a.time to b.time }
    val points = if (buckets.isEmpty()) readings else buckets.filter { p -> gaps.none { (from, to) -> p.time > from && p.time < to } }
    val runs = mutableListOf<MutableList<GraphPoint>>()
    for (p in points) {
        val previous = runs.lastOrNull()?.last()
        val broken = previous == null || p.time - previous.time > LONGEST_STEP_MS || gaps.any { (from, to) -> previous.time <= from && p.time >= to }
        if (broken) runs.add(mutableListOf(p)) else runs.last().add(p)
    }
    return runs
}

/** The forecast the loop leans on: with carbs on board the one that counts them, else the one for a meal nobody entered. */
private fun mainForecast(run: LoopForecast): List<GraphPoint> =
    with(run.predictions) { listOf(COB, UAM, IOB).firstOrNull { !it.isNullOrEmpty() } }.orEmpty()
        .mapIndexed { i, mgdl -> GraphPoint(run.date + i * FORECAST_STEP_MS, mgdl.toDouble()) }

private fun steps(points: List<GraphDataPoint>, now: Long): Steps =
    if (points.isEmpty()) Steps.None
    // Upstream's last point only repeats the last value, at the end of its own axis.
    else Steps(points.map { GraphPoint(it.timestamp, it.value) }.filter { it.time <= now }, until = minOf(now, points.last().timestamp))

private fun List<GraphDataPoint>.upTo(now: Long) = filter { it.timestamp <= now }.map { GraphPoint(it.timestamp, it.value) }

/** One missed reading, at five minutes each, is no gap. */
private val LONGEST_STEP_MS = T.mins(11).msecs()
private val OLD_MS = T.mins(Constants.OLD_BG_MINUTES.toLong()).msecs()
private val FORECAST_STEP_MS = T.mins(5).msecs()
