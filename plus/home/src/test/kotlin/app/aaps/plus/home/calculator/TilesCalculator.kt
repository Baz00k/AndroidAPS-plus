package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.calculator.CalculatorEditor.CARB_TIME
import app.aaps.plus.home.calculator.CalculatorEditor.CORRECTION
import app.aaps.plus.home.calculator.CalculatorEditor.GLUCOSE
import app.aaps.plus.home.calculator.CalculatorEditor.MEAL
import app.aaps.plus.home.calculator.CalculatorEditor.NOTES
import app.aaps.plus.home.calculator.CalculatorEditor.PERCENTAGE
import app.aaps.plus.home.calculator.CalculatorEditor.PROFILE
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText

/** Direction B. Carbs on top, below them tiles as on home. A tile with a check counts or not, any other opens where it stands. */
@Composable
internal fun Tiles(state: CalculatorState, callbacks: CalculatorCallbacks, sumOpen: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    Surface(Modifier.fillMaxSize(), color = scheme.surface, contentColor = scheme.onSurface) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding()) {
            TopBar(callbacks)
            // Always in sight, except where large text leaves no room for it.
            if (!isBigText) Box(Modifier.padding(horizontal = HomeGrid.margin).padding(bottom = HomeGrid.gap)) { CarbsField(state, callbacks) }
            Column(
                modifier = Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = HomeGrid.margin),
                verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)
            ) {
                if (isBigText) CarbsField(state, callbacks)
                TileRow(state, CARB_TIME, CORRECTION, { CarbTimeTile(state, callbacks, it) }, { CorrectionTile(state, callbacks, it) })
                CountsHeading(callbacks)
                Joined(state.editor == GLUCOSE, { GlucoseRow(state, callbacks) }) { Panel(left = true) { GlucosePanel(state, callbacks) } }
                TileRow(state, null, null, { SwitchTile(state, CalculatorSwitch.TREND, callbacks, it) }, { SwitchTile(state, CalculatorSwitch.CARBS_ON_BOARD, callbacks, it) })
                TileRow(state, null, null, { SwitchTile(state, CalculatorSwitch.TEMPORARY_TARGET, callbacks, it) }, { SwitchTile(state, CalculatorSwitch.INSULIN_ON_BOARD, callbacks, it) })
                Spacer(Modifier.height(0.dp))
                TileRow(state, PERCENTAGE, MEAL, { PercentageTile(state, callbacks, it) }, { MealTile(state, callbacks, it) })
                TileRow(state, PROFILE, NOTES, { ProfileTile(state, callbacks, it) }, { NotesTile(state, callbacks, it) })
                Spacer(Modifier.height(0.dp))
            }
            DoseArea(state, callbacks)
        }
    }
    if (sumOpen) SumSheet(state)
}

@Composable
private fun TopBar(callbacks: CalculatorCallbacks) = Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") }
    Text("Calculator", style = figureStyle.copy(fontSize = largeText(22, 0.5f)), modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
    IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun CountsHeading(callbacks: CalculatorCallbacks) = Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
    val style = labelStyle.copy(fontWeight = FontWeight.Medium)
    Text("Counted in the dose", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(start = HomeGrid.tilePadding).semantics { heading() })
    TextButton({ callbacks.onOpen(null) }, Modifier.heightIn(max = if (isBigText) 64.dp else 40.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 4.dp)) {
        Text("See the sum", style = style)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}

/** Two equal tiles, or one under the other at large text, with the [Panel] of the one that is open right below. */
@Composable
private fun ColumnScope.TileRow(
    state: CalculatorState, first: CalculatorEditor?, second: CalculatorEditor?, left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit
) {
    val callbacks = CalculatorCallbacks()
    val open = state.editor.takeIf { it != null && (it == first || it == second) }
    @Composable fun Opened() = Panel(left = if (isBigText) null else open == first) { EditorPanel(state, open!!, callbacks) }
    if (isBigText) {
        Joined(open == first && open != null, { left(Modifier.fillMaxWidth()) }) { Opened() }
        Joined(open == second && open != null, { right(Modifier.fillMaxWidth()) }) { Opened() }
    } else Joined(open != null, {
        Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            left(Modifier.weight(1f))
            right(Modifier.weight(1f))
        }
    }) { Opened() }
}

@Composable
private fun Joined(open: Boolean, tiles: @Composable () -> Unit, panel: @Composable () -> Unit) {
    val sight = remember { BringIntoViewRequester() }
    // What was opened comes into sight with its tile.
    if (open) LaunchedEffect(Unit) { sight.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(sight)) {
        tiles()
        if (open) panel()
    }
}
