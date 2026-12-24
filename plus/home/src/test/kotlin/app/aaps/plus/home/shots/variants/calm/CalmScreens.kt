package app.aaps.plus.home.shots.variants.calm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.shots.ShotGraph
import app.aaps.plus.home.shots.variants.grid.GridGraph
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.isLargeText

/** Six equal tiles, and the range choice over the graph. */
@Composable
internal fun Grid2(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) =
    CalmScreen(state, callbacks, graph, setup = TileRank.MAIN, rangeUnderGraph = false)

/** Four tiles for what changes through the day. Profile and supplies are quiet words in the same two columns, and the graph follows them at once. */
@Composable
internal fun Grid3(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) =
    CalmScreen(state, callbacks, graph, setup = TileRank.QUIET, rangeUnderGraph = !isLargeText)

/** As [Grid2], with a graph that takes the whole width. */
@Composable
internal fun Grid4(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) =
    CalmScreen(state, callbacks, graph, setup = TileRank.MAIN, rangeUnderGraph = false, wide = true)

@Composable
private fun CalmScreen(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph, setup: TileRank, rangeUnderGraph: Boolean, wide: Boolean = false) =
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            CalmTopBar(state, callbacks)
            CalmHeader(state.glucose, forecastEnd(graph.data), callbacks.onOpen, Modifier.padding(horizontal = GridSize.margin))
            val range = @Composable { RangeChoice(graph.window.range, onRange = { graph.window.show(it, graph.data.now) }, modifier = Modifier.padding(horizontal = GridSize.margin)) }
            BoxWithConstraints(Modifier.weight(1f)) {
                val columns = if (isLargeText) 1 else 2
                val rows = therapyTiles(state, callbacks).chunked(columns).map { it to TileRank.MAIN } + setupTiles(state, callbacks).chunked(columns).map { it to setup }
                var room = maxHeight - GridSize.gap * rows.size - if (rangeUnderGraph) GridSize.gap else RANGE_HEIGHT
                for ((_, rank) in rows) room -= rank.height()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Column(Modifier.padding(horizontal = GridSize.margin).padding(bottom = GridSize.gap), verticalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                        for ((row, rank) in rows) Row(horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                            for (tile in row) Tile(tile, rank, Modifier.weight(1f))
                        }
                    }
                    if (rangeUnderGraph) Spacer(Modifier.height(GridSize.gap)) else range()
                    if (wide) WideGraph(graph.data, graph.window, graph.mmol, room)
                    else Column(Modifier.padding(horizontal = GridSize.margin)) { GridGraph(graph.data, graph.window.range, graph.mmol, room, calm = true) }
                }
            }
            if (rangeUnderGraph) range()
            CalmActionBar(state, callbacks, Modifier.padding(horizontal = GridSize.margin).padding(top = if (rangeUnderGraph) 4.dp else 8.dp, bottom = 8.dp))
        }
    }

/** The choice is 32 dp high in a touch target of 48. */
private val RANGE_HEIGHT = 48.dp
