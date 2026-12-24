package app.aaps.plus.home.graph

import kotlin.math.abs

/** What the graph says about one moment. A null value is not known. */
data class ReadOut(
    val time: Long,
    /** The moment lies ahead, so [glucose] is forecast and only the [target] is known besides. */
    val ahead: Boolean,
    val glucose: Double?,
    val target: TargetSpan? = null,
    val insulinOnBoard: Double? = null,
    val carbsOnBoard: Double? = null,
    val basal: Double? = null,
    val boluses: List<Bolus> = emptyList(),
    val carbs: List<CarbEntry> = emptyList(),
    val extendedBoluses: List<ExtendedBolus> = emptyList(),
    val bloodGlucose: List<BloodGlucose> = emptyList(),
    val otherForecasts: List<Pair<ForecastKind, Double>> = emptyList(),
    /** The shown lanes that have no value above, in their order. */
    val lanes: List<Pair<LaneKind, LaneValue?>> = emptyList()
)

/** Goes to the reading beside [time], if there is one, so that a value is never shown with another one's time. */
fun readOut(data: GraphData, time: Long): ReadOut {
    if (time > data.now) {
        val point = data.visibleForecast(until = Long.MAX_VALUE).nearest(time)
        val at = point?.time ?: time
        return ReadOut(at, ahead = true, glucose = point?.value, target = data.targetAt(at), otherForecasts = data.otherForecasts.mapNotNull { other ->
            other.points.nearest(at)?.let { other.kind to it.value }
        })
    }
    val reading = data.glucose.flatten().nearest(time)
    val at = reading?.time ?: time
    return ReadOut(
        time = at,
        ahead = false,
        glucose = reading?.value,
        target = data.targetAt(at),
        insulinOnBoard = data.insulinOnBoard.nearest(at)?.value,
        carbsOnBoard = data.carbsOnBoard.nearest(at)?.value,
        basal = data.basal.at(at),
        boluses = data.boluses.filter { abs(it.time - at) <= HALF_STEP_MS },
        carbs = data.carbs.filter { abs(it.time - at) <= HALF_STEP_MS },
        extendedBoluses = data.extendedBoluses.filter { at in it.from - HALF_STEP_MS..it.to },
        bloodGlucose = data.bloodGlucose.filter { abs(it.time - at) <= HALF_STEP_MS },
        lanes = data.lanes.filter { it.kind != LaneKind.IOB && it.kind != LaneKind.COB }.map { it.kind to it.at(at) }
    )
}

private fun GraphData.targetAt(time: Long): TargetSpan? = target.firstOrNull { time >= it.from && time < it.to }

private fun List<GraphPoint>.nearest(time: Long): GraphPoint? = minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= STEP_MS }

private val HALF_STEP_MS = STEP_MS / 2
