package app.aaps.plus.home.graph

import app.aaps.core.data.configuration.Constants
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Sizes in px. Heights count down from the top of the graph; the lanes below it can use the same [plotWidth]. */
data class GraphLayout(
    val plotWidth: Float,
    val plotTop: Float,
    val plotHeight: Float,
    val basalTop: Float,
    val basalHeight: Float,
    val markerHalfWidth: Float,
    /** From the middle of a marker to its own label. */
    val labelGap: Float,
    /** Between a label and the edge of another marker: clearly more than to its own, or it would read as the amount of both. */
    val otherMarkerGap: Float
) {

    val plotBottom: Float get() = plotTop + plotHeight
    val axis: Float get() = basalTop + basalHeight
}

/** Places times on a strip that is as long as all the data, so that dragging only shifts it. */
class TimeScale(val origin: Long, range: GraphRange, plotWidth: Float) {

    private val pxPerMs = plotWidth.toDouble() / range.span

    fun x(time: Long): Float = ((time - origin) * pxPerMs).toFloat()
    fun time(x: Float): Long = origin + (x / pxPerMs).toLong()
    fun ms(px: Float): Long = (px / pxPerMs).toLong()
}

class GlucoseScale(val top: Double, private val layout: GraphLayout) {

    /** Below the scale is drawn at its bottom line, the lowest a sensor shows. The scale grows to hold what is above. */
    fun y(mgdl: Double): Float = (layout.plotTop + (top - maxOf(mgdl, BOTTOM)) / (top - BOTTOM) * layout.plotHeight).toFloat()

    companion object {

        const val BOTTOM = 40.0
    }
}

enum class GlucoseZone { LOW, IN_RANGE, HIGH }

data class PlotPoint(val x: Float, val y: Float)

/** A part of the glucose line in one zone. A single point is a reading with a gap on both sides. */
data class ZoneLine(val zone: GlucoseZone, val points: List<PlotPoint>)

data class HourMark(val x: Float, val time: Long)

/** [labelLeft] is null where the label would lie on another one or too near to another marker: holding the graph reads the amount out. */
data class Marker(val x: Float, val label: String, val labelLeft: Float?)

data class BasalShape(
    /** Corners of the delivered basal, from left to right. */
    val rate: List<PlotPoint>,
    val profile: List<PlotPoint>,
    /** Stretches with no basal at all. */
    val stopped: List<Pair<Float, Float>>
)

/** The top of the scale: 250 mg/dL or 14 mmol/L, or as many steps more as what shows between [from] and [to] needs. */
fun scaleTop(data: GraphData, from: Long, to: Long, mmol: Boolean): Double {
    val firstTop = if (mmol) 14 * Constants.MMOLL_TO_MGDL else 250.0
    val step = if (mmol) 2 * Constants.MMOLL_TO_MGDL else 50.0
    val highest = sequenceOf(
        data.glucose.asSequence().flatten().filter { it.time in from..to }.map { it.value },
        data.visibleForecast(to).asSequence().filter { it.time >= from }.map { it.value },
        data.otherForecasts.asSequence().flatMap { data.visible(it.points, to) }.filter { it.time >= from }.map { it.value },
        data.bloodGlucose.asSequence().filter { it.time in from..to }.map { it.mgdl },
        data.target.asSequence().filter { it.to >= from && it.from <= to }.map { it.high },
        sequenceOf(data.highMark)
    ).flatten().max()
    var top = firstTop
    while (highest > top - HEADROOM) top += step
    return top
}

fun GraphData.zone(mgdl: Double): GlucoseZone = when {
    mgdl < lowMark  -> GlucoseZone.LOW
    mgdl > highMark -> GlucoseZone.HIGH
    else            -> GlucoseZone.IN_RANGE
}

/** The glucose line, cut where it crosses a limit and broken where readings are missing. */
fun glucoseLines(data: GraphData, time: TimeScale, scale: GlucoseScale): List<ZoneLine> = data.glucose.flatMap { run ->
    if (run.size == 1) return@flatMap listOf(ZoneLine(data.zone(run[0].value), listOf(PlotPoint(time.x(run[0].time), scale.y(run[0].value)))))
    val lines = mutableListOf<Pair<GlucoseZone, MutableList<PlotPoint>>>()
    for ((a, b) in run.zipWithNext()) {
        val crossings = listOf(data.lowMark, data.highMark)
            .filter { (a.value < it && b.value > it) || (a.value > it && b.value < it) }
            .map { mark -> GraphPoint(a.time + ((mark - a.value) / (b.value - a.value) * (b.time - a.time)).toLong(), mark) }
            .sortedBy { it.time }
        for ((p, q) in (listOf(a) + crossings + b).zipWithNext()) {
            val zone = data.zone((p.value + q.value) / 2)
            val end = PlotPoint(time.x(q.time), scale.y(q.value))
            val last = lines.lastOrNull()
            if (last?.first == zone) last.second.add(end)
            else lines.add(zone to mutableListOf(PlotPoint(time.x(p.time), scale.y(p.value)), end))
        }
    }
    lines.map { (zone, points) -> ZoneLine(zone, points) }
}

