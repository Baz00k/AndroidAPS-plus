package app.aaps.plus.home.shots.variants.finalgraph

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.data.time.T
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.ForecastKind
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.GraphWords
import app.aaps.plus.home.graph.LanePicture
import app.aaps.plus.home.graph.ReadOut
import app.aaps.plus.home.graph.SceneSpec
import app.aaps.plus.home.graph.forecastText
import app.aaps.plus.home.graph.formatGrams
import app.aaps.plus.home.graph.formatUnits
import app.aaps.plus.home.graph.graphColors
import app.aaps.plus.home.graph.laneScale
import app.aaps.plus.home.graph.laneWords
import app.aaps.plus.home.graph.plotHeight
import app.aaps.plus.home.graph.readOut
import app.aaps.plus.home.graph.scaleTop
import app.aaps.plus.home.homeText
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import java.time.ZoneId

/** The present graph with the changes the maintainer chose, as a picture: it can be held and dragged through [window] only. */
@Composable
internal fun FinalGraph(data: GraphData, window: GraphWindow, mmol: Boolean, room: Dp) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
    RangeChoice(window.range, onRange = { window.show(it, data.now) }, Modifier.fillMaxWidth())
    BoxWithConstraints {
        val density = LocalDensity.current
        val colors = graphColors
        val words = graphWords()
        val measurer = rememberTextMeasurer()
        val lane = LanePicture.HEIGHT + with(density) { LanePicture.TITLE_SIZE.toDp() }
        val around = AROUND_PLOT + with(density) { 42.sp.toDp() }
        val plot = if (isBigText) BIG_TEXT_PLOT else plotHeight(room + lane - HEADER_HEIGHT - around, data.lanes.size, lane)
        val start = window.start(data.now)
        val end = start + window.range.span
        val spec = SceneSpec(
            data, window.range, scaleTop(data, start, end, mmol), mmol, ZoneId.systemDefault(), constraints.maxWidth, with(density) { plot.toPx() }, density.density, density.fontScale,
            data.lanes.map { laneScale(it, start, end, mmol) }
        )
        val scene = FinalScene(spec, words, measurer)
        val back = stringResource(R.string.home_graph_back_to_now)
        val backStyle = homeText(12.sp, FontWeight.Medium)
        val taken = if (window.live) 0f else measurer.measure(back, backStyle).size.width + with(density) { (BACK_PADDING * 2 + 6.dp).toPx() }
        Canvas(Modifier.fillMaxWidth().height(with(density) { scene.height.toDp() })) { scene.draw(this, colors, start, window.inspected, window.live, taken) }
        if (!window.live) BackToNow(back, backStyle, window::toPresent, Modifier.align(Alignment.TopEnd).offset(y = with(density) { scene.layout.axis.toDp() } + 2.dp))
        window.inspected?.let { ReadOutPanel(readOut(data, it), words, Modifier.above()) }
    }
}

/** In the row of the times, so that it covers neither data nor the title of the first lane. The real one needs a touch target of 48 dp, reaching up. */
@Composable
private fun BackToNow(text: String, style: TextStyle, onClick: () -> Unit, modifier: Modifier) = Text(
    text = text, style = style, color = MaterialTheme.colorScheme.primary, maxLines = 1,
    modifier = modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(role = Role.Button, onClick = onClick).padding(horizontal = BACK_PADDING, vertical = 5.dp)
)

private fun Modifier.above() = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    layout(placeable.width, 0) { placeable.place(0, -placeable.height) }
}

/** Only the chosen range has a fill. */
@Composable
private fun RangeChoice(chosen: GraphRange, onRange: (GraphRange) -> Unit, modifier: Modifier) = Row(modifier.selectableGroup()) {
    for (range in GraphRange.entries) {
        val selected = range == chosen
        val spoken = stringResource(R.string.home_a11y_graph_range, range.hours)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .weight(1f)
                .height(HEADER_HEIGHT)
                .selectable(selected, interactionSource = null, indication = null, role = Role.RadioButton) { onRange(range) }
                .semantics { contentDescription = spoken }
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 32.dp)
                    .background(if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent, CircleShape)
            ) {
                Text(
                    text = stringResource(R.string.home_graph_range, range.hours),
                    style = if (selected) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
    }
}

