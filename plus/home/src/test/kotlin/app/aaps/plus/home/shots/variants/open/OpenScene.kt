package app.aaps.plus.home.shots.variants.open

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import app.aaps.plus.home.graph.GraphLayout
import app.aaps.plus.home.graph.GraphWords
import app.aaps.plus.home.graph.LanePicture
import app.aaps.plus.home.graph.PlotPoint
import app.aaps.plus.home.graph.SceneSpec
import app.aaps.plus.home.graph.TimeScale
import app.aaps.plus.home.graph.basalShape
import app.aaps.plus.home.graph.glucoseLines
import app.aaps.plus.home.graph.hourMarks
import app.aaps.plus.home.graph.placeMarkers
import app.aaps.plus.home.graph.targetBands
import app.aaps.plus.home.graph.visibleForecast
import app.aaps.plus.home.graph.zone
import app.aaps.plus.home.homeText

/** The lines of the graph take their gray from the scheme; insulin, carbs, low and high keep their own colors. */
@Composable
internal fun openGraphColors(): GraphColors {
    val scheme = MaterialTheme.colorScheme
    return GraphColors(
        page = scheme.surface,
        ink = scheme.onSurface,
        quietInk = scheme.onSurfaceVariant,
        axis = scheme.outlineVariant,
        grid = quietest,
        limit = scheme.outline,
        target = scheme.surfaceContainerHighest,
        glucose = scheme.onSurface,
        low = clinical.low,
        high = clinical.high,
        forecast = scheme.onSurfaceVariant,
        insulin = clinical.insulin,
        insulinFill = clinical.insulinFill,
        carbs = clinical.carbs,
        carbsFill = clinical.carbsFill,
        other = scheme.onSurfaceVariant,
        link = scheme.onSurfaceVariant
    )
}

/**
 * The present picture with less ink. The plot holds only glucose, target and forecast between two limits. What was eaten and
 * given stands below it in two lines, next to the basal and the time.
 */
internal class OpenScene(private val spec: SceneSpec, words: GraphWords, private val measurer: TextMeasurer) {

    private val density = Density(spec.density, spec.fontScale)
    private val data = spec.data
    private val small = homeText(12.sp)
    private val strong = homeText(12.sp, FontWeight.Medium)
    private val line = lineHeight(density)

    private val limits = listOf(data.lowMark, data.highMark)
    private val limitLabels = limits.map { text(words.glucose(it)) }

    private val layout = with(density) {
        val top = TOP.toPx()
        GraphLayout(
            plotWidth = spec.width - text(words.glucose(WIDEST_MGDL)).size.width - 8.dp.toPx(),
            plotTop = top,
            plotHeight = spec.plotHeight,
            basalTop = top + spec.plotHeight + 2 * line + EVENTS_GAP.toPx(),
            basalHeight = BASAL.toPx(),
            markerHalfWidth = 5.dp.toPx(),
            labelGap = 8.dp.toPx()
        )
    }
    private val carbsY = layout.plotBottom + line / 2
    private val bolusY = carbsY + line
    private val time = TimeScale(data.earliest, spec.range, layout.plotWidth)
    private val scale = GlucoseScale(spec.scaleTop, layout)
    private val nowX = time.x(data.now)
    private val end = data.now + spec.range.future

    private val lanes = buildList {
        var top = with(density) { layout.axis + AXIS_GAP.toPx() + line + LANE_GAP.toPx() }
        data.lanes.forEachIndexed { i, lane ->
            val picture = LanePicture(lane, spec.laneScales[i], time, top, layout.plotWidth, data.now, spec.mmol, words.lanes, density) { it, weight -> text(it, homeText(LanePicture.TITLE_SIZE, weight)) }
            add(picture)
            top = picture.bottom
        }
    }
    val height: Float = lanes.lastOrNull()?.bottom ?: with(density) { layout.axis + AXIS_GAP.toPx() + line }

    private val bands = targetBands(data, time, scale, minHeight = with(density) { 8.dp.toPx() })
    private val glucose = glucoseLines(data, time, scale)
    private val last = data.lastReading?.let { Offset(time.x(it.time), scale.y(it.value)) to data.zone(it.value) }
    private val forecast = data.visibleForecast(end).map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath()

    private val basal = basalShape(data, time, layout)
    private val basalLine = basal.rate.toPath()
    private val profileLine = basal.profile.toPath()
    private val basalFill = Path().apply {
        if (basal.rate.isNotEmpty()) {
            addPath(basalLine)
            lineTo(basal.rate.last().x, layout.axis)
            lineTo(basal.rate.first().x, layout.axis)
            close()
        }
    }

