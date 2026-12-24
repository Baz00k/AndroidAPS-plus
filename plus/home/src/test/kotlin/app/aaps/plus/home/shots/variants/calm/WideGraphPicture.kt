package app.aaps.plus.home.shots.variants.calm

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.graph.GlucoseScale
import app.aaps.plus.home.graph.GlucoseZone
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphLayout
import app.aaps.plus.home.graph.GraphPoint
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.Lane
import app.aaps.plus.home.graph.LaneAxis
import app.aaps.plus.home.graph.LaneKind
import app.aaps.plus.home.graph.LaneScale
import app.aaps.plus.home.graph.LaneWords
import app.aaps.plus.home.graph.PlotPoint
import app.aaps.plus.home.graph.STEP_MS
import app.aaps.plus.home.graph.TimeScale
import app.aaps.plus.home.graph.basalShape
import app.aaps.plus.home.graph.extendedShape
import app.aaps.plus.home.graph.factor
import app.aaps.plus.home.graph.formatGrams
import app.aaps.plus.home.graph.formatUnits
import app.aaps.plus.home.graph.glucoseLines
import app.aaps.plus.home.graph.hourMarks
import app.aaps.plus.home.graph.laneScale
import app.aaps.plus.home.graph.placeMarkers
import app.aaps.plus.home.graph.readOut
import app.aaps.plus.home.graph.scaleTop
import app.aaps.plus.home.graph.targetBands
import app.aaps.plus.home.graph.visible
import app.aaps.plus.home.graph.visibleForecast
import app.aaps.plus.home.graph.zone
import app.aaps.plus.home.shots.variants.grid.ClinicalColors
import java.time.ZoneId

internal class WideGraphLook(val page: Color, val ink: Color, val quiet: Color, val line: Color, val target: Color, val clinical: ClinicalColors, val small: TextStyle)

internal class WideGraphWords(val now: String, val basal: String, val glucose: (Double) -> String, val clock: (Long) -> String, val lanes: LaneWords)

