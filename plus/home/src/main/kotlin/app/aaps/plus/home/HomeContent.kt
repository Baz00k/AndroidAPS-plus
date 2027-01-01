package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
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

/** What the graph can fill. Under the values [height] is what is left on the first screen, 0 when there is none. */
@Immutable
data class GraphRoom(val height: Dp, val besideValues: Boolean)

/**
 * Draws [state] and nothing else. [overlay] lies over the end of [graphs], above the bar: what comes and goes is put
 * there, so that it moves nothing. [sheets] hands an entry the user chose to the same check the bar uses.
 */
@Composable
fun HomeContent(
    state: HomeState,
    callbacks: HomeCallbacks,
    modifier: Modifier = Modifier,
    overlay: @Composable () -> Unit = {},
    sheets: @Composable (onUse: (HomeEntry) -> Unit) -> Unit = {},
    graphs: @Composable (GraphRoom) -> Unit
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

    val inSight = remember { CardsInSight() }
    val topRow = @Composable { twoColumns: Boolean -> TopRow(state, callbacks, inSight, twoColumns, onAlerts = { showAlerts() }) }
    val header = @Composable { tight: Boolean ->
        GlucoseHeader(state.glucose, state.forecast, onOpen = callbacks.onOpen, modifier = inSight.track(HomeCard.GLUCOSE).padding(horizontal = HomeGrid.margin), tight = tight)
    }
    val tiles = @Composable { tilesModifier: Modifier, columns: Int ->
        HomeTiles(
            state = state,
            onAction = {
                if (it == HomeAction.CARBS) use(it, HomeDestination.CARBS, R.string.home_carbs)
                else use(it, HomeDestination.INSULIN, R.string.home_insulin)
            },
            onInsulinOnBoard = {
                snackbars.currentSnackbarData?.dismiss()
                callbacks.onUse(EntryTarget.InsulinOnBoard)
            },
            onOpen = {
                snackbars.currentSnackbarData?.dismiss()
                callbacks.onOpen(it)
            },
            columns = columns,
            track = inSight::track,
            modifier = tilesModifier.padding(horizontal = HomeGrid.margin)
        )
    }
    val bar = @Composable { around: Dp ->
        ActionBar(state, onUse = { use(it) }, onMore = callbacks.onMore, modifier = Modifier.fillMaxWidth().padding(horizontal = HomeGrid.margin, vertical = around))
    }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        // On a phone on its side the camera and three buttons lie at the sides. The gesture bar stays below.
        val taken = WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        BoxWithConstraints(Modifier.statusBarsPadding()) {
            val direction = LocalLayoutDirection.current
            val takenHere = taken.asPaddingValues()
            val start = takenHere.calculateStartPadding(direction)
            val end = takenHere.calculateEndPadding(direction)
            val under = takenHere.calculateBottomPadding()
            // What is taken already keeps the values off the edge, so the margin next to it is half as wide.
            if (isTwoColumns(maxWidth - start - end, maxHeight - under)) Box(Modifier.padding(start = (start - HomeGrid.gap).coerceAtLeast(0.dp), end = (end - HomeGrid.gap).coerceAtLeast(0.dp))) {
                TwoColumns(under, topRow, header, tiles, bar, overlay, snackbars, graphs)
            }
            else BoxWithConstraints(Modifier.windowInsetsPadding(taken.only(WindowInsetsSides.Horizontal)).navigationBarsPadding()) {
                val pinned = maxHeight >= PINNED_MIN_HEIGHT
                Column {
                    topRow(false)
                    if (pinned) header(false)
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val room = if (pinned) this.maxHeight else 0.dp
                        var overlayHeight by remember { mutableIntStateOf(0) }
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            if (!pinned) header(false)
                            AboveGraphs(room, above = { tiles(Modifier.padding(bottom = HomeGrid.gap), if (isBigText) 1 else 2) }, graphs)
                            Spacer(Modifier.height(with(LocalDensity.current) { overlayHeight.toDp() }))
                        }
                        Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { overlayHeight = it.height }.then(inSight.trackCover())) { overlay() }
                        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
                    }
                    bar(HomeGrid.gap)
                }
            }
        }
        sheets { use(it) }
    }
}

/** For a low window: the values at the start, and the graph with the bar under it. Each side scrolls on its own. */
@Composable
@Suppress("LongParameterList")
private fun TwoColumns(
    under: Dp,
    topRow: @Composable (twoColumns: Boolean) -> Unit,
    header: @Composable (tight: Boolean) -> Unit,
    tiles: @Composable (Modifier, columns: Int) -> Unit,
    bar: @Composable (around: Dp) -> Unit,
    overlay: @Composable () -> Unit,
    snackbars: SnackbarHostState,
    graphs: @Composable (GraphRoom) -> Unit
) = BoxWithConstraints {
    val margins = HomeGrid.margin * 2
    val values = (maxWidth - margins * 2 - GRAPH_WIDTH).coerceIn(VALUES_MIN_WIDTH, if (isBigText) VALUES_BIG_WIDTH else VALUES_WIDTH)
    val end = under + AROUND_LOW_BAR
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(values + margins)) {
            topRow(true)
            // It goes on under the gesture bar, so that a cut tile shows that there is more.
            BoxWithConstraints(Modifier.weight(1f)) {
                val height = maxHeight - end
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    // As long as all tiles fit, they end where the bar does.
                    Column(Modifier.heightIn(min = height), Arrangement.SpaceBetween) {
                        header(isBigText)
                        tiles(Modifier, 2)
                    }
                    Spacer(Modifier.height(end))
                }
            }
        }
        Column(Modifier.weight(1f).padding(bottom = under)) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val room = GraphRoom(maxHeight, besideValues = true)
                val scroll = rememberScrollState()
                var overlayHeight by remember { mutableIntStateOf(0) }
                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    graphs(room)
                    Spacer(Modifier.height(with(LocalDensity.current) { overlayHeight.toDp() }))
                }
                // The strip under the last lane is empty.
                val more = with(LocalDensity.current) { (scroll.maxValue - scroll.value).toDp() } > LanePicture.UNDER_AXIS
                if (more && overlayHeight == 0) HorizontalDivider(Modifier.align(Alignment.BottomCenter).padding(horizontal = HomeGrid.margin))
                Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { overlayHeight = it.height }) { overlay() }
                SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
            }
            bar(AROUND_LOW_BAR)
        }
    }
}

