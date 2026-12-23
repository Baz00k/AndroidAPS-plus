package app.aaps.plus.home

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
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
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.graph.LanePicture
import kotlinx.coroutines.launch
import app.aaps.core.ui.compose.stringResource as upstreamString

@Suppress("LongParameterList")
class HomeCallbacks(
    val onMenu: () -> Unit,
    val onScene: () -> Unit,
    val onAlerts: () -> Unit,
    val onMore: () -> Unit,
    val onOpen: (HomeDestination) -> Unit,
    val onUse: (EntryTarget) -> Unit
)

/**
 * Draws [state] and nothing else. [overlay] lies over the end of [graphs], above the bar: what comes and goes is put
 * there, so that it moves nothing. [graphs] gets the height left on the first screen, 0 when there is none to fill.
 * [sheets] hands an entry the user chose to the same check the bar uses.
 */
@Composable
fun HomeContent(
    state: HomeState,
    callbacks: HomeCallbacks,
    modifier: Modifier = Modifier,
    overlay: @Composable () -> Unit = {},
    sheets: @Composable (onUse: (HomeEntry) -> Unit) -> Unit = {},
    graphs: @Composable (room: Dp) -> Unit
) {
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current

    // Pass these on as { use(it) }, never as ::use: Compose would keep the first reference, with the state of then.
    fun useIfOn(availability: Availability, name: String, open: () -> Unit) {
        snackbars.currentSnackbarData?.dismiss()
        val whyOff = availability.whyOff(name, resources) ?: return open()
        scope.launch {
            val result = snackbars.showSnackbar(whyOff.sentence, actionLabel = whyOff.remedyLabel, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) callbacks.onOpen(whyOff.remedy)
        }
    }

    fun use(action: HomeAction, destination: HomeDestination, name: Int) =
        useIfOn(state.availabilityOf(action), resources.getString(name)) { callbacks.onOpen(destination) }

    fun use(entry: HomeEntry) = useIfOn(state.availabilityOf(entry), entry.plainName(resources)) { callbacks.onUse(entry.opens) }

    fun showAlerts() {
        snackbars.currentSnackbarData?.dismiss()
        if (state.alerts.count > 0 || state.alerts.toFix > 0) callbacks.onAlerts()
        else scope.launch { snackbars.showSnackbar(resources.getString(R.string.home_no_alerts)) }
    }

    Surface(modifier.fillMaxSize(), color = homeColors.page, contentColor = MaterialTheme.colorScheme.onSurface) {
        BoxWithConstraints(Modifier.statusBarsPadding().navigationBarsPadding()) {
            val cardsWidth = maxWidth - 32.dp
            val narrow = maxWidth < NARROW_WIDTH
            val pinned = maxHeight >= PINNED_MIN_HEIGHT
            val tight = maxHeight < TIGHT_HEIGHT
            val values: @Composable () -> Unit = {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    GlucoseHeader(state.glucose, showHelp = !narrow && LocalDensity.current.fontScale <= 1.1f, tight = tight, onOpen = callbacks.onOpen)
                    Spacer(Modifier.height(8.dp))
                    DoseCards(state, cardsWidth, narrow, onAction = {
                        when (it) {
                            HomeAction.CARBS -> use(it, HomeDestination.CARBS, R.string.home_carbs)
                            else             -> use(it, HomeDestination.INSULIN, R.string.home_insulin)
                        }
                    }, onInsulinOnBoard = {
                        snackbars.currentSnackbarData?.dismiss()
                        callbacks.onUse(EntryTarget.InsulinOnBoard)
                    })
                }
            }
            Column {
                TopRow(state, callbacks, narrow, spelledOut = state.alertToSpellOut(cardsInSight(pinned, isBigText)), onAlerts = { showAlerts() })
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
                ActionBar(state, onUse = { use(it) }, onMore = callbacks.onMore, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        sheets { use(it) }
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
    val drawn = subcompose("graphs") { graphs((room - cardsHeight.toDp() - LANE_HEIGHT - LanePicture.TITLE_SIZE.toDp()).coerceAtLeast(0.dp)) }.map { it.measure(constraints) }
    layout(constraints.maxWidth, cardsHeight + (drawn.maxOfOrNull { it.height } ?: 0)) {
        for (card in cards) card.place(0, 0)
        for (graph in drawn) graph.place(0, cardsHeight)
    }
}

@Composable
private fun TopRow(state: HomeState, callbacks: HomeCallbacks, narrow: Boolean, spelledOut: Alert?, onAlerts: () -> Unit) {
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
        if (spelledOut == null) {
            Box(Modifier.weight(1f)) { state.scene?.let { SceneChip(it, callbacks.onScene) } }
            AlertsButton(state.alerts, null, onAlerts)
        } else {
            state.scene?.let { SceneChip(it, callbacks.onScene, showName = !narrow && LocalDensity.current.fontScale <= ONE_LINE_SCALE, showMinutes = !big, modifier = Modifier.widthIn(max = 160.dp)) }
            AlertsButton(state.alerts, spelledOut, onAlerts, Modifier.weight(1f).padding(end = 12.dp))
        }
    }
}

@Composable
private fun SceneChip(scene: RunningScene, onClick: () -> Unit, modifier: Modifier = Modifier, showName: Boolean = true, showMinutes: Boolean = true) {
    val end = stringResource(R.string.home_a11y_end_scene, scene.name)
    val left = scene.minutesLeft?.let { stringResource(R.string.home_scene_minutes, it) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = homeColors.card,
        modifier = modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = listOfNotNull(end, left).joinToString(", ") },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Without the name the icon has to say what this is.
            if (!showName) Icon(HomeIcons.Scenes, contentDescription = null, modifier = Modifier.size(24.dp))
            else Text(scene.name, style = homeText(14.sp, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (left != null && showMinutes) Text(left, style = homeText(14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
        }
    }
}

/** What is seen without scrolling. */
private fun cardsInSight(pinned: Boolean, bigText: Boolean): Set<HomeCard> = when {
    !pinned -> setOf(HomeCard.GLUCOSE)
    bigText -> setOf(HomeCard.GLUCOSE, HomeCard.LOOP)
    else    -> HomeCard.entries.toSet()
}

private val NARROW_WIDTH = 390.dp

/** Below this height, as in split screen, the values scroll with the graphs; otherwise the graphs would have no room. */
private val PINNED_MIN_HEIGHT = 560.dp

/** Below this height without the system bars, the space around the glucose goes to the graph. */
private val TIGHT_HEIGHT = 760.dp

private val LANE_HEIGHT = LanePicture.HEIGHT
