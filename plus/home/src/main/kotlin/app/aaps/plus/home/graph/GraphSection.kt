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
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText

/** The part of Customize for the graph. Every change is stored at once. */
@Composable
internal fun GraphSection(choices: GraphChoices, onChange: (GraphChoices) -> Unit) {
    SheetHeading(stringResource(R.string.home_customize_on_graph))
    SettingCard {
        val name = stringResource(R.string.home_other_forecasts)
        SettingRow(name, stringResource(R.string.home_other_forecasts_meaning), controlsBelow = false) {
            NamedSwitch(name, choices.otherForecasts) { onChange(choices.copy(otherForecasts = it)) }
        }
    }
    if (choices.lanes.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_under_graph))
        Lanes(choices.lanes, controlsBelow = isBigText) { lane, name ->
            val position = choices.lanes.indexOf(lane)
            MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.home_a11y_move_up, name), enabled = position > 0) { onChange(choices.moved(lane, -1)) }
            MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.home_a11y_move_down, name), enabled = position < choices.lanes.lastIndex) { onChange(choices.moved(lane, 1)) }
            NamedSwitch(name, checked = true) { onChange(choices.without(lane)) }
        }
    }
    if (choices.notShown.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_more_graphs))
        Lanes(choices.notShown, controlsBelow = false) { lane, name -> NamedSwitch(name, checked = false) { onChange(choices.with(lane)) } }
    }
}

@Composable
private fun Lanes(lanes: List<LaneKind>, controlsBelow: Boolean, controls: @Composable (LaneKind, String) -> Unit) = SettingCard {
    lanes.forEachIndexed { index, lane ->
        // The row moves with its lane, and so does the focus of a screen reader.
        key(lane) {
            if (index > 0) HorizontalDivider(color = homeColors.cardEdge)
            val name = stringResource(lane.label)
            SettingRow(name, stringResource(lane.meaning), controlsBelow) { controls(lane, name) }
        }
    }
}

@Composable
private fun NamedSwitch(name: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    Switch(checked, onChange, Modifier.semantics { contentDescription = name })
