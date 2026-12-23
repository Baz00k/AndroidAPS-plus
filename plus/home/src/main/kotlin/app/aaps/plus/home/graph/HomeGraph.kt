package app.aaps.plus.home.graph

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.time.T
import app.aaps.core.ui.compose.LeftToRight
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.R
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.homeText
import app.aaps.plus.home.isBigText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * [room] is the height left for the graph on the screen, without that of one lane. The plot grows into it. Further lanes
 * take their height from the plot as long as that stays comfortable; then they go on below, where the user scrolls to them.
 */
@Composable
fun HomeGraph(viewModel: HomeGraphViewModel, room: Dp, onInteraction: () -> Unit, onInsulinOnBoard: () -> Unit, modifier: Modifier = Modifier) {
    val data by viewModel.data.collectAsStateWithLifecycle()
    val window = remember { GraphWindow(viewModel.storedRange) }
    // Whoever comes back wants to know how things are now, not where they left the graph.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { window.toPresent() }
    HomeGraph(
        data = data,
        window = window,
        mmol = viewModel.mmol,
        room = room,
        firstScene = viewModel.scene,
        onScene = { viewModel.scene = it },
        onRange = viewModel::storeRange,
        onInteraction = onInteraction,
        onInsulinOnBoard = onInsulinOnBoard,
        modifier = modifier
    )
}

@Composable
@Suppress("LongParameterList")
internal fun HomeGraph(
    data: GraphData?,
    window: GraphWindow,
    mmol: Boolean,
    room: Dp,
    firstScene: GraphScene?,
    onScene: (GraphScene) -> Unit,
    onRange: (GraphRange) -> Unit,
    onInteraction: () -> Unit,
    onInsulinOnBoard: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val current = data ?: firstScene?.spec?.data
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        BoxWithConstraints {
            GraphHeader(
                hasForecast = current?.forecast?.isNotEmpty() == true,
                // On a small phone the key would push the ranges to a line of their own. Holding the graph names the forecasts.
                hasOthers = current?.otherForecasts?.isNotEmpty() == true && (isBigText || maxWidth >= 360.dp),
                window = window,
                onRange = {
                    window.show(it, current?.now ?: 0)
                    onRange(it)
                    onInteraction()
                }
            )
        }
        LeftToRight {
            BoxWithConstraints {
                val laneHeight = LanePicture.HEIGHT + with(LocalDensity.current) { LanePicture.TITLE_SIZE.toDp() }
                val around = AROUND_PLOT + with(LocalDensity.current) { 36.sp.toDp() }
                val plotHeight = when {
                    isBigText    -> BIG_TEXT_PLOT
                    room == 0.dp -> COMFORTABLE_PLOT
                    else         -> plotHeight(room + laneHeight - HEADER_HEIGHT - around, current?.lanes?.size ?: 1, laneHeight)
                }
                GraphPlot(data, window, mmol, constraints.maxWidth, plotHeight, firstScene, onScene, onInteraction, onInsulinOnBoard)
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun GraphPlot(
    data: GraphData?,
    window: GraphWindow,
    mmol: Boolean,
    width: Int,
    plotHeight: Dp,
    firstScene: GraphScene?,
    onScene: (GraphScene) -> Unit,
    onInteraction: () -> Unit,
    onInsulinOnBoard: () -> Unit
) {
    val density = LocalDensity.current
    val colors = graphColors
    val fonts = LocalFontFamilyResolver.current
    val words = graphWords()
    val plotPx = with(density) { plotHeight.toPx() }

    val sceneState = remember(width, density, plotPx, mmol) {
        mutableStateOf(firstScene?.takeIf { it.spec.fits(width, plotPx, density, mmol) && it.spec.range == window.range })
    }
    var scene by sceneState
    val newest by rememberUpdatedState(data)
    LaunchedEffect(sceneState, words) {
        snapshotFlow { newest?.let { Triple(it, window.range, window.start(it.now)) } }.filterNotNull().conflate().collect { (data, range, start) ->
            val made = withContext(Dispatchers.Default) {
                val end = start + range.span
                val spec = SceneSpec(
                    data, range, scaleTop(data, start, end, mmol), mmol, ZoneId.systemDefault(), width, plotPx, density.density, density.fontScale,
                    data.lanes.map { laneScale(it, start, end, mmol) }
                )
                if (spec == scene?.spec) null else GraphScene(spec, words, TextMeasurer(fonts, density, LayoutDirection.Ltr))
            } ?: return@collect
            scene = made
            onScene(made)
        }
    }

    val interactions = remember { MutableInteractionSource() }
    val interacted by rememberUpdatedState(onInteraction)
    LaunchedEffect(interactions) { interactions.interactions.collect { if (it is DragInteraction.Start) interacted() } }
    val haptics = LocalHapticFeedback.current
    val drag = rememberScrollableState { delta ->
        val shown = scene ?: return@rememberScrollableState 0f
        val moved = window.moveBy(-shown.time.ms(delta), shown.spec.data.now)
        -(shown.time.x(shown.time.origin + moved))
    }
    val shown = scene
    val resources = LocalResources.current
    // The gestures belong to the box, so that they also start on the link that lies on the picture.
    Box(
        Modifier
            .scrollable(drag, Orientation.Horizontal, interactionSource = interactions)
            .pointerInput(window, sceneState) {
                fun inspect(at: Offset) {
                    val now = scene ?: return
                    val start = window.start(now.spec.data.now)
                    val x = at.x.coerceIn(0f, now.layout.plotWidth)
                    window.inspected = readOut(now.spec.data, now.time.time(x + now.time.x(start))).time
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        inspect(it)
                    },
                    onDragEnd = { window.inspected = null },
                    onDragCancel = { window.inspected = null },
                    onDrag = { change, _ -> inspect(change.position) }
                )
            }
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(shown?.let { with(density) { it.height.toDp() } } ?: (plotHeight + AROUND_PLOT + with(density) { 36.sp.toDp() }))
                .semantics { contentDescription = resources.summary(scene?.spec?.data, window, words) }
        ) {
            val picture = scene ?: return@Canvas
            // The picture's own range: for a frame after a change it is not yet the chosen one.
            val now = picture.spec.data.now
            picture.draw(this, colors, start = if (window.live) now - picture.spec.range.past else window.start(now), window.inspected, window.live)
        }
        shown?.lanes?.firstNotNullOfOrNull { it.link }?.let { link ->
            // Letting go after holding the graph is no tap.
            InsulinLink(link, density) { if (window.inspected == null) onInsulinOnBoard() }
        }
        val moment = window.inspected
        if (moment != null && shown != null) Popup(popupPositionProvider = AbovePlot) { ReadOutPanel(readOut(shown.spec.data, moment), words) }
    }
}

/** [title] is drawn by the picture. This is what the finger and a screen reader find there. */
@Composable
private fun InsulinLink(title: Rect, density: Density, onClick: () -> Unit) {
    val spoken = stringResource(R.string.home_a11y_insulin_details)
    with(density) {
        Box(
            Modifier
                .offset(y = title.center.y.toDp() - LINK_HEIGHT / 2)
                .size(maxOf(LINK_HEIGHT, title.right.toDp() + 16.dp), LINK_HEIGHT)
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = spoken }
        )
    }
}

