package app.aaps.plus.home.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.homeText
import java.time.ZoneId

/** Everything a picture of the graph depends on, except where it is dragged to and its colors. */
data class SceneSpec(
    val data: GraphData,
    val range: GraphRange,
    val scaleTop: Double,
    val mmol: Boolean,
    val zone: ZoneId,
    val width: Int,
    val plotHeight: Float,
    val density: Float,
    val fontScale: Float,
    /** One for each lane, null where it has nothing in view. */
    val laneScales: List<LaneScale?> = data.lanes.map { null }
) {

    fun fits(width: Int, plotHeight: Float, density: Density, mmol: Boolean): Boolean =
        this.width == width && this.plotHeight == plotHeight && this.density == density.density && fontScale == density.fontScale && this.mmol == mmol
}

/** The words on the graph. */
class GraphWords(
    val now: String,
    val basal: String,
    val glucose: (mgdl: Double) -> String,
    val forecast: (mgdl: Double) -> String,
    val clock: (time: Long) -> String,
    /** A whole hour on the time axis. */
    val hour: (time: Long) -> String,
    val units: (Double) -> String,
    val grams: (Double) -> String,
    val lanes: LaneWords
)

/** A finished picture as long as all the data. Making one takes a few ms and may be done on any thread. */
class GraphScene(val spec: SceneSpec, words: GraphWords, private val measurer: TextMeasurer) {

    private val density = Density(spec.density, spec.fontScale)
    private val data = spec.data
    private val small = homeText(12.sp)
    private val strongSmall = homeText(12.sp, FontWeight.Medium)
    private val large = homeText(15.sp, FontWeight.SemiBold)
    private val lineHeight = text("0").size.height.toFloat()

    private val scaleValues = listOf(data.lowMark, data.highMark, spec.scaleTop)
    private val scaleLabels = scaleValues.map { text(words.glucose(it)) }

    val layout: GraphLayout = with(density) {
        val gutter = maxOf(scaleLabels.maxOf { it.size.width }, text(words.glucose(WIDEST_MGDL), large).size.width) + 8.dp.toPx()
        val top = lineHeight / 2 + 1.dp.toPx()
        GraphLayout(
            plotWidth = spec.width - gutter,
            plotTop = top,
            plotHeight = spec.plotHeight,
            basalTop = top + spec.plotHeight + 7.dp.toPx() + lineHeight * 2,
            basalHeight = 26.dp.toPx(),
            markerHalfWidth = 6.dp.toPx(),
            labelGap = 9.dp.toPx(),
            otherMarkerGap = 6.dp.toPx()
        )
    }
    val time = TimeScale(data.earliest, spec.range, layout.plotWidth)
    val lanes: List<LanePicture> = buildList {
        var top = with(density) { layout.axis + 6.dp.toPx() + lineHeight + 4.dp.toPx() }
        data.lanes.forEachIndexed { i, lane ->
            val picture = LanePicture(lane, spec.laneScales[i], time, top, layout.plotWidth, data.now, spec.mmol, words.lanes, density) { it, weight -> text(it, homeText(LanePicture.TITLE_SIZE, weight)) }
            add(picture)
            top = picture.bottom
        }
    }
    val height: Float = lanes.lastOrNull()?.bottom ?: with(density) { layout.axis + 6.dp.toPx() + lineHeight }

    private val scale = GlucoseScale(spec.scaleTop, layout)
    private val nowX = time.x(data.now)

    /** Points: a dashed line with round caps looks the same, but made each frame 30 ms longer on the emulator. */
    private val limits = with(density) {
        scaleValues.take(2).map { value ->
            generateSequence(LIMIT_DOT.toPx() / 2) { it + LIMIT_STEP.toPx() }.takeWhile { it <= layout.plotWidth }.map { Offset(it, scale.y(value)) }.toList()
        }
    }

    private val carbsMiddle = layout.plotBottom + with(density) { 2.dp.toPx() } + lineHeight / 2
    private val end = data.now + spec.range.future