/** One view of the graph, from [start] on. The lines reach both edges of the screen, the words keep to its margins. */
internal class WideGraphPicture(
    private val data: GraphData, private val range: GraphRange, private val start: Long, private val inspected: Long?, private val mmol: Boolean, private val look: WideGraphLook,
    private val words: WideGraphWords, private val measurer: TextMeasurer, private val density: Density, private val size: Size, plotHeight: Float, basalHeight: Float,
    /** How much of the line of the times is taken at its right end. */
    private val taken: Float
) {

    private val Dp.px get() = with(density) { this@px.toPx() }
    private fun text(text: String, style: TextStyle = look.small) = measurer.measure(text, style, softWrap = false, maxLines = 1)
    private val strong = look.small.copy(fontWeight = FontWeight.Medium)

    private val line = text("0").size.height.toFloat()
    private val margin = 16.dp.px
    private val end = start + range.span

    private val layout = WideGraphSize.top.px.let { top ->
        GraphLayout(size.width, top, plotHeight, basalTop = top + plotHeight + WideGraphSize.underPlot.px + line * 2 + WideGraphSize.basalGap.px, basalHeight = basalHeight, markerHalfWidth = line * 0.31f, labelGap = line * 0.5f)
    }
    private val axis = layout.axis
    private val carbsMiddle = layout.plotBottom + WideGraphSize.underPlot.px + line / 2
    private val bolusMiddle = carbsMiddle + line
    private val time = TimeScale(data.earliest, range, layout.plotWidth)
    private val shift = -time.x(start)
    private val nowX = time.x(data.now)
    private val scale = GlucoseScale(scaleTop(data, start, end, mmol), layout)

    private fun plotted(points: List<GraphPoint>) = points.map { PlotPoint(time.x(it.time), scale.y(it.value)) }
    private val glucose = glucoseLines(data, time, scale)
    private val forecast = plotted(data.visibleForecast(data.now + range.future))
    private val otherForecasts = data.otherForecasts.map { plotted(data.visible(it.points, data.now + range.future)) }
    private val bloodGlucose = data.bloodGlucose.map { Offset(time.x(it.time), scale.y(it.mgdl)) to it.calibration }

    fun draw(scope: DrawScope) = with(scope) {
        translate(left = shift) { for (band in targetBands(data, time, scale, minHeight = 6.dp.px)) drawRect(look.target, Offset(band.left, band.top), Size(band.right - band.left, band.bottom - band.top)) }
        drawLimits()
        drawBasal()
        val nowTop = data.lastReading?.takeIf { !data.old }?.let { scale.y(it.value) } ?: layout.plotTop
        translate(left = shift) {
            drawLine(look.line, Offset(nowX, nowTop), Offset(nowX, axis), 1.dp.px)
            for (points in otherForecasts) drawPath(points.toPath(), look.line, style = Stroke(2.dp.px, cap = StrokeCap.Round, pathEffect = dots))
            drawPath(forecast.toPath(), look.quiet, style = Stroke(2.dp.px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.px, 4.dp.px))))
            drawGlucose()
            for ((center, calibration) in bloodGlucose) drawBloodGlucose(center, calibration)
        }
        drawTreatments()
        drawTimes()
        var top = axis + (4 + 8).dp.px + line
        for (lane in data.lanes) {
            drawLane(lane, top)
            top += line + WideGraphSize.lane.px
        }
        drawInspected(top)
    }

    private val dots get() = PathEffect.dashPathEffect(floatArrayOf(0.1f, 5.dp.px))

    private fun DrawScope.drawLimits() {
        for (value in listOf(data.lowMark, data.highMark)) {
            val y = scale.y(value)
            drawLine(look.line, Offset(0f, y), Offset(size.width, y), 1.5.dp.px, StrokeCap.Round, dots)
            val label = text(words.glucose(value))
            drawText(label, look.quiet, placeOf(label, y))
        }
    }

    /**
     * On its line at the left edge, or under it, or at the right edge: the first place where it covers no line and no mark. At the
     * right edge the forecast, which changes with every reading, would push it about.
     */
    private fun placeOf(label: TextLayoutResult, y: Float): Offset {
        val heights = listOf(y - line - 1.dp.px, y + 2.dp.px)
        val places = listOf(margin, size.width - margin - label.size.width).flatMap { x -> heights.map { Offset(x, it) } }
        val lines = glucose.map { it.points } + otherForecasts + listOf(forecast)
        return places.firstOrNull { place ->
            val taken = Rect(place, Size(label.size.width.toFloat(), line)).inflate(3.dp.px).translate(-shift, 0f)
            lines.none { it.crosses(taken) } && bloodGlucose.none { (center, _) -> Rect(center, 8.dp.px).overlaps(taken) }
        } ?: places.first()
    }

    private fun List<PlotPoint>.crosses(rect: Rect): Boolean = if (size == 1) rect.contains(Offset(first().x, first().y)) else zipWithNext().any { (a, b) ->
        if (b.x < rect.left || a.x > rect.right) return@any false
        fun at(x: Float) = if (b.x == a.x) a.y else a.y + (b.y - a.y) * ((x.coerceIn(a.x, b.x) - a.x) / (b.x - a.x))
        val (from, to) = listOf(at(rect.left), at(rect.right)).sorted()
        from <= rect.bottom && to >= rect.top
    }

    private fun DrawScope.drawGlucose() {
        for (part in glucose) {
            val alone = part.points.singleOrNull()
            if (alone != null) drawCircle(part.zone.color, 2.dp.px, Offset(alone.x, alone.y))
            else drawPath(part.points.toPath(), part.zone.color, style = Stroke(3.dp.px, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val last = data.lastReading ?: return
        val center = Offset(time.x(last.time), scale.y(last.value))
        drawCircle(if (data.old) look.quiet else look.page, 7.dp.px, center)
        drawCircle(if (data.old) look.page else data.zone(last.value).color, 5.dp.px, center)
    }

    /** A diamond for a finger stick, a square with a cross for a calibration. */
    private fun DrawScope.drawBloodGlucose(center: Offset, calibration: Boolean) {
        val r = 4.5.dp.px
        val shape = Path().apply {
            if (calibration) addRect(Rect(center, r)) else {
                moveTo(center.x, center.y - r * 1.3f)
                lineTo(center.x + r * 1.3f, center.y)
                lineTo(center.x, center.y + r * 1.3f)
                lineTo(center.x - r * 1.3f, center.y)
                close()
            }
        }
        drawPath(shape, look.page, style = Stroke(5.dp.px, join = StrokeJoin.Round))
        drawPath(shape, look.page)
        drawPath(shape, look.ink, style = Stroke(1.5.dp.px, join = StrokeJoin.Round))
        if (calibration) {
            drawLine(look.ink, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.dp.px)
            drawLine(look.ink, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1.dp.px)
        }
    }

    private fun DrawScope.drawBasal() {
        val basal = basalShape(data, time, layout)
        translate(left = shift) {
            if (basal.rate.isNotEmpty()) {
                drawPath(basal.rate.closedAt(axis), look.clinical.insulinFill)
                drawPath(basal.rate.toPath(), look.clinical.insulin, style = Stroke(1.dp.px))
            }
            for ((from, to) in basal.stopped) drawLine(look.ink, Offset(from, axis - 1.dp.px), Offset(to, axis - 1.dp.px), 2.dp.px)
        }
        drawLine(look.line, Offset(0f, axis), Offset(size.width, axis), 1.dp.px)
        if (basal.rate.isNotEmpty()) text(words.basal).let { drawWhole(it, nowX + shift + 8.dp.px, axis - 2.dp.px - line, look.quiet) }
    }

    /** Only whole words: a cut "14 g" would read as "4 g". */
    private fun DrawScope.drawWhole(label: TextLayoutResult, left: Float, top: Float, color: Color) {
        if (left >= EDGE.px && left + label.size.width <= size.width - EDGE.px) drawText(label, color, Offset(left, top))
    }

    /** Carbs point up to glucose, insulin points down into the basal. */
    private fun DrawScope.drawTreatments() {
        val insulin = look.clinical.insulin
        translate(left = shift) {
            for (bolus in data.boluses) if (bolus.automatic) time.x(bolus.time).let { drawLine(insulin, Offset(it, axis - 6.dp.px), Offset(it, axis), 1.5.dp.px) }
            val y = layout.basalTop - 2.dp.px
            for (shape in data.extendedBoluses.map { extendedShape(it, data.now, time) }) {
                drawLine(insulin, Offset(shape.left, y), Offset(shape.given, y), 2.5.dp.px)
                drawLine(insulin, Offset(shape.given, y), Offset(shape.right, y), 2.5.dp.px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.px, 3.dp.px)))
                drawLine(insulin, Offset(shape.right, y - 4.dp.px), Offset(shape.right, y + 1.25.dp.px), 1.5.dp.px)
            }
        }
        fun draw(entries: List<Triple<Long, Double, String>>, color: Color, middle: Float, up: Boolean, hollow: Set<Long> = emptySet()) {
            for (marker in placeMarkers(entries.filter { it.first in start..end }, time, layout, nowX) { text(it).size.width + 4.dp.px }) {
                val x = marker.x + shift
                val half = line * if (up) 0.25f else -0.25f
                val triangle = listOf(PlotPoint(x, middle - half), PlotPoint(x - layout.markerHalfWidth, middle + half), PlotPoint(x + layout.markerHalfWidth, middle + half)).toPath().apply { close() }
                if (hollow.any { time.x(it) == marker.x }) drawPath(triangle, color, style = Stroke(1.5.dp.px, join = StrokeJoin.Round)) else drawPath(triangle, color)
                marker.labelLeft?.let { drawWhole(text(marker.label), it + shift, middle - line / 2, color) }
            }
        }
        draw(data.carbs.map { Triple(it.time, it.grams, formatGrams(it.grams) + " g") }, look.clinical.carbs, carbsMiddle, up = true)
        val boluses = data.boluses.filterNot { it.automatic }.map { Triple(it.time, it.units, formatUnits(it.units) + " U") } + data.extendedBoluses.map { Triple(it.from, it.units, formatUnits(it.units) + " U") }
        draw(boluses, insulin, bolusMiddle, up = false, hollow = data.extendedBoluses.map { it.from }.toSet())
    }

    private fun DrawScope.drawTimes() {
        val y = axis + 4.dp.px
        val now = text(words.now, strong)
        val nowLeft = nowX + shift - now.size.width / 2f
        drawWhole(now, nowLeft, y, look.ink)
        var free = 0f
        for (mark in hourMarks(start, end, range.hourMarks, ZoneId.systemDefault(), time)) {
            val label = text(words.clock(mark.time))
            val left = mark.x + shift - label.size.width / 2f
            val right = left + label.size.width
            if (left < free || right + 8.dp.px > nowLeft && left - 8.dp.px < nowLeft + now.size.width || right > size.width - taken) continue
            drawWhole(label, left, y, look.quiet)
            free = right + 8.dp.px
        }
    }

    /** The scale stands in the line of the title: there the data can never reach it. */
    private fun DrawScope.drawLane(lane: Lane, top: Float) {
        val kind = lane.kind
        val scale = laneScale(lane, start, end, mmol)
        val color = when (kind) {
            LaneKind.IOB, LaneKind.ACTIVITY, LaneKind.TOTAL_INSULIN -> look.clinical.insulin
            LaneKind.COB                                            -> look.clinical.carbs
            else                                                    -> look.quiet
        }
        val title = text(words.lanes.name(kind))
        drawText(title, look.quiet, Offset(margin, top))
        var right = margin + title.size.width
        if (kind == LaneKind.IOB) {
            val arm = line * 0.19f
            val x = right + 8.dp.px
            val middle = top + line / 2
            drawPath(listOf(PlotPoint(x, middle - arm), PlotPoint(x + arm, middle), PlotPoint(x, middle + arm)).toPath(), look.quiet, style = Stroke(1.5.dp.px, cap = StrokeCap.Round, join = StrokeJoin.Round))
            right = x + arm
        }
        val limits = scale?.let { text(it.words(kind)) }
        val limitsLeft = size.width - margin - (limits?.size?.width ?: 0)
        limits?.let { drawText(it, look.quiet, Offset(limitsLeft, top)) }
        valueNow(lane)?.map { text(it, strong) }?.firstOrNull { right + 6.dp.px + it.size.width + 8.dp.px <= limitsLeft }?.let { drawText(it, look.ink, Offset(right + 6.dp.px, top)) }

        val plotTop = top + line + WideGraphSize.laneGap.px
        val height = WideGraphSize.laneHeight.px
        val bottom = plotTop + height
        if (scale == null) return drawLine(look.line, Offset(0f, bottom), Offset(size.width, bottom), 1.dp.px)
        val base = plotTop + scale.depth(scale.base) * height
        val runs = (lane.runs + lane.second).map { run -> run.map { PlotPoint(time.x(it.time), plotTop + scale.depth(it.value * kind.factor(mmol)) * height) } }
        translate(left = shift) {
            if (kind.bars) {
                val width = maxOf(1.dp.px, (time.x(STEP_MS) - time.x(0)) * 0.6f)
                for (p in runs.flatten()) drawRect(color, Offset(p.x - width / 2, minOf(p.y, base)), Size(width, maxOf(p.y, base) - minOf(p.y, base)))
            } else for (run in runs) {
                if (kind.onCard) drawPath(run.closedAt(base), if (kind == LaneKind.COB) color.copy(alpha = 0.16f) else look.clinical.insulinFill)
                drawPath(run.toPath(), color, style = Stroke(1.5.dp.px, join = StrokeJoin.Round))
            }
        }
        drawLine(look.line, Offset(0f, base), Offset(size.width, base), 1.dp.px, pathEffect = if (kind.axis is LaneAxis.Around) PathEffect.dashPathEffect(floatArrayOf(2.dp.px, 3.dp.px)) else null)
    }

    /** With its unit, or without where that has no room. Beside a time gone by the value of now would mislead. */
    private fun valueNow(lane: Lane): List<String>? {
        if (!lane.hasData) return listOf(words.lanes.unknown)
        if (lane.kind.onCard || start != data.now - range.past) return null
        val value = lane.at(data.now) ?: return listOf(words.lanes.unknown)
        return listOf(words.lanes.value(lane.kind, value), words.lanes.short(lane.kind, value))
    }

    private fun LaneScale.words(kind: LaneKind): String {
        val most = words.lanes.scale(kind, top)
        // A sliver under zero does not show.
        return if (bottom <= 0 && -bottom < top * 0.05) most else words.lanes.scale(kind, bottom).substringBefore(' ').removeSuffix("%").trim() + " to " + most
    }

    private fun DrawScope.drawInspected(bottom: Float) {
        val moment = inspected?.let { readOut(data, it) } ?: return
        val x = time.x(moment.time) + shift
        drawLine(look.ink, Offset(x, 0f), Offset(x, axis), 1.5.dp.px)
        var top = axis + (4 + 8).dp.px + line * 2 + WideGraphSize.laneGap.px
        while (top < bottom) {
            drawLine(look.ink, Offset(x, top), Offset(x, top + WideGraphSize.laneHeight.px), 1.5.dp.px)
            top += line + WideGraphSize.lane.px
        }
        val y = scale.y(moment.glucose ?: return)
        drawCircle(look.page, 7.dp.px, Offset(x, y))
        drawCircle(look.ink, 5.dp.px, Offset(x, y))
    }

    private val GlucoseZone.color: Color
        get() = when (this) {
            GlucoseZone.LOW      -> look.clinical.low
            GlucoseZone.IN_RANGE -> look.ink
            GlucoseZone.HIGH     -> look.clinical.high
        }

    private fun List<PlotPoint>.toPath() = Path().also { path -> forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) } }

    private fun List<PlotPoint>.closedAt(base: Float) = toPath().apply {
        lineTo(last().x, base)
        lineTo(first().x, base)
        close()
    }

    private companion object {

        /** The words of a moment may come nearer to the edge than those of the graph itself. */
        val EDGE = 8.dp
    }
}
