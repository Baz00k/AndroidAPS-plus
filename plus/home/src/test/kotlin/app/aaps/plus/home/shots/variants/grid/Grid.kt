package app.aaps.plus.home.shots.variants.grid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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

/**
 * Home as six equal tiles in two equal columns. Sizes are those of [GridSize]; every color is a role of the scheme or one
 * of [ClinicalColors].
 */
@Composable
internal fun Grid(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            GridTopBar(state, callbacks)
            GridGlucose(state.glucose, callbacks.onOpen, Modifier.padding(horizontal = GridSize.margin))
            BoxWithConstraints(Modifier.weight(1f)) {
                val columns = if (isLargeText) 1 else 2
                val rows = tilesOf(state, callbacks).chunked(columns)
                val room = maxHeight - (tileHeight() + GridSize.gap) * rows.size - RANGE_ROW
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = GridSize.margin),
                    verticalArrangement = Arrangement.spacedBy(GridSize.gap)
                ) {
                    for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                        for (tile in row) GridTile(tile, Modifier.weight(1f))
                    }
                    RangeButtons(graph.window.range, onRange = { graph.window.show(it, graph.data.now) })
                    GridGraph(graph.data, graph.window.range, graph.mmol, room = room)
                }
            }
            GridActionBar(state, callbacks, Modifier.padding(horizontal = GridSize.margin, vertical = GridSize.gap))
        }
    }
}

/** The range buttons are 40 dp high in a touch target of 48, and a gap follows. */
private val RANGE_ROW = 48.dp + GridSize.gap
