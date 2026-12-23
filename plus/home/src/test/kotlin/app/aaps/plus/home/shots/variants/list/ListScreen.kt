package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.shots.ShotGraph

/** Direction B: one group of full-width rows. A row names what it opens on the left and says how that stands on the right. */
@Composable
internal fun ListHome(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column {
            Column(Modifier.weight(1f).statusBarsPadding()) {
                TopRow(state, callbacks)
                BoxWithConstraints {
                    val room = maxHeight
                    val width = maxWidth - MARGIN * 2
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        AboveGraph(
                            room = room,
                            above = {
                                Column(Modifier.padding(horizontal = MARGIN)) {
                                    GlucoseHeader(state.glucose, tight = room < TIGHT, onOpen = callbacks.onOpen)
                                    TherapyRows(state, width, callbacks)
                                }
                            },
                            graph = { ListGraph(graph.data, graph.window, graph.mmol, room = it, width = width, modifier = Modifier.padding(horizontal = MARGIN)) }
                        )
                    }
                }
            }
            BottomBar(state, callbacks)
        }
    }
}

/** Measures [above] first, so that [graph] knows what it leaves of [room]. */
@Composable
private fun AboveGraph(room: Dp, above: @Composable () -> Unit, graph: @Composable (room: Dp) -> Unit) = SubcomposeLayout { constraints ->
    val rows = subcompose("above", above).map { it.measure(constraints) }
    val rowsHeight = rows.sumOf { it.height }
    val drawn = subcompose("graph") { graph((room - rowsHeight.toDp()).coerceAtLeast(0.dp)) }.map { it.measure(constraints) }
    layout(constraints.maxWidth, rowsHeight + drawn.sumOf { it.height }) {
        for (row in rows) row.place(0, 0)
        for (picture in drawn) picture.place(0, rowsHeight)
    }
}

/** Below this height under the top row, the space around the glucose goes to the graph. */
private val TIGHT = 640.dp
