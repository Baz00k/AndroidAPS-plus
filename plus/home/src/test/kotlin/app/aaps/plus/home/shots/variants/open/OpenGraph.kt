package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.LeftToRight
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.GraphWords
import app.aaps.plus.home.graph.LanePicture
import app.aaps.plus.home.graph.SceneSpec
import app.aaps.plus.home.graph.formatGrams
import app.aaps.plus.home.graph.formatUnits
import app.aaps.plus.home.graph.laneScale
import app.aaps.plus.home.graph.laneWords
import app.aaps.plus.home.graph.scaleTop
import app.aaps.plus.home.shots.ShotGraph
import java.time.ZoneId

/** The resting state only: dragging and holding stay as in the present graph. [room] is null where the page scrolls. */
@Composable
internal fun OpenGraph(graph: ShotGraph, room: Dp?, modifier: Modifier = Modifier) = LeftToRight {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val data = graph.data
        val lanes = (LanePicture.HEIGHT + with(density) { LanePicture.TITLE_SIZE.toDp() } + LANE_SLACK) * data.lanes.size
        val around = with(density) { OpenScene.aroundPlot(density).toDp() }
        val plot = when {
            room == null                                -> SCROLLED_PLOT
            room - around - lanes >= COMFORTABLE_PLOT   -> room - around - lanes
            // Then the lanes begin where the screen ends, rather than being cut.
            else                                        -> (room - around).coerceAtLeast(COMFORTABLE_PLOT)
        }
        val range = graph.window.range
        val start = graph.window.start(data.now)
        val end = start + range.span
        val spec = with(density) {
            SceneSpec(
                data, range, scaleTop(data, start, end, graph.mmol), graph.mmol, ZoneId.systemDefault(), constraints.maxWidth, plot.toPx(), this.density, fontScale,
                data.lanes.map { laneScale(it, start, end, graph.mmol) }
            )
        }
        val fonts = LocalFontFamilyResolver.current
        val words = words()
        val scene = remember(spec, words) { OpenScene(spec, words, TextMeasurer(fonts, density, LayoutDirection.Ltr)) }
        val colors = openGraphColors()
        Canvas(Modifier.fillMaxWidth().height(with(density) { scene.height.toDp() })) { scene.draw(this, colors, start) }
    }
}

@Composable
private fun words(): GraphWords {
    val resources = LocalResources.current
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    return remember(resources, profileUtil, dateUtil) {
        GraphWords(
            now = resources.getString(R.string.home_graph_now),
            basal = resources.getString(R.string.home_graph_basal),
            glucose = { profileUtil.fromMgdlToStringInUnits(it) },
            forecast = { profileUtil.fromMgdlToStringInUnits(it) },
            clock = dateUtil::timeString,
            units = { resources.getString(R.string.home_graph_units, formatUnits(it)) },
            grams = { resources.getString(R.string.home_graph_grams, formatGrams(it)) },
            lanes = laneWords(resources, profileUtil)
        )
    }
}

/** On the four columns, without a frame: only the chosen range has a shape. */
@Composable
internal fun RangeChoice(window: GraphWindow, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
    for (range in GraphRange.entries) {
        val chosen = range == window.range
        val spoken = stringResource(R.string.home_a11y_graph_range, range.hours)
        Box(
            Modifier.weight(1f).heightIn(min = Grid.touch)
                .selectable(chosen, role = Role.RadioButton) { window.show(range, 0) }
                .semantics { contentDescription = spoken },
            contentAlignment = Alignment.Center
        ) {
            Surface(shape = CircleShape, color = if (chosen) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent) {
                Box(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(vertical = 4.dp), Alignment.Center) {
                    Text(
                        text = stringResource(R.string.home_graph_range, range.hours),
                        style = Type.strong,
                        color = if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private val COMFORTABLE_PLOT = 140.dp
private val SCROLLED_PLOT = 220.dp

/** A lane's title is a line, which is higher than its text size. */
private val LANE_SLACK = 2.dp