    private val automatic = data.boluses.filter { it.automatic }.map { time.x(it.time) }
    private val boluses = labelled(data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, words.units(it.units)) })
    private val carbs = labelled(data.carbs.map { Triple(it.time, it.grams, words.grams(it.grams)) })
    private val nowLabel = text(words.now, strong)
    private val basalLabel = text(words.basal)
    private val hours = hourLabels(words)

    private class Label(val x: Float, val text: TextLayoutResult?, val left: Float)

    private fun text(text: String, style: TextStyle = small) = measurer.measure(text, style, density = density)

    private fun labelled(entries: List<Triple<Long, Double, String>>) =
        placeMarkers(entries, time, layout, nowX) { text(it, strong).size.width.toFloat() }
            .map { Label(it.x, it.labelLeft?.let { _ -> text(it.label, strong) }, it.labelLeft ?: 0f) }

    private fun hourLabels(words: GraphWords): List<Label> {
        val gap = with(density) { 8.dp.toPx() }
        var free = Float.NEGATIVE_INFINITY
        return hourMarks(data.earliest, end, spec.range.hourMarks, spec.zone, time).map { mark ->
            val text = text(words.clock(mark.time))
            val left = mark.x - text.size.width / 2f
            val right = left + text.size.width
            val clear = left >= free && (right + gap < nowX - nowLabel.size.width / 2f || left - gap > nowX + nowLabel.size.width / 2f)
            if (clear) free = right + gap
            Label(mark.x, text.takeIf { clear }, left)
        }
    }

    fun draw(scope: DrawScope, colors: GraphColors, start: Long) = with(scope) {
        val shift = -time.x(start)
        val hair = 1.dp.toPx()
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) { for (band in bands) drawRect(colors.target, Offset(band.left, band.top), Size(band.right - band.left, band.bottom - band.top)) }
        }
        limits.forEachIndexed { i, value ->
            val y = scale.y(value)
            drawLine(colors.limit, Offset(0f, y), Offset(layout.plotWidth, y), hair, pathEffect = PathEffect.dashPathEffect(floatArrayOf(hair, 4 * hair)))
            drawText(limitLabels[i], colors.quietInk, Offset(size.width - limitLabels[i].size.width, y - limitLabels[i].size.height / 2f))
        }
        clipRect(right = layout.plotWidth, top = -PLENTY, bottom = PLENTY) {
            translate(left = shift) {
                drawLine(colors.grid, Offset(nowX, layout.plotTop), Offset(nowX, layout.axis), hair)
                drawBasal(colors)
                drawPath(forecast, colors.forecast, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))))
                drawGlucose(colors)
            }
        }
        drawLine(colors.axis, Offset(0f, layout.axis), Offset(layout.plotWidth, layout.axis), hair)
        drawEvents(carbs, carbsY, up = true, colors.carbs, shift)
        drawEvents(boluses, bolusY, up = false, colors.insulin, shift)
        val timeY = layout.axis + AXIS_GAP.toPx()
        for (label in hours) label.text?.let { whole(label.left, it, timeY, colors.quietInk, shift, size.width) }
        whole(nowX - nowLabel.size.width / 2f, nowLabel, timeY, colors.ink, shift, size.width)
        if (basal.rate.isNotEmpty()) whole(nowX + 8.dp.toPx(), basalLabel, layout.axis - 4.dp.toPx() - line, colors.quietInk, shift)
        for (lane in lanes) lane.draw(this, colors.copy(quietInk = colors.grid), shift, nowX, inspectedX = null, live = true)
    }

    private fun DrawScope.drawGlucose(colors: GraphColors) {
        for (part in glucose) {
            val color = part.zone.color(colors)
            val alone = part.points.singleOrNull()
            if (alone != null) drawCircle(color, 1.5.dp.toPx(), Offset(alone.x, alone.y))
            else drawPath(part.points.toPath(), color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        last?.let { (center, zone) ->
            drawCircle(if (data.old) colors.limit else colors.page, 8.dp.toPx(), center)
            drawCircle(if (data.old) colors.page else zone.color(colors), 6.dp.toPx(), center)
        }
    }

    private fun DrawScope.drawBasal(colors: GraphColors) {
        drawPath(basalFill, colors.insulinFill)
        drawPath(profileLine, colors.insulin, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))))
        drawPath(basalLine, colors.insulin, style = Stroke(1.5.dp.toPx()))
        for ((from, to) in basal.stopped) drawLine(colors.ink, Offset(from, layout.axis - 1.5.dp.toPx()), Offset(to, layout.axis - 1.5.dp.toPx()), 3.dp.toPx())
        for (x in automatic) drawLine(colors.insulin, Offset(x, layout.axis - 10.dp.toPx()), Offset(x, layout.axis), 2.dp.toPx())
    }

    /** Eaten points up, given points down, as they move glucose. */
    private fun DrawScope.drawEvents(events: List<Label>, y: Float, up: Boolean, color: Color, shift: Float) {
        val half = 4.dp.toPx()
        clipRect(right = layout.plotWidth) {
            for (event in events) {
                val x = event.x + shift
                val tip = if (up) y - half else y + half
                val base = if (up) y + half else y - half
                drawPath(Path().apply {
                    moveTo(x, tip)
                    lineTo(x - layout.markerHalfWidth, base)
                    lineTo(x + layout.markerHalfWidth, base)
                    close()
                }, color)
            }
        }
        for (event in events) event.text?.let { whole(event.left, it, y - it.size.height / 2f, color, shift) }
    }

    /** Only whole labels: a cut "14 g" would read as "4 g". */
    private fun DrawScope.whole(left: Float, text: TextLayoutResult, y: Float, color: Color, shift: Float, limit: Float = layout.plotWidth) {
        if (left + shift >= 0 && left + shift + text.size.width <= limit) drawText(text, color, Offset(left + shift, y))
    }

    private fun GlucoseZone.color(colors: GraphColors) = when (this) {
        GlucoseZone.LOW      -> colors.low
        GlucoseZone.IN_RANGE -> colors.glucose
        GlucoseZone.HIGH     -> colors.high
    }

    private fun List<PlotPoint>.toPath() = Path().also { path -> forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) } }

    companion object {

        private const val WIDEST_MGDL = 180.0
        private const val PLENTY = 1e5f
        private val TOP = 4.dp
        private val EVENTS_GAP = 8.dp
        private val BASAL = 20.dp
        private val AXIS_GAP = 6.dp
        private val LANE_GAP = 4.dp

        private fun lineHeight(density: Density) = with(density) { 16.sp.toPx() }

        /** The height of all but the plot and the lanes, in px. */
        fun aroundPlot(density: Density): Float = with(density) { (TOP + EVENTS_GAP + BASAL + AXIS_GAP + LANE_GAP).toPx() + 3 * lineHeight(density) }
    }
}
