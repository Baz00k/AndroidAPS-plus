package app.aaps.plus.home.shots.variants

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.ActionBar
import app.aaps.plus.home.AlertsButton
import app.aaps.plus.home.CardsInSight
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.LastRun
import app.aaps.plus.home.LoopState
import app.aaps.plus.home.R
import app.aaps.plus.home.RunningScene
import app.aaps.plus.home.UrgentChip
import app.aaps.plus.home.ageText
import app.aaps.plus.home.alertToSpellOut
import app.aaps.plus.home.chipHeight
import app.aaps.plus.home.chipStyle
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.noProfileToSpellOut
import app.aaps.plus.home.shortDuration
import app.aaps.plus.home.shots.ShotGraph
import app.aaps.core.ui.R as CoreUiR

/** Upright home cut in two: the values at the start, and the graph with the bar under it. */
@Composable
internal fun WideHome(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph, data: GraphData = graph.data) =
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        // Three buttons lie at the side of a low window, as the camera hole does.
        val taken = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues()
        // Both columns bring the usual margin; at the hole half of it is enough.
        fun beside(taken: Dp) = (taken - HomeGrid.gap).coerceAtLeast(0.dp)
        val under = taken.calculateBottomPadding()
        BoxWithConstraints(Modifier.statusBarsPadding().padding(start = beside(taken.calculateStartPadding(LayoutDirection.Ltr)), end = beside(taken.calculateEndPadding(LayoutDirection.Ltr)))) {
            val values = (maxWidth - HomeGrid.margin * 4 - GRAPH_MIN).coerceIn(VALUES_MIN, if (isBigText) VALUES_BIG else VALUES)
            val inSight = remember { CardsInSight() }
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(values + HomeGrid.margin * 2)) {
                    WideTopRow(state, callbacks, inSight)
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val end = under + EDGE
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = HomeGrid.margin)) {
                            // The tiles end where the bar does, as long as all of them fit.
                            Column(Modifier.heightIn(min = this@BoxWithConstraints.maxHeight - end), Arrangement.SpaceBetween) {
                                WideGlucoseHeader(state.glucose, state.forecast, onOpen = {}, modifier = inSight.track(HomeCard.GLUCOSE))
                                WideTiles(state, columns = 2, {}, {}, {}, track = inSight::track)
                            }
                            Spacer(Modifier.height(end))
                        }
                    }
                }
                Column(Modifier.weight(1f).padding(bottom = under)) {
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val scroll = rememberScrollState()
                        Column(Modifier.verticalScroll(scroll)) {
                            WideGraph(data, graph.window, graph.mmol, this@BoxWithConstraints.maxHeight, graph.await())
                        }
                        // The empty strip under the last lane is nothing to scroll to.
                        val more = with(LocalDensity.current) { (scroll.maxValue - scroll.value).toDp() } > UNDER_LANE
                        if (more) HorizontalDivider(Modifier.align(Alignment.BottomCenter).padding(horizontal = HomeGrid.margin))
                    }
                    ActionBar(state, onUse = {}, onMore = {}, modifier = Modifier.fillMaxWidth().padding(horizontal = HomeGrid.margin).padding(top = EDGE, bottom = EDGE))
                }
            }
        }
    }

/** The top row of upright home. What has to be seen while its tile is out of sight stands here, at any text size. */
@Composable
private fun WideTopRow(state: HomeState, callbacks: HomeCallbacks, inSight: CardsInSight) {
    val spelledOut = state.alertToSpellOut(inSight.cards)
    val noProfile = state.noProfileToSpellOut(inSight.cards)
    val loop = state.therapy.loop.takeIf { !noProfile && it.needsAttention && HomeCard.LOOP !in inSight.cards }
    Row(
        modifier = Modifier.fillMaxWidth().height(if (isBigText) 56.dp else 48.dp).padding(start = 4.dp, end = if (spelledOut == null) 4.dp else HomeGrid.margin),
        horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = stringResource(CoreUiR.string.open_navigation)) }
        // Three do not fit beside each other in the largest text, and a stopped loop matters more than the scene.
        if (loop != null) LoopChip(loop) else state.scene?.let { SceneChip(it, callbacks.onScene) }
        if (noProfile) UrgentChip(stringResource(R.string.home_no_profile), stringResource(R.string.home_a11y_no_profile), {}, Modifier.weight(1f))
        else if (spelledOut == null) Spacer(Modifier.weight(1f))
        AlertsButton(state.alerts, spelledOut, callbacks.onAlerts, if (spelledOut == null) Modifier else Modifier.weight(1f))
    }
}

/** For a loop that needs the user while its tile is out of sight. */
@Composable
private fun LoopChip(loop: LoopState) = Surface(onClick = {}, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.height(chipHeight).padding(horizontal = HomeGrid.gap), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Icon(loop.mode.icon, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp))
        val time = loop.minutesLeft?.let { shortDuration(it) }
            ?: (loop.lastRun as? LastRun.Late)?.let { ageText(it.minutesAgo) }
            ?: stringResource(R.string.home_off_short_pump_not_ready).takeIf { !loop.pumpReady }
        Column {
            Text(stringResource(loop.mode.label), style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (time != null) Text(time, style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** As upright, where it is private. */
@Composable
private fun SceneChip(scene: RunningScene, onClick: () -> Unit) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.widthIn(max = 140.dp)) {
        Column(Modifier.height(chipHeight).padding(horizontal = HomeGrid.tilePadding), verticalArrangement = Arrangement.Center) {
            Text(scene.name, style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            scene.minutesLeft?.let { Text(shortDuration(it), style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        }
    }

private val VALUES = 340.dp

/** From here the forecast stands beside the glucose at large text too, and not in a line of its own. */
private val VALUES_BIG = 352.dp

/** Less would cut "Disconnected · 30 min". On a phone 640 wide the graph then has 224. */
private val VALUES_MIN = 316.dp
private val GRAPH_MIN = 280.dp
private val EDGE = 4.dp
