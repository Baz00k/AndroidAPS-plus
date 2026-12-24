package app.aaps.plus.home.graph

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import app.aaps.core.data.configuration.Constants
import app.aaps.plus.home.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** How the scale of a lane is chosen. Amounts of glucose are in mg/dL here too. */
sealed interface LaneAxis {

    /** Shows zero, and at least up to [up] and down to -[down]. */
    data class FromZero(val up: Double, val down: Double = 0.0) : LaneAxis

    /** [middle] means "no change" and stays in the middle. */
    data class Around(val middle: Double, val least: Double) : LaneAxis

    /** As far as the values go. */
    data object Free : LaneAxis
}

/** A graph under the glucose graph. [key] is stored. */
enum class LaneKind(
    val key: String,
    @StringRes val label: Int,
    @StringRes val meaning: Int,
    val axis: LaneAxis,
    /** Worked out from glucose readings, so where these are missing it is made up. */
    val fromReadings: Boolean = false,
    /** An amount of glucose, shown in the user's unit. */
    val inGlucose: Boolean = false,
    val bars: Boolean = false,
    /** A card on home says how much it is now. */
    val onCard: Boolean = false
) {

    IOB("iob", R.string.home_lane_iob, R.string.home_lane_iob_meaning, LaneAxis.FromZero(1.0), onCard = true),
    COB("cob", R.string.home_lane_cob, R.string.home_lane_cob_meaning, LaneAxis.FromZero(10.0), fromReadings = true, onCard = true),
    SENSITIVITY("sensitivity", R.string.home_lane_sensitivity, R.string.home_lane_sensitivity_meaning, LaneAxis.Around(100.0, 30.0), fromReadings = true),
    DEVIATIONS("deviations", R.string.home_lane_deviations, R.string.home_lane_deviations_meaning, LaneAxis.Around(0.0, 10.0), fromReadings = true, inGlucose = true, bars = true),
    INSULIN_EFFECT("insulin_effect", R.string.home_lane_insulin_effect, R.string.home_lane_insulin_effect_meaning, LaneAxis.FromZero(0.0, down = 5.0), inGlucose = true),
    ACTIVITY("activity", R.string.home_lane_activity, R.string.home_lane_activity_meaning, LaneAxis.FromZero(1.0)),
    TOTAL_INSULIN("total_insulin", R.string.home_lane_total_insulin, R.string.home_lane_total_insulin_meaning, LaneAxis.FromZero(1.0)),
    ISF("isf", R.string.home_lane_isf, R.string.home_lane_isf_meaning, LaneAxis.Free, inGlucose = true),
    DEVIATION_SLOPE("deviation_slope", R.string.home_lane_slope, R.string.home_lane_slope_meaning, LaneAxis.Around(0.0, 1.0), fromReadings = true, inGlucose = true),
    HEART_RATE("heart_rate", R.string.home_lane_heart_rate, R.string.home_lane_heart_rate_meaning, LaneAxis.Free),
    STEPS("steps", R.string.home_lane_steps, R.string.home_lane_steps_meaning, LaneAxis.FromZero(100.0), bars = true)
}

/** What the user chose for the graph. [lanes] are in their order. */
@Immutable
data class GraphChoices(val lanes: List<LaneKind> = listOf(LaneKind.IOB), val otherForecasts: Boolean = false) {

    val notShown: List<LaneKind> get() = LaneKind.entries - lanes.toSet()

    fun with(kind: LaneKind) = copy(lanes = (lanes + kind).distinct())

    fun without(kind: LaneKind) = copy(lanes = lanes - kind)

    fun moved(kind: LaneKind, by: Int): GraphChoices {
        val from = lanes.indexOf(kind)
        val to = from + by
        if (from < 0 || to !in lanes.indices) return this
        return copy(lanes = lanes.toMutableList().apply { add(to, removeAt(from)) })
    }
}

internal fun lanesToJson(lanes: List<LaneKind>): String = JsonArray(lanes.map { JsonPrimitive(it.key) }).toString()

/** An unreadable value gives the default. A lane this version does not know is left out. */
internal fun lanesFromJson(json: String): List<LaneKind> =
    runCatching { (Json.parseToJsonElement(json) as JsonArray).map { (it as JsonPrimitive).content } }
        .map { keys -> keys.distinct().mapNotNull { key -> LaneKind.entries.find { it.key == key } } }
        .getOrDefault(GraphChoices().lanes)

/** The values of a lane as upstream gives them, in one list for each stretch it knows to be connected. */
data class LaneSource(val kind: LaneKind, val stretches: List<List<GraphPoint>>, val second: List<GraphPoint> = emptyList())

/** [runs] are stretches without a gap, oldest first. [second] is the other line of a lane that has two. */
@Immutable
data class Lane(val kind: LaneKind, val runs: List<List<GraphPoint>>, val second: List<List<GraphPoint>> = emptyList()) {

    val hasData: Boolean get() = runs.isNotEmpty()

    fun at(time: Long): LaneValue? = runs.valueAt(time)?.let { LaneValue(it, second.valueAt(time)) }

    private fun List<List<GraphPoint>>.valueAt(time: Long): Double? {
        val points = asSequence().flatten()
        // The count of steps starts at its time, the other values are of their time.
        return if (kind == LaneKind.STEPS) points.lastOrNull { it.time <= time }?.takeIf { time - it.time < STEP_MS }?.value
        else points.minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= STEP_MS }?.value
    }
}

data class LaneValue(val value: Double, val second: Double? = null)

/** In the unit the user sees. [base] is the line that bars and areas start from. */
data class LaneScale(val bottom: Double, val top: Double, val base: Double) {

    /** How far down from the top, from 0 to 1. */
    fun depth(value: Double): Float = ((top - value.coerceIn(bottom, top)) / (top - bottom)).toFloat()
}

/** Null when there is nothing in view to choose a scale for. */
fun laneScale(lane: Lane, from: Long, to: Long, mmol: Boolean): LaneScale? {
    val factor = lane.kind.factor(mmol)
    val values = (lane.runs.asSequence() + lane.second).flatten().filter { it.time in from..to }.map { it.value * factor }.toList()
    if (values.isEmpty()) return null
    return when (val axis = lane.kind.axis) {
        is LaneAxis.FromZero -> LaneScale(bottom = 0.0 - roundUp(maxOf(axis.down * factor, -values.min())), top = roundUp(maxOf(axis.up * factor, values.max())), base = 0.0)

        is LaneAxis.Around   -> {
            val reach = roundUp(maxOf(axis.least * factor, values.maxOf { abs(it - axis.middle) }))
            LaneScale(axis.middle - reach, axis.middle + reach, axis.middle)
        }

        LaneAxis.Free        -> {
            val step = roundUp(maxOf((values.max() - values.min()) / 2, values.max() * 0.05)).takeIf { it > 0 } ?: 1.0
            val bottom = floor(values.min() / step) * step
            LaneScale(bottom, maxOf(ceil(values.max() / step - ROUNDING) * step, bottom + step), bottom)
        }
    }
}

internal fun LaneKind.factor(mmol: Boolean): Double = if (inGlucose && mmol) Constants.MGDL_TO_MMOLL else 1.0

/** The next number with one digit that is not 0. */
private fun roundUp(value: Double): Double {
    if (value <= 0) return 0.0
    val unit = 10.0.pow(floor(log10(value) + ROUNDING))
    return ceil(value / unit - ROUNDING) * unit
}

private const val ROUNDING = 1e-9
