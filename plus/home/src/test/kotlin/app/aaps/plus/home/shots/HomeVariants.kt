package app.aaps.plus.home.shots

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeContent
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.HomeGraph
import app.aaps.plus.home.shots.variants.calm.Grid2
import app.aaps.plus.home.shots.variants.calm.Grid3
import app.aaps.plus.home.shots.variants.calm.Grid4
import app.aaps.plus.home.shots.variants.finalgraph.FinalGraph
import app.aaps.plus.home.shots.variants.grid.Grid
import app.aaps.plus.home.shots.variants.sheets.sheetVariants

/** Draws the whole screen under the system bars, with its own page color and insets, as [HomeContent] does. */
internal typealias HomeVariant = @Composable (state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) -> Unit

/** The names are those of `--variants`. */
internal val homeVariants: Map<String, HomeVariant> = mapOf<String, HomeVariant>(
    "current" to { state, callbacks, graph -> HomeContent(state, callbacks) { room -> graph.Present(room) } },
    "final" to { state, callbacks, graph -> HomeContent(state, callbacks) { room -> FinalGraph(graph.data, graph.window, graph.mmol, room) } },
    "grid" to { state, callbacks, graph -> Grid(state, callbacks, graph) },
    "grid2" to { state, callbacks, graph -> Grid2(state, callbacks, graph) },
    "grid3" to { state, callbacks, graph -> Grid3(state, callbacks, graph) },
    "grid4" to { state, callbacks, graph -> Grid4(state, callbacks, graph) }
) + sheetVariants

/** [data] is for a variant that draws its own graph. */
internal class ShotGraph(val data: GraphData, val window: GraphWindow, val mmol: Boolean) {

    /** The graph is worked out on another thread, so the picture has to wait for it. */
    var awaited = false
        private set
    var pictures = 0
        private set

    /** The present graph. [room] is the height left for it without the first lane, 0 for a height of its own. */
    @Composable
    fun Present(room: Dp) {
        awaited = true
        HomeGraph(data, window, mmol, room, firstScene = null, onScene = { pictures++ }, onRange = {}, onInteraction = {})
    }
}
