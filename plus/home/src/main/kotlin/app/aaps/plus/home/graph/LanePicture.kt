package app.aaps.plus.home.graph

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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.homeText

/** One lane, finished like the graph above it. [top] is where its title begins. */
class LanePicture(
    val lane: Lane,
    scale: LaneScale?,
    private val time: TimeScale,
    private val top: Float,
    private val plotWidth: Float,
    now: Long,
    mmol: Boolean,
    words: LaneWords,
    density: Density,
    measure: (String, FontWeight) -> TextLayoutResult
) {

    private val kind = lane.kind
    private val opens = kind == LaneKind.IOB
    private val name = measure(words.name(kind), if (opens) FontWeight.Medium else FontWeight.Normal)

    /** The value of now, so it is left out beside a time gone by. That a lane has no data holds for any time. */
    private val value: TextLayoutResult?
    private val gap = with(density) { 6.dp.toPx() }
    private val chevron = if (opens) name.size.height * 0.75f else 0f
    private val plotTop = top + name.size.height + with(density) { 4.dp.toPx() }
    private val base = plotTop + with(density) { PLOT_HEIGHT.toPx() }

    val bottom: Float = base + with(density) { UNDER_AXIS.toPx() }

    /** Where the title is. Only the lane of insulin on board opens something. */
    val link: Rect? = if (opens) Rect(0f, top, name.size.width + chevron, top + name.size.height) else null

    private val topLabel = scale?.let { measure(words.scale(kind, it.top), FontWeight.Normal) }
    private val bottomLabel = scale?.takeIf { it.base != it.bottom || kind.axis == LaneAxis.Free }?.let { measure(words.scale(kind, it.bottom), FontWeight.Normal) }
    private val baseY = if (scale == null) base else y(scale, scale.base)
    private val dashedBase = kind.axis is LaneAxis.Around
    private val lines: Path
    private val area: Path?
    private val alone: List<Offset>
    private val bars: List<Rect>

    init {
        val factor = kind.factor(mmol)
        val current = lane.at(now)
        val texts = when {
            !lane.hasData || (current == null && !kind.onCard) -> listOf(words.unknown)
            current == null || kind.onCard                     -> emptyList()
            else                                               -> listOf(words.value(kind, current), words.short(kind, current))
        }.map { measure(it, FontWeight.Medium) }
        value = texts.firstOrNull { name.size.width + chevron + gap + it.size.width <= plotWidth }

        val barWidth = with(density) { maxOf(1.dp.toPx(), (time.x(STEP_MS) - time.x(0)) * 0.6f) }
        val runs = if (scale == null) emptyList() else (lane.runs + lane.second).map { run -> run.map { Offset(time.x(it.time), y(scale, it.value * factor)) } }
        bars = if (kind.bars) runs.flatten().map { Rect(it.x - barWidth / 2, minOf(it.y, baseY), it.x + barWidth / 2, maxOf(it.y, baseY)) } else emptyList()
        val drawn = if (kind.bars) emptyList() else runs
        alone = drawn.mapNotNull { it.singleOrNull() }
        lines = Path().apply { for (run in drawn.filter { it.size > 1 }) follow(run) }
        area = if (kind.onCard) Path().apply {
            for (run in drawn.filter { it.size > 1 }) {
                moveTo(run.first().x, baseY)
                for (p in run) lineTo(p.x, p.y)
                lineTo(run.last().x, baseY)
                close()
            }
        } else null
    }

    private fun y(scale: LaneScale, value: Double) = plotTop + scale.depth(value) * (base - plotTop)

    private fun Path.follow(run: List<Offset>) = run.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }

    fun draw(scope: DrawScope, colors: GraphColors, shift: Float, nowX: Float, inspectedX: Float?, live: Boolean) = with(scope) {
        val color = kind.color(colors)
        val hair = 1.dp.toPx()
        clipRect(right = plotWidth, top = plotTop - 2.dp.toPx(), bottom = base + 2.dp.toPx()) {
            translate(left = shift) {
                area?.let { drawPath(it, (if (kind == LaneKind.COB) colors.carbsFill else colors.insulinFill).copy(alpha = 0.5f)) }
                for (bar in bars) drawRect(color, bar.topLeft, Size(bar.width, bar.height))
                drawPath(lines, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                for (point in alone) drawCircle(color, 1.5.dp.toPx(), point)
                drawLine(colors.quietInk, Offset(nowX, plotTop), Offset(nowX, base), hair)
                inspectedX?.let { drawLine(colors.ink, Offset(it, plotTop), Offset(it, base), 1.5.dp.toPx()) }
            }
        }
        drawLine(colors.axis, Offset(0f, baseY), Offset(plotWidth, baseY), hair, pathEffect = if (dashedBase) PathEffect.dashPathEffect(floatArrayOf(hair, 3 * hair)) else null)
        topLabel?.let { drawText(it, colors.quietInk, Offset(size.width - it.size.width, plotTop - it.size.height / 2f)) }
        bottomLabel?.let { drawText(it, colors.quietInk, Offset(size.width - it.size.width, base - it.size.height / 2f)) }

        drawText(name, if (opens) colors.link else colors.ink, Offset(0f, top))
        if (opens) drawChevron(colors.link)
        if (value != null && (live || !lane.hasData)) drawText(value, colors.ink, Offset(name.size.width + chevron + gap, top))
    }

    private fun DrawScope.drawChevron(color: Color) {
        val arm = chevron * 0.25f
        val x = name.size.width + chevron * 0.6f
        val middle = top + name.size.height / 2f
        val path = Path().apply { follow(listOf(Offset(x - arm / 2, middle - arm), Offset(x + arm / 2, middle), Offset(x - arm / 2, middle + arm))) }
        drawPath(path, color, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    private fun LaneKind.color(colors: GraphColors) = when (this) {
        LaneKind.IOB, LaneKind.ACTIVITY, LaneKind.TOTAL_INSULIN -> colors.insulin
        LaneKind.COB                                            -> colors.carbs
        else                                                    -> colors.other
    }

    companion object {

        private val PLOT_HEIGHT = 36.dp

        /** Empty, to the end of a lane. */
        val UNDER_AXIS = 14.dp

        /** Of a whole lane, without the text of its title. */
        val HEIGHT = PLOT_HEIGHT + 6.dp + UNDER_AXIS
        val TITLE_SIZE = 12.sp
    }
}

/** The words on the lanes. [short] is a value without its unit, for where that has no room. */
class LaneWords(
    val unknown: String,
    val name: (LaneKind) -> String,
    val value: (LaneKind, LaneValue) -> String,
    val short: (LaneKind, LaneValue) -> String,
    val scale: (LaneKind, Double) -> String
)
