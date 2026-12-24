package app.aaps.plus.home.shots.variants

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.ActionBar
import app.aaps.plus.home.AlertsButton
import app.aaps.plus.home.CardsInSight
import app.aaps.plus.home.GlucoseHeader
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.HomeTiles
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

/** Take 1: upright home cut in two, and every part of it as it is. The values keep their width, the bar lies under the graph. */
@Composable
internal fun TwoPanes(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) = Page { start, end, under ->
    val inSight = remember { CardsInSight() }
    Row(Modifier.fillMaxSize().padding(start = start - HomeGrid.margin, end = end - HomeGrid.margin)) {
        Column(Modifier.width(340.dp + HomeGrid.margin * 2)) {
            val spelledOut = state.alertToSpellOut(inSight.cards)
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 4.dp, end = if (spelledOut == null) 4.dp else HomeGrid.margin), Arrangement.spacedBy(HomeGrid.gap), Alignment.CenterVertically) {
                IconButton(onClick = callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = stringResource(CoreUiR.string.open_navigation)) }
                state.scene?.let { SceneChip(it, callbacks.onScene) }
                if (spelledOut == null) Spacer(Modifier.weight(1f))
                AlertsButton(state.alerts, spelledOut, callbacks.onAlerts, if (spelledOut == null) Modifier else Modifier.weight(1f))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = HomeGrid.margin)) {
                GlucoseHeader(state.glucose, state.forecast, onOpen = {}, modifier = inSight.track(HomeCard.GLUCOSE))
                HomeTiles(state, {}, {}, {}, track = inSight::track)
                Spacer(Modifier.height(under + HomeGrid.gap))
            }
        }
        Column(Modifier.weight(1f).padding(bottom = under)) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val room = (maxHeight - LANE).coerceAtLeast(1.dp)
                Column(Modifier.verticalScroll(rememberScrollState())) { graph.Present(room) }
            }
            ActionBar(state, onUse = {}, onMore = {}, modifier = Modifier.fillMaxWidth().padding(horizontal = HomeGrid.margin, vertical = HomeGrid.gap))
        }
    }
}

/** Take 2: actions, values and graph side by side. The values are as narrow as their words allow, and the graph has the rest. */
@Composable
internal fun GraphFirst(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph, data: GraphData = graph.data) = Page { start, end, under ->
    val inSight = remember { CardsInSight() }
    Row(Modifier.fillMaxSize().padding(start = start, end = end)) {
        ActionRail(state, callbacks.onMenu, onUse = {}, onMore = callbacks.onMore, Modifier.width(if (isBigText) BIG_RAIL else RAIL).fillMaxHeight().padding(bottom = under))
        Spacer(Modifier.width(HomeGrid.margin))
        BoxWithConstraints(Modifier.width(if (isBigText) BIG_VALUES else VALUES)) {
            val inSightHeight = maxHeight - under
            // Both ends of the column are held, so that it ends with the rail and the graph.
            Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
                Column(Modifier.heightIn(min = inSightHeight), Arrangement.SpaceBetween) {
                    NarrowGlucoseHeader(state.glucose, state.forecast, if (isBigText) 50 else if (inSightHeight < 340.dp || LocalDensity.current.fontScale > 1.1f) 56 else 64, onOpen = {}, inSight.track(HomeCard.GLUCOSE)) {
                        state.scene?.let { SceneChip(it, callbacks.onScene, Modifier.padding(top = 4.dp), inside = HomeGrid.gap) }
                    }
                    NarrowTiles(state, {}, {}, {}, track = inSight::track)
                }
                Spacer(Modifier.height(under))
            }
        }
        Spacer(Modifier.width(HomeGrid.margin))
        BoxWithConstraints(Modifier.weight(1f)) {
            // Beside them an urgent alert could not be read there. Then they stand under the graph, with an alert or without.
            val rangesBelow = LocalDensity.current.fontScale > 1.1f && maxWidth < 420.dp
            val ranges = if (maxWidth >= 420.dp) 224.dp else 192.dp
            val room = maxHeight - TOP
            Column {
                Row(Modifier.fillMaxWidth().height(TOP), Arrangement.spacedBy(HomeGrid.gap), Alignment.CenterVertically) {
                    val spelledOut = state.alertToSpellOut(inSight.cards)
                    if (!rangesBelow) RangeChoice(graph.window.range, Modifier.width(ranges)) { graph.window.show(it, graph.data.now) }
                    if (isBigText && state.noProfileToSpellOut(inSight.cards))
                        UrgentChip(stringResource(R.string.home_no_profile), stringResource(R.string.home_a11y_no_profile), {}, Modifier.weight(1f))
                    else if (spelledOut == null) Box(Modifier.weight(1f)) {
                        if (isBigText && state.therapy.loop.needsAttention && HomeCard.LOOP !in inSight.cards) LoopChip(state.therapy.loop)
                    }
                    AlertsButton(state.alerts, spelledOut, callbacks.onAlerts, if (spelledOut == null) Modifier else Modifier.weight(1f))
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    LowGraph(data, graph.window, graph.mmol, room - under, graph.await())
                    if (rangesBelow) RangeChoice(graph.window.range, Modifier.fillMaxWidth()) { graph.window.show(it, graph.data.now) }
                    Spacer(Modifier.height(under))
                }
            }
        }
    }
}

/** [content] gets the margins at the start and end, which hold the camera hole, and what the gesture bar covers at the bottom. */
@Composable
private fun Page(content: @Composable (start: Dp, end: Dp, under: Dp) -> Unit) =
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        // Three buttons lie at the side of a turned phone, where the hole is or opposite.
        val taken = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues()
        fun margin(taken: Dp) = (taken + HomeGrid.gap).coerceAtLeast(HomeGrid.margin)
        Box(Modifier.statusBarsPadding()) {
            content(margin(taken.calculateStartPadding(LayoutDirection.Ltr)), margin(taken.calculateEndPadding(LayoutDirection.Ltr)), taken.calculateBottomPadding())
        }
    }

/** For a loop that needs the user while its tile lies below the edge, which at big text on a low screen it always does. */
@Composable
private fun LoopChip(loop: LoopState) = Surface(onClick = {}, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.height(chipHeight).padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(HomeGrid.gap), Alignment.CenterVertically) {
        Icon(loop.mode.icon, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp))
        val time = loop.minutesLeft?.let { shortDuration(it) } ?: (loop.lastRun as? LastRun.Late)?.let { ageText(it.minutesAgo) } ?: stringResource(R.string.home_off_short_pump_not_ready).takeIf { !loop.pumpReady }
        Column {
            Text(stringResource(loop.mode.label), style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (time != null) Text(time, style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** As upright, where it is private. */
@Composable
private fun SceneChip(scene: RunningScene, onClick: () -> Unit, modifier: Modifier = Modifier, inside: Dp = HomeGrid.tilePadding) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.widthIn(max = 140.dp)) {
        Column(Modifier.height(chipHeight).padding(horizontal = inside), verticalArrangement = Arrangement.Center) {
            Text(scene.name, style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            scene.minutesLeft?.let { Text(shortDuration(it), style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        }
    }

private val TOP = 48.dp
private val RAIL = 64.dp
private val BIG_RAIL = 76.dp
private val VALUES = 280.dp
private val BIG_VALUES = 312.dp
private val LANE = 68.dp
