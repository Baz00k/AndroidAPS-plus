package app.aaps.plus.home.shots.variants.list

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
import app.aaps.plus.home.graph.GlucoseScale
import app.aaps.plus.home.graph.GlucoseZone
import app.aaps.plus.home.graph.GraphColors
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphLayout
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.LanePicture
import app.aaps.plus.home.graph.LaneWords
import app.aaps.plus.home.graph.PlotPoint
import app.aaps.plus.home.graph.TimeScale
import app.aaps.plus.home.graph.basalShape
import app.aaps.plus.home.graph.clearOf
import app.aaps.plus.home.graph.glucoseLines
import app.aaps.plus.home.graph.hourMarks
import app.aaps.plus.home.graph.laneScale
import app.aaps.plus.home.graph.placeMarkers
import app.aaps.plus.home.graph.scaleTop
import app.aaps.plus.home.graph.targetBands
import app.aaps.plus.home.graph.visibleForecast
import app.aaps.plus.home.graph.zone
import app.aaps.plus.home.homeText
import java.time.ZoneId

/** Over and under the plot, without the three lines of text there. */
internal val AROUND_PLOT = 44.dp

internal class GraphText(
    val now: String,
    val basal: String,
    val forecast: String,
    val glucose: (mgdl: Double) -> String,
    val clock: (time: Long) -> String,
    val units: (Double) -> String,
    val grams: (Double) -> String,
    val lanes: LaneWords
)

/**
 * The present graph with less ink: the range is a band and not two lines, nothing has an outline, and color is left to insulin
 * and to glucose out of range. Its geometry is the present one. Finger sticks, extended boluses and the other forecasts are not in it.
 */