/**
 * Measures [above] first, so that [graphs] knows from its first frame what it leaves of [room]. The end of the room stays
 * free for the first lane under the graph.
 */
@Composable
private fun AboveGraphs(room: Dp, above: @Composable () -> Unit, graphs: @Composable (GraphRoom) -> Unit) = SubcomposeLayout { constraints ->
    val cards = subcompose("above", above).map { it.measure(constraints) }
    val cardsHeight = cards.maxOf { it.height }
    val drawn = subcompose("graphs") { graphs(GraphRoom((room - cardsHeight.toDp() - LANE_HEIGHT - LanePicture.TITLE_SIZE.toDp()).coerceAtLeast(0.dp), besideValues = false)) }.map { it.measure(constraints) }
    layout(constraints.maxWidth, cardsHeight + (drawn.maxOfOrNull { it.height } ?: 0)) {
        for (card in cards) card.place(0, 0)
        for (graph in drawn) graph.place(0, cardsHeight)
    }
}

@Composable
private fun TopRow(state: HomeState, callbacks: HomeCallbacks, inSight: CardsInSight, twoColumns: Boolean, onAlerts: () -> Unit) {
    val spelledOut = state.alertToSpellOut(inSight.cards)
    // In a tall window two columns of tiles stand high enough to be seen.
    val noProfile = (isBigText || twoColumns) && state.noProfileToSpellOut(inSight.cards)
    val loop = if (twoColumns) state.loopToSpellOut(inSight.cards) else null
    Row(
        modifier = Modifier.fillMaxWidth().height(if (isBigText) 56.dp else 48.dp).padding(start = 4.dp, end = if (spelledOut == null) 4.dp else HomeGrid.margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)
    ) {
        IconButton(onClick = callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = upstreamString(CoreUiStrings.open_navigation)) }
        // Beside an alert there is no room for both, and a scene matters less than a loop that stands still.
        if (loop != null) LoopChip(loop, spokenLoop(loop, state.therapy.basal)) { callbacks.onOpen(HomeDestination.LOOP_MODE) }
        else state.scene?.let { SceneChip(it, callbacks.onScene) }
        if (noProfile) UrgentChip(
            text = stringResource(R.string.home_no_profile),
            spoken = stringResource(R.string.home_a11y_no_profile),
            onClick = { callbacks.onOpen(HomeDestination.PROFILES) },
            modifier = Modifier.weight(1f)
        )
        else if (spelledOut == null) Spacer(Modifier.weight(1f))
        AlertsButton(state.alerts, spelledOut, onAlerts, if (spelledOut == null) Modifier else Modifier.weight(1f))
    }
}

@Composable
private fun SceneChip(scene: RunningScene, onClick: () -> Unit) {
    val action = stringResource(if (scene.canChange) R.string.home_a11y_change_or_end_scene else R.string.home_a11y_end_scene, scene.name)
    val left = scene.minutesLeft?.let { shortDuration(it) }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.widthIn(max = 140.dp).semantics { role = Role.Button }
    ) {
        Column(
            modifier = Modifier
                .height(chipHeight)
                .padding(horizontal = HomeGrid.tilePadding)
                .clearAndSetSemantics { contentDescription = listOfNotNull(action, left).joinToString(", ") },
            verticalArrangement = Arrangement.Center
        ) {
            Text(scene.name, style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (left != null) Text(left, style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Says what the tile of the loop would, while that is out of sight. */
@Composable
private fun LoopChip(loop: LoopState, spoken: String, onClick: () -> Unit) {
    val detail = when {
        !loop.pumpReady && !loop.mode.stopped -> stringResource(R.string.home_off_short_pump_not_ready)
        loop.lastRun is LastRun.Late          -> ageText(loop.lastRun.minutesAgo)
        else                                  -> loop.minutesLeft?.let { shortDuration(it) }
    }
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.widthIn(max = 160.dp).semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier.height(chipHeight).padding(horizontal = HomeGrid.gap).clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(if (loop.pumpReady || loop.mode.stopped) loop.mode.icon else Icons.Filled.Error, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp))
            Column {
                Text(stringResource(loop.mode.short), style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** Of the scene, the loop and the urgent alert. The row must not grow, so two lines have to fit at any text size. */
internal val chipHeight: Dp
    @Composable @ReadOnlyComposable
    get() = if (isBigText) 48.dp else 40.dp

internal val chipStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = labelStyle.copy(fontSize = largeText(13, 0.3f), lineHeight = 1.2.em, letterSpacing = 0.sp)

/** Below this height, as in split screen, the glucose scrolls with the tiles; otherwise those would have no room. */
private val PINNED_MIN_HEIGHT = 560.dp

private val LANE_HEIGHT = LanePicture.HEIGHT

private val VALUES_WIDTH = 340.dp

/** From here on the forecast stands beside the glucose at big text too. */
private val VALUES_BIG_WIDTH = 352.dp

/** Less would cut the longest mode of the loop with its time. */
private val VALUES_MIN_WIDTH = 316.dp
private val GRAPH_WIDTH = 280.dp
private val AROUND_LOW_BAR = 4.dp
