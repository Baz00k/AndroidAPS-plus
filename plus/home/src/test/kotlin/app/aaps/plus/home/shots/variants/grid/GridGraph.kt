package app.aaps.plus.home.shots.variants.grid

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.GlucoseScale
import app.aaps.plus.home.graph.GlucoseZone
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphLayout
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.PlotPoint
import app.aaps.plus.home.graph.TimeScale
import app.aaps.plus.home.graph.basalShape
import app.aaps.plus.home.graph.formatGrams
import app.aaps.plus.home.graph.formatUnits
import app.aaps.plus.home.graph.glucoseLines
import app.aaps.plus.home.graph.hourMarks
import app.aaps.plus.home.graph.placeMarkers
import app.aaps.plus.home.graph.scaleTop
import app.aaps.plus.home.graph.targetBands
import app.aaps.plus.home.graph.visibleForecast
import app.aaps.plus.home.graph.zone
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The graph at rest, for the pictures. It stands on the geometry of the present one: only the drawing is new, so dragging,
 * holding and further lanes can come back by giving this look to GraphScene and LanePicture. In a [calm] one the forecast has
 * its name and figure elsewhere, the carbs stand by the boluses, the limits are dotted and the top of the scale has no label.
 */
@Composable
internal fun GridGraph(data: GraphData, range: GraphRange, mmol: Boolean, room: Dp, calm: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val clinical = clinicalColors
    val look = GraphLook(
        page = scheme.surface, ink = scheme.onSurface, quiet = scheme.onSurfaceVariant, line = scheme.outline.copy(alpha = 0.8f), target = scheme.surfaceContainerHighest, clinical = clinical, calm = calm,
        small = MaterialTheme.typography.bodySmall.steady, strong = MaterialTheme.typography.labelLarge.steady
    )
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val words = GraphTexts(
        now = stringResource(R.string.home_graph_now),
        forecast = stringResource(if (data.forecast.isEmpty()) R.string.home_unknown else R.string.home_graph_forecast),
        basal = stringResource(R.string.home_graph_basal),
        insulinOnBoard = stringResource(R.string.home_lane_iob),
        glucose = { if (it < LOWEST_KNOWN) "<" + profileUtil.fromMgdlToStringInUnits(LOWEST_KNOWN) else profileUtil.fromMgdlToStringInUnits(it) },
        clock = dateUtil::timeString
    )
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val line = look.small.lineDp
    val around = AROUND_PLOT + line * TEXT_LINES
    val fitting = room - around
    val plot = when {
        isLargeText                -> LARGE_TEXT_PLOT
        fitting < COMFORTABLE_PLOT -> (fitting + HIDDEN_LANE + if (calm) 4.dp else 0.dp).coerceIn(SMALLEST_PLOT, COMFORTABLE_PLOT)
        else                       -> fitting
    }
    val height = around + plot
    Spacer(
        Modifier.fillMaxWidth().height(height).drawWithCache {
            val picture = GridGraphPicture(data, range, mmol, look, words, measurer, this, size, line.toPx())
            onDrawBehind { picture.draw(this) }
        }
    )
}

internal class GraphLook(
    val page: Color, val ink: Color, val quiet: Color, val line: Color, val target: Color, val clinical: ClinicalColors, val calm: Boolean, val small: TextStyle, val strong: TextStyle
)

private class GraphTexts(val now: String, val forecast: String, val basal: String, val insulinOnBoard: String, val glucose: (Double) -> String, val clock: (Long) -> String)