@Composable
private fun graphWords(): GraphWords {
    val resources = LocalResources.current
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val mmol = profileUtil.units
    return remember(resources, profileUtil, dateUtil, mmol) {
        GraphWords(
            now = resources.getString(R.string.home_graph_now),
            basal = resources.getString(R.string.home_graph_basal),
            glucose = { profileUtil.fromMgdlToStringInUnits(it) },
            forecast = { mgdl -> forecastText(mgdl) { profileUtil.fromMgdlToStringInUnits(it) } },
            clock = dateUtil::timeString,
            units = { resources.getString(R.string.home_graph_units, formatUnits(it)) },
            grams = { resources.getString(R.string.home_graph_grams, formatGrams(it)) },
            lanes = laneWords(resources, profileUtil)
        )
    }
}

@Composable
private fun ReadOutPanel(moment: ReadOut, words: GraphWords, modifier: Modifier) {
    val unknown = stringResource(R.string.home_unknown)
    val parts = buildList {
        add(stringResource(if (moment.ahead) R.string.home_graph_forecast else R.string.home_graph_glucose) to (moment.glucose?.let(if (moment.ahead) words.forecast else words.glucose) ?: unknown))
        for ((kind, mgdl) in moment.otherForecasts) add(stringResource(kind.label) to words.forecast(mgdl))
        if (!moment.ahead) {
            for (measured in moment.bloodGlucose) add(stringResource(if (measured.calibration) R.string.home_entry_calibration else R.string.home_graph_finger_stick) to words.glucose(measured.mgdl))
            add(stringResource(R.string.home_graph_iob) to (moment.insulinOnBoard?.let(words.units) ?: unknown))
            add(stringResource(R.string.home_graph_cob) to (moment.carbsOnBoard?.let(words.grams) ?: unknown))
            add(stringResource(R.string.home_graph_basal) to (moment.basal?.let { stringResource(R.string.home_graph_rate, formatUnits(it)) } ?: unknown))
            for (bolus in moment.boluses) add(stringResource(if (bolus.automatic) R.string.home_graph_automatic_bolus else R.string.home_graph_bolus) to words.units(bolus.units))
            for (bolus in moment.extendedBoluses) add(stringResource(R.string.home_entry_extended_bolus) to stringResource(R.string.home_graph_over, words.units(bolus.units), duration(bolus.to - bolus.from)))
            for (entry in moment.carbs) add(stringResource(R.string.home_carbs) to words.grams(entry.grams))
            for ((kind, value) in moment.lanes) add(words.lanes.name(kind) to (value?.let { words.lanes.value(kind, it) } ?: unknown))
        }
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 3.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(words.clock(moment.time), style = homeText(16.sp, FontWeight.Medium))
            for ((name, value) in parts) Text(
                text = buildAnnotatedString {
                    append(name)
                    append(' ')
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(value) }
                },
                style = homeText(14.sp)
            )
        }
    }
}

@Composable
private fun duration(ms: Long): String {
    val minutes = T.msecs(ms).mins().toInt()
    return when {
        minutes < 60      -> stringResource(R.string.home_duration_minutes, minutes)
        minutes % 60 == 0 -> stringResource(R.string.home_duration_hours, minutes / 60)
        else              -> stringResource(R.string.home_duration_hours_minutes, minutes / 60, minutes % 60)
    }
}

private val ForecastKind.label: Int
    get() = when (this) {
        ForecastKind.CARBS            -> R.string.home_forecast_carbs
        ForecastKind.FASTER_CARBS     -> R.string.home_forecast_faster_carbs
        ForecastKind.UNANNOUNCED_MEAL -> R.string.home_forecast_unannounced
        ForecastKind.INSULIN_ONLY     -> R.string.home_forecast_insulin
        ForecastKind.ZERO_BASAL       -> R.string.home_forecast_zero_basal
    }

private val HEADER_HEIGHT = 48.dp
private val BIG_TEXT_PLOT = 200.dp
private val BACK_PADDING = 12.dp

/** The parts of the graph over and under the plot, without their three and a half lines of text. */
private val AROUND_PLOT = 46.dp