/** The forecast from a little after now, so that it does not run into what was measured. */
fun GraphData.visibleForecast(until: Long): List<GraphPoint> = visible(forecast, until)

fun GraphData.visible(forecast: List<GraphPoint>, until: Long): List<GraphPoint> = forecast.filter { it.time >= now + FORECAST_GAP_MS && it.time <= until }

/**
 * Corners of the target, a range at its middle. Stretches that follow each other are one line with a step between them; a new
 * line begins after a time without a known target. Between two temporary targets the target of the profile can apply for some
 * milliseconds, which would be drawn as a spike.
 */
fun targetLines(data: GraphData, time: TimeScale, scale: GlucoseScale): List<List<PlotPoint>> {
    val lines = mutableListOf<MutableList<PlotPoint>>()
    var end: Long? = null
    for (span in data.target.filter { it.to - it.from >= SHORTEST_TARGET_MS }) {
        val y = scale.y((span.low + span.high) / 2)
        val line = if (end != null && span.from - end < SHORTEST_TARGET_MS) lines.last() else mutableListOf<PlotPoint>().also(lines::add)
        // The step stands where the new target begins.
        if (line.isNotEmpty()) line[line.lastIndex] = line.last().copy(x = time.x(span.from))
        line += PlotPoint(time.x(span.from), y)
        line += PlotPoint(time.x(span.to), y)
        end = span.to
    }
    return lines
}

/** Whole hours of the wall clock that [every] divides. Real time runs on evenly over a clock change; only the names jump. */
fun hourMarks(from: Long, to: Long, every: Int, zone: ZoneId, time: TimeScale): List<HourMark> =
    generateSequence(Instant.ofEpochMilli(from).atZone(zone).truncatedTo(ChronoUnit.HOURS)) { it.plusHours(1) }
        .dropWhile { it.toInstant().toEpochMilli() < from }
        .takeWhile { it.toInstant().toEpochMilli() <= to }
        .filter { it.hour % every == 0 }
        .map { it.toInstant().toEpochMilli() }
        .map { HourMark(time.x(it), it) }
        .toList()

fun basalShape(data: GraphData, time: TimeScale, layout: GraphLayout): BasalShape {
    val highest = (data.basal.points + data.profileBasal.points).maxOfOrNull { it.value } ?: 0.0
    fun y(rate: Double) = if (highest <= 0) layout.axis else layout.axis - (rate / (highest * 1.1)).toFloat() * layout.basalHeight
    fun corners(steps: Steps) = steps.spans().flatMap { (from, to, rate) -> listOf(PlotPoint(time.x(from), y(rate)), PlotPoint(time.x(to), y(rate))) }
    return BasalShape(
        rate = corners(data.basal),
        profile = corners(data.profileBasal),
        stopped = data.basal.spans().filter { it.third == 0.0 }.map { (from, to, _) -> time.x(from) to time.x(to) }
    )
}

/** The bar of an extended bolus: solid up to [given], and from there what is still planned. */
data class ExtendedShape(val left: Float, val given: Float, val right: Float)

fun extendedShape(bolus: ExtendedBolus, now: Long, time: TimeScale) =
    ExtendedShape(time.x(bolus.from), time.x(now.coerceIn(bolus.from, bolus.to)), time.x(bolus.to))

private fun Steps.spans(): List<Triple<Long, Long, Double>> =
    points.mapIndexed { i, p -> Triple(p.time, points.getOrNull(i + 1)?.time ?: until, p.value) }.filter { (from, to, _) -> to > from }

/**
 * Puts each label beside its marker, the largest amount first, where no other marker is near and no label nor the line at
 * [nowX] is in the way. Of right and left it prefers the side that leaves room for more of the labels.
 */
fun placeMarkers(entries: List<Triple<Long, Double, String>>, time: TimeScale, layout: GraphLayout, nowX: Float, width: (String) -> Float): List<Marker> {
    val sorted = entries.sortedByDescending { it.second }.map { (at, _, label) -> Triple(time.x(at), label, width(label)) }
    fun place(rightFirst: Boolean): List<Marker> {
        val reach = layout.markerHalfWidth + layout.otherMarkerGap
        val markers = sorted.map { (x, _, _) -> x - reach to x + reach }
        val taken = mutableListOf(nowX to nowX)
        return sorted.mapIndexed { i, (x, label, w) ->
            val others = markers.filterIndexed { other, _ -> other != i }
            val sides = listOf(x + layout.labelGap, x - layout.labelGap - w)
            val left = (if (rightFirst) sides else sides.reversed()).firstOrNull { l -> (taken + others).none { (from, to) -> l < to && l + w > from } }
            if (left != null) taken.add(left - layout.labelGap to left + w + layout.labelGap)
            Marker(x, label, left)
        }
    }
    return listOf(place(rightFirst = true), place(rightFirst = false)).maxBy { markers -> markers.count { it.labelLeft != null } }
}

private const val HEADROOM = 6.0
private const val SHORTEST_TARGET_MS = 60_000L
private const val FORECAST_GAP_MS = 5 * 60_000L
