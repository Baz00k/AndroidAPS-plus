package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.ui.CoreUiStrings
import kotlinx.coroutines.launch
import app.aaps.core.ui.compose.stringResource as upstreamString

@Suppress("LongParameterList")
class HomeCallbacks(
    val onMenu: () -> Unit,
    val onScene: () -> Unit,
    val onAlerts: () -> Unit,
    val onMore: () -> Unit,
    val onOpen: (HomeDestination) -> Unit
)

/**
 * Draws [state] and nothing else. [overlay] lies over the end of [graphs], above the bar: what comes and goes is put
 * there, so that it moves nothing. [graphs] gets the height left on the first screen, 0 when there is none to fill.
 */
@Composable
fun HomeContent(
    state: HomeState,
    callbacks: HomeCallbacks,
    modifier: Modifier = Modifier,
    overlay: @Composable () -> Unit = {},
    graphs: @Composable (room: Dp) -> Unit
) {
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current

    fun use(action: HomeAction, destination: HomeDestination, name: Int) {
        snackbars.currentSnackbarData?.dismiss()
        when (val availability = state.availabilityOf(action)) {
            Availability.On, Availability.RecordOnly -> callbacks.onOpen(destination)

            is Availability.Off                      -> scope.launch {
                val reason = availability.reason
                val result = snackbars.showSnackbar(
                    message = resources.getString(reason.message, resources.getString(name)),
                    actionLabel = resources.getString(reason.remedyLabel),
                    duration = SnackbarDuration.Long
                )
                if (result == SnackbarResult.ActionPerformed) callbacks.onOpen(reason.remedy)
            }
        }
    }

    fun showAlerts() {
        snackbars.currentSnackbarData?.dismiss()
        if (state.alerts.count > 0) callbacks.onAlerts()
        else scope.launch { snackbars.showSnackbar(resources.getString(R.string.home_no_alerts)) }
    }

    Surface(modifier.fillMaxSize(), color = homeColors.page, contentColor = MaterialTheme.colorScheme.onSurface) {
        BoxWithConstraints(Modifier.statusBarsPadding().navigationBarsPadding()) {
            val cardsWidth = maxWidth - 32.dp
            val narrow = maxWidth < NARROW_WIDTH
            val pinned = maxHeight >= PINNED_MIN_HEIGHT
            val values: @Composable () -> Unit = {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    GlucoseHeader(state.glucose, showHelp = !narrow && LocalDensity.current.fontScale <= 1.1f, onOpen = callbacks.onOpen)
                    Spacer(Modifier.height(8.dp))
                    DoseCards(state, cardsWidth, narrow, onAction = {
                        when (it) {
                            HomeAction.CARBS -> use(it, HomeDestination.CARBS, R.string.home_carbs)
                            else             -> use(it, HomeDestination.INSULIN, R.string.home_insulin)
                        }
                    })
                }
            }
            Column {
                TopRow(state, callbacks, onAlerts = ::showAlerts)
                if (pinned) values()
                BoxWithConstraints(Modifier.weight(1f)) {
                    val room = if (pinned) this.maxHeight else 0.dp
                    var overlayHeight by remember { mutableIntStateOf(0) }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if (!pinned) values()
                        AboveGraphs(
                            room = room,
                            above = {
                                TherapyCards(
                                    therapy = state.therapy,
                                    width = cardsWidth,
                                    narrow = narrow,
                                    onOpen = {
                                        snackbars.currentSnackbarData?.dismiss()
                                        callbacks.onOpen(it)
                                    },
                                    modifier = Modifier.padding(horizontal = 16.dp).padding(top = 8.dp)
                                )
                            },
                            graphs = graphs
                        )
                        Spacer(Modifier.height(with(LocalDensity.current) { overlayHeight.toDp() }))
                    }
                    Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { overlayHeight = it.height }) { overlay() }
                    SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
                }
                BottomBar(state, onCalculator = { use(HomeAction.CALCULATOR, HomeDestination.CALCULATOR, R.string.home_calculator) }, onMore = callbacks.onMore)
            }
        }
    }
}

/**
 * Measures [above] first, so that [graphs] knows from its first frame what it leaves of [room]. The end of the room stays
 * free for the first lane under the graph.
 */