@Suppress("LongParameterList")
internal class GraphPicture(
    private val data: GraphData, range: GraphRange, private val start: Long, mmol: Boolean, width: Float, plotHeight: Float,
    private val density: Density, private val measurer: TextMeasurer, private val words: GraphText
) {

    private val end = start + range.span
    private val top = scaleTop(data, start, end, mmol)
    private val line = text("0").size.height.toFloat()
    private val limits = listOf(data.highMark, data.lowMark).map { it to text(words.glucose(it)) }
    private val forecast = data.visibleForecast(data.now + range.future)
    private val forecastEnd = forecast.lastOrNull()?.let { text(outOfScale(it.value), strong) }

    private val layout = with(density) {
        // As wide for every value, so that the time axis keeps its scale.
        val gutter = maxOf(text(words.glucose(WIDEST_MGDL), strong).size.width, limits.maxOf { it.second.size.width }) + 8.dp.toPx()
        val plotTop = line + 4.dp.toPx()
        GraphLayout(
            plotWidth = width - gutter,
            plotTop = plotTop,
            plotHeight = plotHeight,
            basalTop = plotTop + plotHeight + 6.dp.toPx() + line,
            basalHeight = 24.dp.toPx(),
            markerHalfWidth = 5.dp.toPx(),
            labelGap = 8.dp.toPx()
        )
    }
    val time = TimeScale(data.earliest, range, layout.plotWidth)
    private val scale = GlucoseScale(top, layout)
    private val hourY = with(density) { layout.axis + 4.dp.toPx() }
    private val lanes = buildList {
        var laneTop = hourY + line + with(density) { 6.dp.toPx() }
        for (lane in data.lanes) add(
            LanePicture(lane, laneScale(lane, start, end, mmol), time, laneTop, layout.plotWidth, data.now, mmol, words.lanes, density) { it, _ -> text(it) }.also { laneTop = it.bottom }
        )
    }
    val height: Float = lanes.lastOrNull()?.let { it.bottom - with(density) { 10.dp.toPx() } } ?: (hourY + line)

    private val nowX = time.x(data.now)
    private val bands = targetBands(data, time, scale, minHeight = with(density) { 6.dp.toPx() })
    private val glucose = glucoseLines(data, time, scale)
    private val basal = basalShape(data, time, layout)
    private val hours = hourMarks(data.earliest, end, range.hourMarks, ZoneId.systemDefault(), time)
    private val carbs = placeMarkers(data.carbs.map { Triple(it.time, it.grams, words.grams(it.grams)) }, time, layout, nowX) { text(it).size.width.toFloat() }
    private val boluses = placeMarkers(data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, words.units(it.units)) }, time, layout, nowX) { text(it).size.width.toFloat() }

    private fun text(text: String, style: TextStyle = small) = measurer.measure(text, style, density = density)

    /** Beyond these a loop's forecast only says "or lower" and "or higher". */
    private fun outOfScale(mgdl: Double) = when {
        mgdl < LOWEST_KNOWN -> "<" + words.glucose(LOWEST_KNOWN)
        mgdl > WIDEST_MGDL  -> ">" + words.glucose(WIDEST_MGDL)
        else                -> words.glucose(mgdl)
    }

    fun draw(scope: DrawScope, colors: GraphColors, live: Boolean) = with(scope) {
        val shift = -time.x(start)
        val high = scale.y(data.highMark)
        val low = scale.y(data.lowMark)
        drawRect(colors.grid, Offset(0f, high), Size(layout.plotWidth, low - high))
        for ((mark, label) in limits) drawText(label, colors.quietInk, Offset(size.width - label.size.width, scale.y(mark) - label.size.height / 2f))
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) {
                for (band in bands) drawRect(colors.target, Offset(band.left, band.top), Size(band.right - band.left, band.bottom - band.top))
                drawBasal(colors)
                drawLine(colors.axis, Offset(nowX, line + 2.dp.toPx()), Offset(nowX, layout.axis), 1.dp.toPx())
                drawForecast(colors)
                drawGlucose(colors)
                val carbsBase = line / 2 + 4.dp.toPx()
                for (entry in carbs) drawTriangle(colors.carbs, entry.x, tip = carbsBase - 8.dp.toPx(), base = carbsBase)
                val bolusTip = layout.basalTop - 2.dp.toPx()
                for (bolus in boluses) drawTriangle(colors.insulin, bolus.x, tip = bolusTip, base = bolusTip - 8.dp.toPx())
            }
        }
        drawLabels(colors, shift, live)
        for (lane in lanes) lane.draw(this, colors.copy(quietInk = colors.axis, axis = colors.limit), shift, nowX, inspectedX = null, live = live)
    }

    private fun DrawScope.drawGlucose(colors: GraphColors) {
        for (part in glucose) {
            val color = part.zone.color(colors)
            val alone = part.points.singleOrNull()
            if (alone != null) drawCircle(color, 1.5.dp.toPx(), Offset(alone.x, alone.y))
            else drawPath(part.points.toPath(), color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val last = data.lastReading ?: return
        val center = Offset(time.x(last.time), scale.y(last.value))
        drawCircle(colors.page, 8.dp.toPx(), center)
        if (data.old) drawCircle(colors.quietInk, 5.dp.toPx(), center, style = Stroke(2.dp.toPx())) else drawCircle(data.zone(last.value).color(colors), 6.dp.toPx(), center)
    }

    private fun DrawScope.drawForecast(colors: GraphColors) = drawPath(
        forecast.map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath(), colors.forecast,
        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx())))
    )

    private fun DrawScope.drawBasal(colors: GraphColors) {
        if (basal.rate.isNotEmpty()) {
            val fill = basal.rate.toPath().apply {
                lineTo(basal.rate.last().x, layout.axis)
                lineTo(basal.rate.first().x, layout.axis)
                close()
            }
            drawPath(fill, colors.insulinFill)
        }
        for ((from, to) in basal.stopped) drawLine(colors.ink, Offset(from, layout.axis - 1.dp.toPx()), Offset(to, layout.axis - 1.dp.toPx()), 2.dp.toPx())
        for (bolus in data.boluses) if (bolus.automatic) {
            val x = time.x(bolus.time)
            drawLine(colors.insulin, Offset(x, layout.axis - 10.dp.toPx()), Offset(x, layout.axis), 2.dp.toPx())
        }
    }

    /** Only whole labels: a cut "14 g" would read as "4 g". */
    private fun DrawScope.drawLabels(colors: GraphColors, shift: Float, live: Boolean) {
        fun whole(text: TextLayoutResult, left: Float, y: Float, color: Color, limit: Float = layout.plotWidth) {
            if (left + shift >= 0 && left + shift + text.size.width <= limit) drawText(text, color, Offset(left + shift, y))
        }

        val now = text(words.now)
        val gap = 6.dp.toPx()
        whole(now, nowX - now.size.width / 2f, hourY, colors.ink, size.width)
        for (mark in hours) {
            val hour = text(words.clock(mark.time))
            val clear = hour.size.width / 2f + now.size.width / 2f + gap
            if (mark.x !in nowX - clear..nowX + clear) whole(hour, mark.x - hour.size.width / 2f, hourY, colors.quietInk, size.width)
        }
        for (entry in carbs) entry.labelLeft?.let { whole(text(entry.label), it, 0f, colors.quietInk) }
        for (bolus in boluses) bolus.labelLeft?.let { whole(text(bolus.label), it, layout.basalTop - 6.dp.toPx() - line / 2, colors.insulin) }
        if (data.basal.points.isNotEmpty()) whole(text(words.basal), nowX + gap, layout.axis - line, colors.quietInk)
        whole(text(words.forecast), nowX + gap, 0f, colors.quietInk, size.width)
        val last = forecast.lastOrNull()
        if (live && forecastEnd != null && last != null) {
            val y = clearOf(scale.y(last.value), limits.map { scale.y(it.first) }, distance = line * 1.1f)
            drawText(forecastEnd, colors.ink, Offset(size.width - forecastEnd.size.width, y - forecastEnd.size.height / 2f))
        }
    }

    private fun DrawScope.drawTriangle(color: Color, x: Float, tip: Float, base: Float) = drawPath(
        listOf(PlotPoint(x, tip), PlotPoint(x - layout.markerHalfWidth, base), PlotPoint(x + layout.markerHalfWidth, base)).toPath().apply { close() }, color
    )

    private fun GlucoseZone.color(colors: GraphColors) = when (this) {
        GlucoseZone.LOW      -> colors.low
        GlucoseZone.IN_RANGE -> colors.glucose
        GlucoseZone.HIGH     -> colors.high
    }

    private fun List<PlotPoint>.toPath() = Path().also { path -> forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) } }

    private companion object {

        val small = homeText(12.sp)
        val strong = homeText(14.sp, FontWeight.Medium)
        const val LOWEST_KNOWN = 40.0
        const val WIDEST_MGDL = 400.0
        const val PLENTY = 1e5f
    }
}