private class GridGraphPicture(
    private val data: GraphData, private val range: GraphRange, mmol: Boolean, private val look: GraphLook, private val words: GraphTexts,
    private val measurer: TextMeasurer, private val density: Density, private val size: Size, private val line: Float
) {

    private fun px(dp: Int) = dp * density.density
    private fun text(text: String, style: TextStyle = look.small) = measurer.measure(text, style, softWrap = false, maxLines = 1)

    private val start = data.now - range.past
    private val end = data.now + range.future
    private val top = scaleTop(data, start, end, mmol)
    private val scaleTexts = listOf(data.lowMark, data.highMark, top).map { it to text(words.glucose(it)) }
    private val gutter = maxOf(scaleTexts.maxOf { it.second.size.width }, if (look.calm) 0 else text(words.glucose(WIDEST), look.strong).size.width) + px(8)
    private val laneBase = size.height - px(8)
    private val laneTop = laneBase - px(LANE)
    private val laneTitle = laneTop - line - px(2)
    private val axis = laneTitle - px(8) - line - px(4)
    private val layout = (axis - px(BASAL) - line - px(4)).let { plotBottom ->
        // The carbs stand over the plot, in a calm graph right over the boluses.
        GraphLayout(size.width - gutter, if (look.calm) px(4) else line + px(4), plotBottom - line - px(4), basalTop = axis - px(BASAL), basalHeight = px(BASAL), markerHalfWidth = px(5), labelGap = px(8))
    }
    private val time = TimeScale(data.earliest, range, layout.plotWidth)
    private val scale = GlucoseScale(top, layout)
    private val shift = -time.x(start)
    private val nowX = time.x(data.now)

    private val dots = PathEffect.dashPathEffect(floatArrayOf(0.1f, 5 * density.density))

    fun draw(scope: DrawScope) = with(scope) {
        val hair = 1.dp.toPx()
        inPlot { for (band in targetBands(data, time, scale, minHeight = px(6))) drawRect(look.target, Offset(band.left, band.top), Size(band.right - band.left, band.bottom - band.top)) }
        for ((value, label) in scaleTexts) {
            val y = scale.y(value)
            if (look.calm && value == top) continue
            if (value != top) drawLine(look.line, Offset(0f, y), Offset(layout.plotWidth, y), if (look.calm) 1.5.dp.toPx() else hair, StrokeCap.Round.takeIf { look.calm } ?: StrokeCap.Butt, dots.takeIf { look.calm })
            drawText(label, look.quiet, Offset(size.width - label.size.width, y - label.size.height / 2f))
        }
        drawBasal()
        val nowTop = data.lastReading?.takeIf { !data.old }?.let { scale.y(it.value) } ?: layout.plotTop
        inPlot { drawLine(look.line, Offset(nowX, nowTop), Offset(nowX, axis), hair) }
        drawGlucose()
        drawForecast()
        drawTreatments()
        drawTimes()
        drawInsulinOnBoard()
    }

    private fun DrawScope.inPlot(content: DrawScope.() -> Unit) = clipRect(right = layout.plotWidth) { translate(left = shift, block = content) }

    private fun DrawScope.drawGlucose() = inPlot {
        for (part in glucoseLines(data, time, scale)) {
            val alone = part.points.singleOrNull()
            if (alone != null) drawCircle(part.zone.color, 1.5.dp.toPx(), Offset(alone.x, alone.y))
            else drawPath(part.points.toPath(), part.zone.color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val last = data.lastReading ?: return@inPlot
        val center = Offset(time.x(last.time), scale.y(last.value))
        drawCircle(if (data.old) look.quiet else look.page, 7.dp.toPx(), center)
        drawCircle(if (data.old) look.page else data.zone(last.value).color, 5.dp.toPx(), center)
    }

    private fun DrawScope.drawForecast() {
        val points = data.visibleForecast(end)
        inPlot {
            drawPath(points.map { PlotPoint(time.x(it.time), scale.y(it.value)) }.toPath(), look.quiet, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
        }
        if (look.calm) return
        val name = text(words.forecast)
        drawText(name, look.quiet, Offset(layout.plotWidth - name.size.width, 0f))
        val last = points.lastOrNull() ?: return
        val value = text(words.glucose(last.value), look.strong)
        val y = clearOf(scale.y(last.value), scaleTexts.map { scale.y(it.first) }, distance = line * 1.1f)
        drawText(value, look.ink, Offset(size.width - value.size.width, y - value.size.height / 2f))
    }

    private fun DrawScope.drawBasal() {
        val basal = basalShape(data, time, layout)
        inPlot {
            if (basal.rate.isNotEmpty()) {
                val area = basal.rate.toPath().apply {
                    lineTo(basal.rate.last().x, axis)
                    lineTo(basal.rate.first().x, axis)
                    close()
                }
                drawPath(area, look.clinical.insulinFill)
                drawPath(basal.rate.toPath(), look.clinical.insulin, style = Stroke(1.dp.toPx()))
            }
            for ((from, to) in basal.stopped) drawLine(look.ink, Offset(from, axis - 1.dp.toPx()), Offset(to, axis - 1.dp.toPx()), 2.dp.toPx())
        }
        drawLine(look.line, Offset(0f, axis), Offset(layout.plotWidth, axis), 1.dp.toPx())
        if (basal.rate.isNotEmpty()) text(words.basal).let { drawText(it, look.quiet, Offset(nowX + shift + px(8), axis - px(2) - it.size.height)) }
    }

    /** Carbs point up over the plot, insulin points down into the basal. */
    private fun DrawScope.drawTreatments() {
        fun markers(entries: List<Triple<Long, Double, String>>) = placeMarkers(entries.filter { it.first in start..end }, time, layout, nowX) { text(it, look.small).size.width + if (look.calm) px(4) else 0f }
        val forecastLeft = if (look.calm) layout.plotWidth else layout.plotWidth - text(words.forecast).size.width - px(8)
        val insulin = look.clinical.insulin
        val bolusMiddle = layout.basalTop - px(2) - line / 2
        inPlot {
            for (bolus in data.boluses) if (bolus.automatic) time.x(bolus.time).let { drawLine(insulin, Offset(it, axis - px(6)), Offset(it, axis), 1.5.dp.toPx()) }
        }
        fun draw(entries: List<Triple<Long, Double, String>>, color: Color, middle: Float, up: Boolean) {
            for (marker in markers(entries)) {
                val x = marker.x + shift
                val half = px(4) * if (up) 1 else -1
                drawPath(Path().apply {
                    moveTo(x, middle - half)
                    lineTo(x - px(5), middle + half)
                    lineTo(x + px(5), middle + half)
                    close()
                }, color)
                val label = text(marker.label)
                val left = marker.labelLeft?.plus(shift) ?: continue
                if (left >= 0 && left + label.size.width <= (if (up) forecastLeft else layout.plotWidth)) drawText(label, color, Offset(left, middle - label.size.height / 2f))
            }
        }
        draw(data.carbs.map { Triple(it.time, it.grams, formatGrams(it.grams) + " g") }, look.clinical.carbs, if (look.calm) bolusMiddle - line else line / 2, up = true)
        draw(data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, formatUnits(it.units) + " U") }, insulin, bolusMiddle, up = false)
    }

    private fun DrawScope.drawTimes() {
        val y = axis + px(4)
        val now = text(words.now, look.small.copy(fontWeight = FontWeight.Medium))
        val nowLeft = nowX + shift - now.size.width / 2f
        drawText(now, look.ink, Offset(nowLeft, y))
        var free = 0f
        for (mark in hourMarks(start, end, range.hourMarks, ZoneId.systemDefault(), time)) {
            val label = text(words.clock(mark.time))
            val left = mark.x + shift - label.size.width / 2f
            val right = left + label.size.width
            if (left < free || right > size.width || right + px(8) > nowLeft && left - px(8) < nowLeft + now.size.width) continue
            drawText(label, look.quiet, Offset(left, y))
            free = right + px(8)
        }
    }

    private fun DrawScope.drawInsulinOnBoard() {
        val title = text(words.insulinOnBoard)
        drawText(title, look.quiet, Offset(0f, laneTitle))
        val arm = px(3)
        val chevron = title.size.width + px(8)
        val middle = laneTitle + title.size.height / 2f
        drawPath(listOf(PlotPoint(chevron, middle - arm), PlotPoint(chevron + arm, middle), PlotPoint(chevron, middle + arm)).toPath(), look.quiet, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val shown = data.insulinOnBoard.filter { it.time in start..data.now }
        val most = ceil(shown.maxOfOrNull { it.value } ?: 0.0)
        if (most > 0) {
            fun y(units: Double) = laneBase - (units / most * px(LANE)).toFloat()
            val points = shown.map { PlotPoint(time.x(it.time) + shift, y(it.value)) }
            drawPath(points.toPath().apply {
                lineTo(points.last().x, laneBase)
                lineTo(points.first().x, laneBase)
                close()
            }, look.clinical.insulinFill)
            drawPath(points.toPath(), look.clinical.insulin, style = Stroke(1.5.dp.toPx(), join = StrokeJoin.Round))
            val label = text(formatUnits(most).substringBefore('.') + " U")
            drawText(label, look.quiet, Offset(size.width - label.size.width, laneTop - label.size.height / 2f))
        }
        drawLine(look.line, Offset(0f, laneBase), Offset(layout.plotWidth, laneBase), 1.dp.toPx())
    }

    private val GlucoseZone.color: Color
        get() = when (this) {
            GlucoseZone.LOW      -> look.clinical.low
            GlucoseZone.IN_RANGE -> look.ink
            GlucoseZone.HIGH     -> look.clinical.high
        }

    private fun List<PlotPoint>.toPath() = Path().also { path -> forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) } }
}

private const val WIDEST = 400.0
private const val LOWEST_KNOWN = 40.0
private const val LANE = 36
private const val BASAL = 20

/** The parts of the graph over and under the plot, without their lines of text. */
private val AROUND_PLOT = (4 + 4 + BASAL + 4 + 8 + 2 + LANE + 8).dp
private const val TEXT_LINES = 4
private val SMALLEST_PLOT = 100.dp
private val COMFORTABLE_PLOT = 170.dp

/** Of the lane, what may lie below the edge of a short screen, where the user scrolls to it. */
private val HIDDEN_LANE = 30.dp
private val LARGE_TEXT_PLOT = 200.dp

/** The height nearest to [wanted] that is [distance] clear of all [others]. */
private fun clearOf(wanted: Float, others: List<Float>, distance: Float): Float =
    (listOf(wanted) + others.flatMap { listOf(it - distance, it + distance) })
        .filter { y -> others.all { abs(it - y) >= distance - 0.01f } }
        .minByOrNull { abs(it - wanted) } ?: wanted
