package app.aaps.plus.home.graph

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.aaps.plus.home.MoveButton
import app.aaps.plus.home.R
import app.aaps.plus.home.SettingCard
import app.aaps.plus.home.SettingRow
import app.aaps.plus.home.SheetHeading
import app.aaps.plus.home.SwitchRow
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText

/** The part of Customize for the graph. Every change is stored at once. */
@Composable
internal fun GraphSection(choices: GraphChoices, onChange: (GraphChoices) -> Unit) {
    SheetHeading(stringResource(R.string.home_customize_on_graph))
    SettingCard {
        SwitchRow(stringResource(R.string.home_other_forecasts), stringResource(R.string.home_other_forecasts_meaning), choices.otherForecasts) {
            onChange(choices.copy(otherForecasts = it))
        }
    }
    if (choices.lanes.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_under_graph))
        Lanes(choices.lanes) { lane, name, meaning ->
            val position = choices.lanes.indexOf(lane)
            SettingRow(name, meaning, controlsBelow = isBigText) {
                MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.home_a11y_move_up, name), enabled = position > 0) { onChange(choices.moved(lane, -1)) }
                MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.home_a11y_move_down, name), enabled = position < choices.lanes.lastIndex) { onChange(choices.moved(lane, 1)) }
                Switch(checked = true, onCheckedChange = { onChange(choices.without(lane)) }, modifier = Modifier.semantics { contentDescription = name })
            }
        }
    }
    if (choices.notShown.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_more_graphs))
        Lanes(choices.notShown) { lane, name, meaning -> SwitchRow(name, meaning, checked = false) { onChange(choices.with(lane)) } }
    }
}

@Composable
private fun Lanes(lanes: List<LaneKind>, row: @Composable (lane: LaneKind, name: String, meaning: String) -> Unit) = SettingCard {
    lanes.forEachIndexed { index, lane ->
        // The row moves with its lane, and so does the focus of a screen reader.
        key(lane) {
            if (index > 0) HorizontalDivider(color = homeColors.cardEdge)
            row(lane, stringResource(lane.label), stringResource(lane.meaning))
        }
    }
}
