package app.aaps.plus.home.shots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.Dp
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeContent
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.MoreSheet
import app.aaps.plus.home.SuppliesSheet
import app.aaps.plus.home.availabilityOf
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.HomeGraph
import app.aaps.plus.home.graph.Lane
import app.aaps.plus.home.graph.LaneKind
import app.aaps.plus.home.shots.variants.GraphFirst
import app.aaps.plus.home.shots.variants.TwoPanes

/** Draws the whole screen under the system bars, with its own page color and insets, as [HomeContent] does. */
internal typealias HomeVariant = @Composable (state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) -> Unit

/** The names are those of `--variants`. */
internal val homeVariants: Map<String, HomeVariant> = mapOf(
    "current" to { state, callbacks, graph -> HomeContent(state, callbacks) { room -> graph.Present(room) } },
    "take1" to { state, callbacks, graph -> TwoPanes(state, callbacks, graph) },
    "take2" to { state, callbacks, graph -> GraphFirst(state, callbacks, graph) },
    "take2-dip" to { state, callbacks, graph -> GraphFirst(state.copy(forecast = state.forecast?.copy(lowAt = "15:50")), callbacks, graph) },
    "take2-old188" to { state, callbacks, graph -> GraphFirst(state.copy(glucose = Glucose.Old("188", state.glucose.unit, 100, hasCgmApp = true), forecast = null), callbacks, graph) },
    "take2-hold" to { state, callbacks, graph ->
        GraphFirst(state, callbacks, graph)
        LaunchedEffect(Unit) { graph.window.inspected = SHOT_NOW - 62 * 60_000 }
    },
    "take2-drag" to { state, callbacks, graph ->
        GraphFirst(state, callbacks, graph)
        LaunchedEffect(Unit) { graph.window.moveBy(-4 * 3_600_000L, SHOT_NOW) }
    },
    "take2-lanes" to { state, callbacks, graph ->
        GraphFirst(state, callbacks, graph, graph.data.copy(lanes = graph.data.lanes + Lane(LaneKind.COB, listOf(graph.data.carbsOnBoard))))
    },
    "take2-more" to { state, callbacks, graph ->
        GraphFirst(state, callbacks, graph)
        MoreSheet(state, emptyList(), {}, {}, {})
    },
    "take2-supplies" to { state, callbacks, graph ->
        GraphFirst(state, callbacks, graph)
        SuppliesSheet(state.therapy.supplies, state::availabilityOf, {}, {})
    }
)

/** [data] is for a variant that draws its own graph. */
internal class ShotGraph(val data: GraphData, val window: GraphWindow, val mmol: Boolean) {

    /** The graph is worked out on another thread, so the picture has to wait for it. */
    var awaited = false
        private set
    var pictures = 0
        private set

    /** For a variant that draws the picture of the graph itself: call the result whenever that is made anew. */
    fun await(): (Any) -> Unit {
        awaited = true
        return { pictures++ }
    }

    /** The present graph. [room] is the height left for it without the first lane, 0 for a height of its own. */
    @Composable
    fun Present(room: Dp) {
        awaited = true
        HomeGraph(data, window, mmol, room, firstScene = null, onScene = { pictures++ }, onRange = {}, onInteraction = {})
    }
}
