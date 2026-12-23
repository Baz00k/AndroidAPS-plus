package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.GraphColors
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.LanePicture
import app.aaps.plus.home.graph.laneWords
import app.aaps.plus.home.graph.plotHeight
import app.aaps.plus.home.isBigText

/** The time ranges and the graph under them. [room] is what the rows leave of the screen; the plot takes what is left of it. */
@Composable
internal fun ListGraph(data: GraphData, window: GraphWindow, mmol: Boolean, room: Dp, width: Dp, modifier: Modifier) = Column(modifier) {
    val density = LocalDensity.current
    val textHeight = with(density) { GRAPH_TEXT_LINE.toDp() }
    val laneHeight = LanePicture.HEIGHT - LANE_END + textHeight
    val plot = if (isBigText) BIG_TEXT_PLOT else plotHeight(room - RANGES - AROUND_PLOT - textHeight * 3, data.lanes.size, laneHeight)
    RangeChoice(window.range) { window.show(it, data.now) }

    val colors = graphColors()
    val resources = LocalResources.current
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val picture = remember(data, window.range, window.start(data.now), plot, width, density) {
        with(density) {
            GraphPicture(
                data, window.range, window.start(data.now), mmol, width.toPx(), plot.toPx(), density, measurer,
                GraphText(
                    now = resources.getString(R.string.home_graph_now),
                    basal = resources.getString(R.string.home_graph_basal),
                    forecast = resources.getString(if (data.forecast.isEmpty()) R.string.home_graph_no_forecast else R.string.home_graph_forecast),
                    glucose = { profileUtil.fromMgdlToStringInUnits(it) },
                    clock = dateUtil::timeString,
                    units = { resources.getString(R.string.home_graph_units, "%.2f".format(it)) },
                    grams = { resources.getString(R.string.home_graph_grams, "%.0f".format(it)) },
                    lanes = laneWords(resources, profileUtil)
                )
            )
        }
    }
    val drag = rememberScrollableState { delta -> -picture.time.x(picture.time.origin + window.moveBy(-picture.time.ms(delta), data.now)) }
    Canvas(Modifier.fillMaxWidth().height(with(density) { picture.height.toDp() }).scrollable(drag, Orientation.Horizontal)) { picture.draw(this, colors, window.live) }
}

/**
 * Four equal places over the width of the graph. Only the chosen one has a ground, so that this does not read as one more row.
 * The target is 48 dp high: it reaches 8 dp over and under the drawn button, there into the line of the carbs, which takes no taps.
 */
@Composable
private fun RangeChoice(chosen: GraphRange, onRange: (GraphRange) -> Unit) = Row(
    Modifier.fillMaxWidth().layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height - 6.dp.roundToPx()) { placeable.place(0, 0) }
    }.zIndex(1f).selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(INNER_GAP)
) {
    val scheme = MaterialTheme.colorScheme
    for (range in GraphRange.entries) {
        val selected = range == chosen
        Box(Modifier.weight(1f).selectable(selected, interactionSource = null, indication = null, role = Role.RadioButton) { onRange(range) }.heightIn(min = 48.dp).padding(vertical = 8.dp)) {
            Surface(shape = CircleShape, color = if (selected) scheme.surfaceContainerHighest else Color.Transparent, contentColor = if (selected) scheme.onSurface else scheme.onSurfaceVariant) {
                Box(Modifier.fillMaxWidth().heightIn(min = 32.dp), Alignment.Center) { Text(stringResource(R.string.home_graph_range, range.hours), style = quietText, maxLines = 1) }
            }
        }
    }
}

/** Glucose and forecast in ink, insulin in the one series color. */
@Composable
private fun graphColors(): GraphColors {
    val scheme = MaterialTheme.colorScheme
    val clinical = clinicalColors
    return GraphColors(
        page = scheme.surface,
        ink = scheme.onSurface,
        quietInk = scheme.onSurfaceVariant,
        axis = lerp(scheme.outline, scheme.onSurfaceVariant, 0.5f),
        grid = scheme.surfaceContainer,
        limit = scheme.outlineVariant,
        target = scheme.outlineVariant.copy(alpha = 0.6f),
        glucose = scheme.onSurface,
        low = clinical.low,
        high = clinical.high,
        forecast = scheme.onSurfaceVariant,
        insulin = clinical.insulin,
        insulinFill = clinical.insulinFill,
        carbs = scheme.onSurfaceVariant,
        carbsFill = scheme.surfaceContainerHighest,
        other = scheme.onSurfaceVariant,
        link = scheme.onSurfaceVariant
    )
}

private val RANGES = 42.dp
private val BIG_TEXT_PLOT = 200.dp

/** The text of the graph is 12 sp with a line of 1.15. */
private val GRAPH_TEXT_LINE = 14.sp

/** What a lane keeps free under itself for the next one. The bar begins there. */
private val LANE_END = 10.dp
