package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.shots.ShotGraph

/**
 * Direction C: no cards. What is known lies on the page as figures; what can be changed is a chip; what gives a dose is
 * in the bar. The graph takes all the height that is left.
 */
@Composable
internal fun OpenHome(state: HomeState, callbacks: HomeCallbacks, graph: ShotGraph) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.statusBarsPadding()) {
            val narrow = maxWidth < Grid.narrow
            val scrolls = isBigText || maxHeight < 560.dp
            val content = Modifier.padding(horizontal = Grid.margin)
            val values: @Composable () -> Unit = {
                Column(content, verticalArrangement = Arrangement.spacedBy(Grid.group)) {
                    Figures(state, graph.data, narrow, callbacks)
                    TherapyChips(state.therapy, callbacks.onOpen)
                }
                Spacer(Modifier.height(Grid.group))
            }
            Column {
                TopBar(state, callbacks, narrow)
                GlucoseHeader(state, narrow, callbacks.onOpen, content)
                if (!scrolls) values()
                BoxWithConstraints(Modifier.weight(1f)) {
                    val room = maxHeight
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        if (scrolls) values()
                        OpenGraph(graph, room = room.takeUnless { scrolls }, modifier = content)
                        if (scrolls) RangeChoice(graph.window, content)
                    }
                }
                if (!scrolls) RangeChoice(graph.window, content)
                Bar(state, callbacks)
            }
        }
    }
}
