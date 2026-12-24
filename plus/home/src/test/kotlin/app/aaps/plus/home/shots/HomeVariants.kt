package app.aaps.plus.home.shots

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.shots.variants.review.ReviewContent
import app.aaps.plus.home.shots.variants.review.ReviewLook
import app.aaps.plus.home.HomeContent
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.HomeGraph

/** Draws the whole screen under the system bars, with its own page color and insets, as [HomeContent] does. */
internal typealias HomeVariant = @Composable (state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) -> Unit

/** The names are those of `--variants`. */
internal val homeVariants: Map<String, HomeVariant> = mapOf(
    "current" to { state, callbacks, graph -> HomeContent(state, callbacks) { room -> graph.Present(room) } },
    "carbs" to review(ReviewLook(carbsFirst = true, carbsBeforeCalculator = true)),
    "quiet" to review(ReviewLook(calm = true)),
    "old" to review(ReviewLook(readableOld = true)),
    "age" to review(ReviewLook(age = true)),
    "review" to review(ReviewLook(carbsFirst = true, carbsBeforeCalculator = true, calm = true, readableOld = true, age = true))
)

private fun review(look: ReviewLook): HomeVariant = { state, callbacks, graph -> ReviewContent(look, state, callbacks) { room -> graph.Present(room) } }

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