/**
 * Of the [room] for the plot and all lanes. All lanes fit if that leaves the plot a comfortable height. Otherwise it is
 * comfortable, or on a small phone as much less as the title of the first lane needs to be seen.
 */
internal fun plotHeight(room: Dp, lanes: Int, laneHeight: Dp): Dp {
    val besideAll = room - laneHeight * lanes
    if (besideAll >= COMFORTABLE_PLOT) return besideAll.coerceAtMost(MAX_PLOT)
    val besideTitle = if (lanes == 0) room else room - laneHeight + HIDDEN_LANE
    return besideTitle.coerceIn(MIN_PLOT, COMFORTABLE_PLOT)
}

/** Above the plot, so that the finger never covers it, and as wide as the screen. */
private object AbovePlot : PopupPositionProvider {

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset(0, (anchorBounds.top - popupContentSize.height).coerceAtLeast(0))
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
            forecast = { mgdl ->
                when {
                    mgdl < LOWEST_KNOWN  -> "<" + profileUtil.fromMgdlToStringInUnits(LOWEST_KNOWN)
                    mgdl > HIGHEST_KNOWN -> ">" + profileUtil.fromMgdlToStringInUnits(HIGHEST_KNOWN)
                    else                 -> profileUtil.fromMgdlToStringInUnits(mgdl)
                }
            },
            clock = dateUtil::timeString,
            units = { resources.getString(R.string.home_graph_units, formatUnits(it)) },
            grams = { resources.getString(R.string.home_graph_grams, formatGrams(it)) },
            lanes = laneWords(resources, profileUtil)
        )
    }
}

@Composable
private fun GraphHeader(hasForecast: Boolean, hasOthers: Boolean, window: GraphWindow, onRange: (GraphRange) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        if (window.live) ForecastKey(hasForecast, hasOthers)
        else TextButton(onClick = window::toPresent, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.home_graph_back_to_now), style = homeText(14.sp, FontWeight.Medium))
        }
        RangeChoice(window.range, onRange)
    }
}

