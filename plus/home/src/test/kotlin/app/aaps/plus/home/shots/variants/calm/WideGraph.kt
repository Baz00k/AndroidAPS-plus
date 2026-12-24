package app.aaps.plus.home.shots.variants.calm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.laneWords
import app.aaps.plus.home.graph.readOut
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.clinicalColors
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.lineDp
import app.aaps.plus.home.shots.variants.grid.steady

/**
 * The graph over the whole width of the screen. [room] is the height left for it. The plot grows into that; further lanes take
 * their height from it as long as it stays comfortable, and then go on below, where the user scrolls to them.
 */
@Composable
internal fun WideGraph(data: GraphData, window: GraphWindow, mmol: Boolean, room: Dp) {
    val scheme = MaterialTheme.colorScheme
    val look = WideGraphLook(
        page = scheme.surface, ink = scheme.onSurface, quiet = scheme.onSurfaceVariant, line = scheme.outline.copy(alpha = 0.8f), target = scheme.surfaceContainerHighest,
        clinical = clinicalColors, small = MaterialTheme.typography.bodySmall.steady
    )
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val words = WideGraphWords(
        now = stringResource(R.string.home_graph_now),
        basal = stringResource(R.string.home_graph_basal),
        glucose = profileUtil::fromMgdlToStringInUnits,
        clock = dateUtil::timeString,
        lanes = laneWords(LocalResources.current, profileUtil)
    )
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val line = look.small.lineDp
    // As high as its name, which would otherwise reach into the bar of an extended bolus.
    val basal = maxOf(20.dp, line)
    val lane = line + WideGraphSize.lane
    val around = WideGraphSize.aroundPlot + basal + line * WideGraphSize.TEXT_LINES
    val besideAll = room - around - lane * data.lanes.size
    val plot = when {
        isLargeText                             -> WideGraphSize.largeTextPlot
        besideAll >= WideGraphSize.comfortable  -> besideAll.coerceAtMost(WideGraphSize.highest)
        else                                    -> (room - around - lane + WideGraphSize.hiddenLane).coerceIn(WideGraphSize.smallest, WideGraphSize.comfortable)
    }
    val start = window.start(data.now)
    val inspected = window.inspected
    val back = stringResource(R.string.home_graph_back_to_now)
    val backStyle = labelStyle.copy(fontWeight = FontWeight.Medium)
    val backHeight = labelStyle.lineDp + 8.dp
    Box(Modifier.fillMaxWidth()) {
        Spacer(
            Modifier.fillMaxWidth().height(around + plot + lane * data.lanes.size).drawWithCache {
                val taken = if (window.live) 0f else measurer.measure(back, backStyle).size.width + (backHeight + 24.dp + GridSize.margin).toPx()
                val picture = WideGraphPicture(data, window.range, start, inspected, mmol, look, words, measurer, this, size, plot.toPx(), basal.toPx(), taken)
                onDrawBehind { picture.draw(this) }
            }
        )
        if (!window.live) BackToNow(back, backStyle, backHeight, window::toPresent, Modifier.align(Alignment.TopEnd).offset(y = WideGraphSize.aboveTimes + basal + line * 2 + plot - (48.dp - backHeight).coerceAtLeast(0.dp) / 2).padding(end = GridSize.margin))
        if (inspected != null) ReadOutPanel(readOut(data, inspected), words, Modifier.padding(horizontal = GridSize.margin).above(8.dp))
    }
}

/** In the line of the times, so that it covers nothing of the graph. Its touch target of 48 dp is larger than what shows. */
@Composable
private fun BackToNow(text: String, style: TextStyle, height: Dp, onClick: () -> Unit, modifier: Modifier) = Surface(
    onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.primary, modifier = modifier
) {
    Row(Modifier.height(height).padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = style, maxLines = 1)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(labelStyle.lineDp))
    }
}

/** Places it over what lies above, where the finger never covers it, and takes no height. */
private fun Modifier.above(gap: Dp) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    layout(placeable.width, 0) { placeable.place(0, -placeable.height - gap.roundToPx()) }
}

internal object WideGraphSize {

    val top = 4.dp
    val underPlot = 4.dp
    val basalGap = 4.dp

    /** From the top of the graph to the times, without the plot, the basal and the two lines of carbs and boluses. */
    val aboveTimes = top + underPlot + basalGap + 1.dp
    val aroundPlot = top + underPlot + basalGap + 4.dp + 8.dp
    const val TEXT_LINES = 3

    val laneGap = 2.dp
    val laneHeight = 36.dp
    val laneAfter = 6.dp

    /** Without the line of its title. */
    val lane = laneGap + laneHeight + laneAfter

    val smallest = 100.dp
    val comfortable = 170.dp
    val highest = 300.dp
    val largeTextPlot = 200.dp

    /** Of the first lane, what may lie below the edge of a short screen, where the user scrolls to it. */
    val hiddenLane = 36.dp
}
