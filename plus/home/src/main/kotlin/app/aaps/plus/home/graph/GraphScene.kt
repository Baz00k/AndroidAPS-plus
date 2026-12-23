package app.aaps.plus.home.graph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import java.util.Locale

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
    val fontScale: Float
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
    val units: (Double) -> String,
    val grams: (Double) -> String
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
    private val forecastEnd = data.visibleForecast(data.now + spec.range.future).lastOrNull()
    private val forecastLabel = forecastEnd?.let { text(words.forecast(it.value), large) }

    val layout: GraphLayout = with(density) {
        val gutter = maxOf(scaleLabels.maxOf { it.size.width }, text(words.glucose(WIDEST_MGDL), large).size.width) + 8.dp.toPx()
        val top = lineHeight + 4.dp.toPx()
        GraphLayout(
            plotWidth = spec.width - gutter,
            plotTop = top,
            plotHeight = spec.plotHeight,
            basalTop = top + spec.plotHeight + 5.dp.toPx() + lineHeight,
            basalHeight = 26.dp.toPx(),
            markerHalfWidth = 6.dp.toPx(),
            labelGap = 9.dp.toPx()
        )
    }
    val height: Float = with(density) { layout.axis + 6.dp.toPx() + lineHeight }

    val time = TimeScale(data.earliest, spec.range, layout.plotWidth)
    private val scale = GlucoseScale(spec.scaleTop, layout)
    private val nowX = time.x(data.now)
    private val end = data.now + spec.range.future

    private val bands = targetBands(data, time, scale, minHeight = with(density) { 8.dp.toPx() })
    private val glucose = glucoseLines(data, time, scale).map { (zone, points) -> GlucosePart(zone, points.toPath(), points.singleOrNull()) }
    private val last = data.lastReading?.let { PlotPoint(time.x(it.time), scale.y(it.value)) to data.zone(it.value) }
    private val forecast = data.visibleForecast(end).map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath()
    private val forecastLabelY = forecastEnd?.let { clearOf(scale.y(it.value), scaleValues.map(scale::y), distance = lineHeight * 1.1f) }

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
    private val boluses = labelled(data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, words.units(it.units)) })
    private val carbs = labelled(data.carbs.map { Triple(it.time, it.grams, words.grams(it.grams)) })

    private val nowLabel = text(words.now, strongSmall)
    private val basalLabel = text(words.basal)
    private val hours = hourLabels(words)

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
            val text = text(words.clock(mark.time))
            val left = mark.x - text.size.width / 2f
            val right = left + text.size.width
            val clear = left >= free && (right + gap < nowX - nowLabel.size.width / 2f || left - gap > nowX + nowLabel.size.width / 2f)
            if (clear) free = right + gap
            Label(mark.x, text.takeIf { clear }, left)
        }
    }

    fun draw(scope: DrawScope, colors: GraphColors, start: Long, inspected: Long?, live: Boolean) = with(scope) {
        val shift = -time.x(start)
        val hair = 1.dp.toPx()
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) {
                for (band in bands) drawRect(colors.target, Offset(band.left, band.top), Size(band.right - band.left, band.bottom - band.top))
            }
        }
        scaleValues.forEachIndexed { i, value ->
            val y = scale.y(value)
            drawLine(if (i < 2) colors.limit else colors.grid, Offset(0f, y), Offset(layout.plotWidth, y), hair)
            val label = scaleLabels[i]
            drawText(label, colors.quietInk, Offset(size.width - label.size.width, y - label.size.height / 2f))
        }
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) {
                drawBasal(colors)
                for (mark in hours) drawLine(colors.axis, Offset(mark.x, layout.axis), Offset(mark.x, layout.axis + 4.dp.toPx()), hair)
                drawLine(colors.quietInk, Offset(nowX, lineHeight), Offset(nowX, layout.axis + 4.dp.toPx()), hair)
                drawCarbs(colors)
                drawPath(forecast, colors.forecast, style = Stroke(2.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
                drawGlucose(colors)
                drawBoluses(colors)
                if (inspected != null) time.x(inspected).let { x -> drawLine(colors.ink, Offset(x, layout.plotTop), Offset(x, layout.axis), 1.5.dp.toPx()) }
            }
        }
        drawLine(colors.axis, Offset(0f, layout.axis), Offset(layout.plotWidth, layout.axis), hair)
        drawLabels(colors, shift)
        if (live && forecastLabel != null && forecastLabelY != null)
            drawText(forecastLabel, colors.forecast, Offset(size.width - forecastLabel.size.width, forecastLabelY - forecastLabel.size.height / 2f))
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
        for (bolus in boluses) drawTriangle(colors.insulin, bolus.x, tip = tip, base = tip - 10.dp.toPx())
    }

    private fun DrawScope.drawCarbs(colors: GraphColors) {
        val base = lineHeight / 2 + 4.dp.toPx()
        for (entry in carbs) {
            drawLine(
                colors.carbs.copy(alpha = 0.6f), Offset(entry.x, base + 2.dp.toPx()), Offset(entry.x, layout.plotBottom), 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()))
            )
            drawTriangle(colors.carbs, entry.x, tip = base - 8.dp.toPx(), base = base)
        }
    }

    private fun DrawScope.drawTriangle(color: Color, x: Float, tip: Float, base: Float) = drawPath(
        Path().apply {
            moveTo(x, tip)
            lineTo(x - layout.markerHalfWidth, base)
            lineTo(x + layout.markerHalfWidth, base)
            close()
        }, color
    )

    /** Only whole labels: a cut "14 g" would read as "4 g". */
    private fun DrawScope.drawLabels(colors: GraphColors, shift: Float) {
        fun whole(left: Float, text: TextLayoutResult, y: Float, color: Color, limit: Float = layout.plotWidth) {
            if (left + shift >= 0 && left + shift + text.size.width <= limit) drawText(text, color, Offset(left + shift, y))
        }

        val timeY = layout.axis + 6.dp.toPx()
        for (label in hours) label.text?.let { whole(label.left, it, timeY, colors.quietInk, size.width) }
        whole(nowX - nowLabel.size.width / 2f, nowLabel, timeY, colors.ink, size.width)
        for (label in carbs) label.text?.let { whole(label.left, it, 0f, colors.carbs) }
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

        /** Reserves the same room beside the plot for every forecast, so that the time axis keeps its scale. */
        const val WIDEST_MGDL = 400.0
        const val PLENTY = 1e5f
    }
}

internal fun formatUnits(units: Double): String = "%.2f".format(Locale.getDefault(), units)
internal fun formatGrams(grams: Double): String = "%.0f".format(Locale.getDefault(), grams)
