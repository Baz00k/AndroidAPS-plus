package app.aaps.plus.home.graph

import app.aaps.core.data.time.T
import kotlin.math.abs

/** What the graph says about one moment. A null value is not known. */
data class ReadOut(
    val time: Long,
    /** The moment lies ahead, so [glucose] is forecast and nothing else is known. */
    val ahead: Boolean,
    val glucose: Double?,
    val insulinOnBoard: Double? = null,
    val carbsOnBoard: Double? = null,
    val basal: Double? = null,
    val boluses: List<Bolus> = emptyList(),
    val carbs: List<CarbEntry> = emptyList()
)

/** Goes to the reading beside [time], if there is one, so that a value is never shown with another one's time. */
fun readOut(data: GraphData, time: Long): ReadOut {
    if (time > data.now) {
        val point = data.visibleForecast(until = Long.MAX_VALUE).nearest(time)
        return ReadOut(point?.time ?: time, ahead = true, glucose = point?.value)
    }
    val reading = data.glucose.flatten().nearest(time)
    val at = reading?.time ?: time
    return ReadOut(
        time = at,
        ahead = false,
        glucose = reading?.value,
        insulinOnBoard = data.insulinOnBoard.nearest(at)?.value,
        carbsOnBoard = data.carbsOnBoard.nearest(at)?.value,
        basal = data.basal.at(at),
        boluses = data.boluses.filter { abs(it.time - at) <= HALF_STEP_MS },
        carbs = data.carbs.filter { abs(it.time - at) <= HALF_STEP_MS }
    )
}

private fun List<GraphPoint>.nearest(time: Long): GraphPoint? = minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= STEP_MS }

private val STEP_MS = T.mins(5).msecs()
private val HALF_STEP_MS = STEP_MS / 2
