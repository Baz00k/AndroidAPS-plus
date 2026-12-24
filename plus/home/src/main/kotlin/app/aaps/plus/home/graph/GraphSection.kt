package app.aaps.plus.home.graph

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import app.aaps.plus.home.R
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetHeading
import app.aaps.plus.home.ShownRow
import app.aaps.plus.home.SwitchRow

/** The part of Customize for the graph. Every change is stored at once. */
@Composable
internal fun GraphSection(choices: GraphChoices, onChange: (GraphChoices) -> Unit) {
    SheetHeading(stringResource(R.string.home_customize_on_graph))
    SheetGroup {
        SwitchRow(stringResource(R.string.home_other_forecasts), stringResource(R.string.home_other_forecasts_meaning), choices.otherForecasts) {
            onChange(choices.copy(otherForecasts = it))
        }
    }
    if (choices.lanes.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_under_graph))
        SheetGroup {
            choices.lanes.forEachIndexed { position, lane ->
                // The row moves with its lane, and so does the focus of a screen reader.
                key(lane) {
                    val name = stringResource(lane.label)
                    ShownRow(
                        name, stringResource(lane.meaning), icon = null, position, choices.lanes.lastIndex,
                        toStart = stringResource(R.string.home_a11y_move_up, name),
                        toEnd = stringResource(R.string.home_a11y_move_down, name),
                        onMove = { onChange(choices.moved(lane, it)) },
                        onHide = { onChange(choices.without(lane)) }
                    )
                }
            }
        }
    }
    if (choices.notShown.isNotEmpty()) {
        SheetHeading(stringResource(R.string.home_customize_more_graphs))
        SheetGroup {
            for (lane in choices.notShown) key(lane) { SwitchRow(stringResource(lane.label), stringResource(lane.meaning), checked = false) { onChange(choices.with(lane)) } }
        }
    }
}
