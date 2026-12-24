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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        BoxWithConstraints(Modifier.statusBarsPadding().navigationBarsPadding()) {
            val pinned = maxHeight >= PINNED_MIN_HEIGHT
            val inSight = remember { CardsInSight() }
            val header = @Composable { GlucoseHeader(state.glucose, state.forecast, onOpen = callbacks.onOpen, modifier = inSight.track(HomeCard.GLUCOSE).padding(horizontal = HomeGrid.margin)) }
            Column {
                TopRow(state, callbacks, inSight, onAlerts = { showAlerts() })
                if (pinned) header()
                BoxWithConstraints(Modifier.weight(1f)) {
                    val room = if (pinned) this.maxHeight else 0.dp
                    var overlayHeight by remember { mutableIntStateOf(0) }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if (!pinned) header()
                        AboveGraphs(
                            room = room,
                            above = {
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
                                    track = inSight::track,
                                    modifier = Modifier.padding(horizontal = HomeGrid.margin).padding(bottom = HomeGrid.gap)
                                )
                            },
                            graphs = graphs
                        )
                        Spacer(Modifier.height(with(LocalDensity.current) { overlayHeight.toDp() }))
                    }
                    Box(Modifier.align(Alignment.BottomCenter).onSizeChanged { overlayHeight = it.height }.then(inSight.trackCover())) { overlay() }
                    SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
                }
                ActionBar(state, onUse = { use(it) }, onMore = callbacks.onMore, modifier = Modifier.fillMaxWidth().padding(horizontal = HomeGrid.margin, vertical = HomeGrid.gap))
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
private fun TopRow(state: HomeState, callbacks: HomeCallbacks, inSight: CardsInSight, onAlerts: () -> Unit) {
    val spelledOut = state.alertToSpellOut(inSight.cards)
    // In two columns the tile stands high enough to be seen.
    val noProfile = isBigText && state.noProfileToSpellOut(inSight.cards)
    Row(
        modifier = Modifier.fillMaxWidth().height(if (isBigText) 56.dp else 48.dp).padding(start = 4.dp, end = if (spelledOut == null) 4.dp else HomeGrid.margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)
    ) {
        IconButton(onClick = callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = upstreamString(CoreUiStrings.open_navigation)) }
        state.scene?.let { SceneChip(it, callbacks.onScene) }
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
    val end = stringResource(R.string.home_a11y_end_scene, scene.name)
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
                .clearAndSetSemantics { contentDescription = listOfNotNull(end, left).joinToString(", ") },
            verticalArrangement = Arrangement.Center
        ) {
            Text(scene.name, style = chipStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (left != null) Text(left, style = chipStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Of the scene and the urgent alert. The row must not grow, so two lines have to fit at any text size. */
internal val chipHeight: Dp
    @Composable @ReadOnlyComposable
    get() = if (isBigText) 48.dp else 40.dp

internal val chipStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = labelStyle.copy(fontSize = largeText(13, 0.3f), lineHeight = 1.2.em, letterSpacing = 0.sp)

/** Below this height, as in split screen, the glucose scrolls with the tiles; otherwise those would have no room. */
private val PINNED_MIN_HEIGHT = 560.dp

private val LANE_HEIGHT = LanePicture.HEIGHT