@Composable
private fun AboveGraphs(room: Dp, above: @Composable () -> Unit, graphs: @Composable (room: Dp) -> Unit) = SubcomposeLayout { constraints ->
    val cards = subcompose("above", above).map { it.measure(constraints) }
    val cardsHeight = cards.maxOf { it.height }
    val drawn = subcompose("graphs") { graphs((room - cardsHeight.toDp() - LANE_HEIGHT - 12.sp.toDp()).coerceAtLeast(0.dp)) }.map { it.measure(constraints) }
    layout(constraints.maxWidth, cardsHeight + (drawn.maxOfOrNull { it.height } ?: 0)) {
        for (card in cards) card.place(0, 0)
        for (graph in drawn) graph.place(0, cardsHeight)
    }
}

@Composable
private fun TopRow(state: HomeState, callbacks: HomeCallbacks, onAlerts: () -> Unit) {
    val big = isBigText
    val iconSize = if (big) 32.dp else 24.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (big) 64.dp else 52.dp)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(onClick = callbacks.onMenu) {
            Icon(Icons.Filled.Menu, contentDescription = upstreamString(CoreUiStrings.open_navigation), modifier = Modifier.size(iconSize))
        }
        Box(Modifier.weight(1f)) { state.scene?.let { SceneChip(it, callbacks.onScene) } }
        Bell(state.alerts, onAlerts)
    }
}

@Composable
private fun SceneChip(scene: RunningScene, onClick: () -> Unit) {
    val end = stringResource(R.string.home_a11y_end_scene, scene.name)
    val left = scene.minutesLeft?.let { stringResource(R.string.home_scene_minutes, it) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = homeColors.card,
        modifier = Modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = listOfNotNull(end, left).joinToString(", ") },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(scene.name, style = homeText(14.sp, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (left != null) Text(left, style = homeText(14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun Bell(alerts: Alerts, onClick: () -> Unit) {
    val spoken = if (alerts.count == 0) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, alerts.count, alerts.count)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .widthIn(min = 48.dp)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (alerts.urgent) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                contentDescription = null,
                modifier = Modifier.size(if (isBigText) 32.dp else 24.dp)
            )
            if (alerts.count > 0) Text("${alerts.count}", style = homeText(16.sp, FontWeight.Medium))
        }
    }
}

@Composable
private fun BottomBar(state: HomeState, onCalculator: () -> Unit, onMore: () -> Unit) {
    val big = isBigText
    val off = state.availabilityOf(HomeAction.CALCULATOR) as? Availability.Off
    val calculator = stringResource(R.string.home_calculator)
    val whyOff = off?.let { stringResource(it.reason.message, calculator) }
    val attention = if (state.moreNeedsAttention) stringResource(R.string.home_more_needs_attention) else null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(homeColors.page)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .height(if (big) 70.dp else 56.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            onClick = onCalculator,
            shape = RoundedCornerShape(16.dp),
            color = if (off == null) MaterialTheme.colorScheme.primary else Color.Transparent,
            contentColor = if (off == null) MaterialTheme.colorScheme.onPrimary else homeColors.old,
            border = if (off == null) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .weight(1f)
                .semantics {
                    role = Role.Button
                    if (whyOff != null) stateDescription = whyOff
                }
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (big) 6.dp else 10.dp, Alignment.CenterHorizontally)
            ) {
                Icon(HomeIcons.Calculator, contentDescription = null, modifier = Modifier.size(if (big) 32.dp else 24.dp))
                Text(calculator, style = homeText(largeText(18, 0.8f), FontWeight.Medium), maxLines = 1)
            }
        }
        Surface(
            onClick = onMore,
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .width(if (big) 104.dp else 84.dp)
                .semantics {
                    role = Role.Button
                    if (attention != null) stateDescription = attention
                }
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.MoreHoriz, contentDescription = null, modifier = Modifier.size(24.dp))
                    Text(stringResource(R.string.home_more), style = homeText(12.sp, FontWeight.Medium), maxLines = 1)
                }
                if (attention != null) Badge(Modifier.align(Alignment.TopEnd).padding(10.dp))
            }
        }
    }
}

private val NARROW_WIDTH = 390.dp

/** Below this height, as in split screen, the values scroll with the graphs; otherwise the graphs would have no room. */
private val PINNED_MIN_HEIGHT = 560.dp

/** Of a lane under the graph, without the text of its title. */
private val LANE_HEIGHT = 56.dp