    private val target = Path().apply { for (line in targetLines(data, time, scale)) addPath(line.toPath()) }
    private val glucose = glucoseLines(data, time, scale).map { (zone, points) -> GlucosePart(zone, points.toPath(), points.singleOrNull()) }
    private val last = data.lastReading?.let { PlotPoint(time.x(it.time), scale.y(it.value)) to data.zone(it.value) }
    private val forecast = data.visibleForecast(end).map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath()
    private val otherForecasts = data.otherForecasts.map { other -> data.visible(other.points, end).map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath() }
    private val bloodGlucose = data.bloodGlucose.map { Offset(time.x(it.time), scale.y(it.mgdl)) to it.calibration }

    private val basal = basalShape(data, time, layout)
    private val basalLine = basal.rate.toPath()
    private val basalFill = Path().apply {
        if (basal.rate.isNotEmpty()) {
            addPath(basalLine)
            lineTo(basal.rate.last().x, layout.axis)
            lineTo(basal.rate.first().x, layout.axis)
            close()
        }
    }
    private val profileLine = basal.profile.toPath()

    private val automatic = data.boluses.filter { it.automatic }.map { time.x(it.time) }
    private val boluses = labelled(
        data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, words.units(it.units)) } +
            data.extendedBoluses.map { Triple(it.from, it.units, words.units(it.units)) }
    )
    private val bolusX = data.boluses.filterNot { it.automatic }.map { time.x(it.time) }
    private val extended = data.extendedBoluses.map { extendedShape(it, data.now, time) }
    private val carbs = labelled(data.carbs.map { Triple(it.time, it.grams, words.grams(it.grams)) })

    private val nowLabel = text(words.now, strongSmall)
    private val basalLabel = text(words.basal)
    private val hours = hourLabels(words)

    /** From left to right. One that would lie on another is left out. */
    internal val hourTexts: List<String> get() = hours.mapNotNull { it.text?.layoutInput?.text?.text }

    private class GlucosePart(val zone: GlucoseZone, val path: Path, val alone: PlotPoint?)
    private class Label(val x: Float, val text: TextLayoutResult?, val left: Float)

    private fun text(text: String, style: TextStyle = small) = measurer.measure(text, style, density = density)

    private fun labelled(entries: List<Triple<Long, Double, String>>) =
        placeMarkers(entries, time, layout, nowX) { text(it, strongSmall).size.width.toFloat() }
            .map { Label(it.x, it.labelLeft?.let { _ -> text(it.label, strongSmall) }, it.labelLeft ?: 0f) }

    private fun hourLabels(words: GraphWords): List<Label> {
        val gap = with(density) { 6.dp.toPx() }
        val marks = hourMarks(data.earliest, end, spec.range.hourMarks, spec.zone, time)
        var free = 0f
        return marks.map { mark ->
            val text = text(words.hour(mark.time))
            val left = mark.x - text.size.width / 2f
            val right = left + text.size.width
            val clear = left >= free && (right + gap < nowX - nowLabel.size.width / 2f || left - gap > nowX + nowLabel.size.width / 2f)
            if (clear) free = right + gap
            Label(mark.x, text.takeIf { clear }, left)
        }
    }

    /** [taken] is how much of the row of the times a button covers at its right end. */
    fun draw(scope: DrawScope, colors: GraphColors, start: Long, inspected: Long?, live: Boolean, taken: Float) = with(scope) {
        val shift = -time.x(start)
        val hair = 1.dp.toPx()
        scaleValues.forEachIndexed { i, value ->
            val y = scale.y(value)
            if (i < 2) drawPoints(limits[i], PointMode.Points, colors.limit, LIMIT_DOT.toPx(), StrokeCap.Round)
            else drawLine(colors.grid, Offset(0f, y), Offset(layout.plotWidth, y), hair)
            val label = scaleLabels[i]
            drawText(label, colors.quietInk, Offset(size.width - label.size.width, y - label.size.height / 2f))
        }
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) {
                drawPath(target, colors.axis, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
                drawBasal(colors)
                for (mark in hours) drawLine(colors.axis, Offset(mark.x, layout.axis), Offset(mark.x, layout.axis + 4.dp.toPx()), hair)
                drawLine(colors.quietInk, Offset(nowX, layout.plotTop), Offset(nowX, layout.axis + 4.dp.toPx()), hair)
                drawCarbs(colors)
                for (other in otherForecasts) drawPath(other, colors.other, style = otherForecastStroke(this))
                drawPath(forecast, colors.forecast, style = Stroke(2.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
                drawGlucose(colors)
                drawBloodGlucose(colors)
                drawExtendedBoluses(colors)
                drawBoluses(colors)
                if (inspected != null) time.x(inspected).let { x -> drawLine(colors.ink, Offset(x, layout.plotTop), Offset(x, layout.axis), 1.5.dp.toPx()) }
            }
        }
        drawLine(colors.axis, Offset(0f, layout.axis), Offset(layout.plotWidth, layout.axis), hair)
        drawLabels(colors, shift, taken)
        for (lane in lanes) lane.draw(this, colors, shift, nowX, inspected?.let(time::x), live)
    }

    private fun DrawScope.drawGlucose(colors: GraphColors) {
        for (part in glucose) {
            val width = (if (part.zone == GlucoseZone.IN_RANGE) 3.dp else 3.5.dp).toPx()
            if (part.alone != null) drawCircle(part.zone.color(colors), width, Offset(part.alone.x, part.alone.y))
            else drawPath(part.path, part.zone.color(colors), style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        last?.let { (point, zone) ->
            val center = Offset(point.x, point.y)
            drawCircle(if (data.old) colors.axis else colors.page, 7.dp.toPx(), center)
            drawCircle(if (data.old) colors.page else zone.color(colors), 5.dp.toPx(), center)
        }
    }

    private fun DrawScope.drawBasal(colors: GraphColors) {
        drawPath(basalFill, colors.insulinFill)
        drawPath(profileLine, colors.insulin, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))))
        drawPath(basalLine, colors.insulin, style = Stroke(1.5.dp.toPx()))
        for ((from, to) in basal.stopped) drawLine(colors.ink, Offset(from, layout.axis - 1.5.dp.toPx()), Offset(to, layout.axis - 1.5.dp.toPx()), 3.dp.toPx())
    }

    private fun DrawScope.drawBoluses(colors: GraphColors) {
        for (x in automatic) drawLine(colors.insulin, Offset(x, layout.axis - 12.dp.toPx()), Offset(x, layout.axis - 1.dp.toPx()), 2.dp.toPx())
        val tip = layout.basalTop - 1.dp.toPx()
        for (x in bolusX) drawTriangle(colors.insulin, x, tip = tip, base = tip - 10.dp.toPx())
    }

    /** A bar as long as the bolus takes, on a stem with a hollow triangle: basal lies below it and has neither. */
    private fun DrawScope.drawExtendedBoluses(colors: GraphColors) {
        val line = 1.5.dp.toPx()
        val tip = layout.basalTop - 1.dp.toPx()
        val base = tip - 10.dp.toPx()
        val y = layout.basalTop - lineHeight - 2.dp.toPx()
        for (shape in extended) {
            drawLine(colors.insulin, Offset(shape.left, y), Offset(shape.given, y), 3.dp.toPx())
            drawLine(colors.insulin, Offset(shape.given, y), Offset(shape.right, y), 3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
            drawLine(colors.insulin, Offset(shape.right, y - 1.5.dp.toPx()), Offset(shape.right, y + 5.dp.toPx()), line)
            drawLine(colors.insulin, Offset(shape.left, y - 1.5.dp.toPx()), Offset(shape.left, base), line)
            drawTriangle(colors.page, shape.left, tip, base)
            drawTriangle(colors.insulin, shape.left, tip, base, Stroke(line, join = StrokeJoin.Round))
        }
    }

    /** A diamond for a finger stick, a square with a cross for a calibration. */
    private fun DrawScope.drawBloodGlucose(colors: GraphColors) {
        val r = 5.dp.toPx()
        val stroke = Stroke(2.dp.toPx(), join = StrokeJoin.Round)
        for ((center, calibration) in bloodGlucose) {
            val shape = Path().apply {
                if (calibration) addRect(Rect(center, r)) else {
                    moveTo(center.x, center.y - r * 1.3f)
                    lineTo(center.x + r * 1.3f, center.y)
                    lineTo(center.x, center.y + r * 1.3f)
                    lineTo(center.x - r * 1.3f, center.y)
                    close()
                }
            }
            drawPath(shape, colors.page, style = Stroke(5.dp.toPx(), join = StrokeJoin.Round))
            drawPath(shape, colors.page)
            drawPath(shape, colors.ink, style = stroke)
            if (calibration) {
                drawLine(colors.ink, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.5.dp.toPx())
                drawLine(colors.ink, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1.5.dp.toPx())
            }
        }
    }

    /** Right over the boluses, so that a meal and its insulin stand together. */
    private fun DrawScope.drawCarbs(colors: GraphColors) {
        for (entry in carbs) drawTriangle(colors.carbs, entry.x, tip = carbsMiddle - 5.dp.toPx(), base = carbsMiddle + 5.dp.toPx())
    }

    private fun DrawScope.drawTriangle(color: Color, x: Float, tip: Float, base: Float, style: DrawStyle = Fill) = drawPath(
        Path().apply {
            moveTo(x, tip)
            lineTo(x - layout.markerHalfWidth, base)
            lineTo(x + layout.markerHalfWidth, base)
            close()
        }, color, style = style
    )

    /** Only whole labels: a cut "14 g" would read as "4 g". */
    private fun DrawScope.drawLabels(colors: GraphColors, shift: Float, taken: Float) {
        fun whole(left: Float, text: TextLayoutResult, y: Float, color: Color, limit: Float = layout.plotWidth) {
            if (left + shift >= 0 && left + shift + text.size.width <= limit) drawText(text, color, Offset(left + shift, y))
        }

        val timeY = layout.axis + 6.dp.toPx()
        for (label in hours) label.text?.let { whole(label.left, it, timeY, colors.quietInk, size.width - taken) }
        whole(nowX - nowLabel.size.width / 2f, nowLabel, timeY, colors.ink, size.width - taken)
        for (label in carbs) label.text?.let { whole(label.left, it, carbsMiddle - lineHeight / 2, colors.carbs) }
        val bolusY = layout.basalTop - 6.dp.toPx() - lineHeight / 2
        for (label in boluses) label.text?.let { whole(label.left, it, bolusY, colors.insulin) }
        if (basal.rate.isNotEmpty()) whole(nowX + 6.dp.toPx(), basalLabel, layout.axis - 3.dp.toPx() - lineHeight, colors.quietInk)
    }

    private fun GlucoseZone.color(colors: GraphColors) = when (this) {
        GlucoseZone.LOW      -> colors.low
        GlucoseZone.IN_RANGE -> colors.glucose
        GlucoseZone.HIGH     -> colors.high
    }

    private fun List<PlotPoint>.toPath() = Path().also { path ->
        forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
    }

    private companion object {

        /** Reserves the same room beside the plot for every scale, so that the time axis keeps its scale. */
        const val WIDEST_MGDL = 400.0
        const val PLENTY = 1e5f
        val LIMIT_DOT = 1.5.dp
        val LIMIT_STEP = 5.dp
    }
}

/** Dots, apart from the dashes of the forecast the loop leans on. */
internal fun otherForecastStroke(density: Density) = with(density) { Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1.dp.toPx(), 5.dp.toPx()))) }

internal fun formatUnits(units: Double): String = number(units, 2)
internal fun formatGrams(grams: Double): String = number(grams, 0)