@Composable
private fun ForecastKey(hasForecast: Boolean, hasOthers: Boolean) {
    val color = graphColors.forecast
    val otherColor = graphColors.other
    // The key explains lines. What they say is in the description of the graph.
    Row(if (hasForecast) Modifier.clearAndSetSemantics { } else Modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hasForecast) Canvas(Modifier.size(22.dp, 4.dp)) {
            drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), 2.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
        }
        Text(
            text = stringResource(if (hasForecast) R.string.home_graph_forecast else R.string.home_graph_no_forecast),
            style = homeText(12.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (hasOthers) {
            Canvas(Modifier.padding(start = 4.dp).size(22.dp, 4.dp)) {
                drawPath(Path().apply { moveTo(1.dp.toPx(), center.y); lineTo(size.width, center.y) }, otherColor, style = otherForecastStroke(this))
            }
            Text(stringResource(R.string.home_graph_others), style = homeText(12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RangeChoice(chosen: GraphRange, onRange: (GraphRange) -> Unit) {
    val pill = RoundedCornerShape(50)
    val inset = if (isBigText) 2.dp else 7.dp
    Box {
        Box(
            Modifier
                .matchParentSize()
                .padding(vertical = inset)
                .background(homeColors.card, pill)
                .border(1.dp, homeColors.cardEdge, pill)
        )
        Row(Modifier.selectableGroup()) {
            for (range in GraphRange.entries) {
                val selected = range == chosen
                val spoken = stringResource(R.string.home_a11y_graph_range, range.hours)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .selectable(selected, interactionSource = null, indication = null, role = Role.RadioButton) { onRange(range) }
                        .widthIn(min = 50.dp)
                        .heightIn(min = 48.dp)
                        .padding(vertical = inset)
                        .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, pill) else Modifier)
                        .semantics { contentDescription = spoken }
                ) {
                    Text(
                        text = stringResource(R.string.home_graph_range, range.hours),
                        style = homeText(14.sp, if (selected) FontWeight.Medium else FontWeight.Normal),
                        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).clearAndSetSemantics { }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadOutPanel(moment: ReadOut, words: GraphWords) {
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
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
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

/** The graph in words, for the time it shows. */
private fun Resources.summary(data: GraphData?, window: GraphWindow, words: GraphWords): String {
    if (data == null) return getString(R.string.home_a11y_graph_empty)
    val start = window.start(data.now)
    val end = minOf(data.now, start + window.range.span)
    val readings = data.glucose.flatten().filter { it.time in start..end }
    val forecast = data.visibleForecast(data.now + window.range.future).lastOrNull()?.takeIf { window.live }
    val units = data.boluses.filter { it.time in start..end }.sumOf { it.units }
    val grams = data.carbs.filter { it.time in start..end }.sumOf { it.grams }
    val extended = data.extendedBoluses.filter { it.to > start && it.from <= end }.sumOf { it.units }
    val measured = data.bloodGlucose.filter { it.time in start..end }
    return listOfNotNull(
        getString(R.string.home_a11y_graph, words.clock(start), words.clock(end)),
        if (readings.isEmpty()) getString(R.string.home_a11y_graph_no_readings)
        else {
            val low = readings.minBy { it.value }
            val high = readings.maxBy { it.value }
            getString(
                R.string.home_a11y_graph_readings, words.glucose(low.value), words.clock(low.time), words.glucose(high.value), words.clock(high.time),
                words.glucose(readings.last().value), words.clock(readings.last().time)
            )
        },
        forecast?.let { getString(R.string.home_a11y_graph_forecast, words.forecast(it.value), words.clock(it.time)) },
        if (units > 0) getString(R.string.home_a11y_graph_boluses, formatUnits(units)) else null,
        if (extended > 0) getString(R.string.home_a11y_graph_extended, formatUnits(extended)) else null,
        if (grams > 0) getString(R.string.home_a11y_graph_carbs, formatGrams(grams)) else null,
        measured.filterNot { it.calibration }.maxByOrNull { it.time }?.let { getString(R.string.home_a11y_graph_finger_stick, words.glucose(it.mgdl), words.clock(it.time)) },
        measured.filter { it.calibration }.maxByOrNull { it.time }?.let { getString(R.string.home_a11y_graph_calibration, words.glucose(it.mgdl), words.clock(it.time)) },
        *data.lanes.map { summary(it, start, end, words.lanes) }.toTypedArray()
    ).joinToString(" ")
}

private fun Resources.summary(lane: Lane, start: Long, end: Long, words: LaneWords): String {
    val name = words.name(lane.kind)
    val points = (lane.runs + lane.second).flatten().filter { it.time in start..end }
    if (points.isEmpty()) return getString(R.string.home_a11y_lane_unknown, name)
    fun say(value: LaneValue) = words.value(lane.kind, value)
    return getString(
        R.string.home_a11y_lane, name, lane.at(end)?.let(::say) ?: getString(R.string.home_a11y_unknown), say(LaneValue(points.minOf { it.value })), say(LaneValue(points.maxOf { it.value }))
    )
}

private val HEADER_HEIGHT = 48.dp
private val LINK_HEIGHT = 48.dp
private val MIN_PLOT = 100.dp
private val COMFORTABLE_PLOT = 170.dp
private val MAX_PLOT = 300.dp

/** Of a lane, what may stay below the edge of the screen: its title and the top of its line say that there is more. */
private val HIDDEN_LANE = 44.dp
private val BIG_TEXT_PLOT = 200.dp

/** The parts of the graph over and under the plot, without their three lines of text. */
private val AROUND_PLOT = 48.dp

/** Beyond these a loop's forecast only says "or lower" and "or higher". */
private const val LOWEST_KNOWN = 40.0
private const val HIGHEST_KNOWN = 400.0
