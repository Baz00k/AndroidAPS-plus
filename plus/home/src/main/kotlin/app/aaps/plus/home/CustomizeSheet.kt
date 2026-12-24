package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.graph.GraphChoices
import app.aaps.plus.home.graph.GraphSection

private enum class CustomizePart(@StringRes val label: Int) { BAR(R.string.home_customize_bar_tab), GRAPH(R.string.home_customize_graph_tab) }

/** What the user can change on home. Each part has a tab, so that none lies below the long list of another. */
@Composable
internal fun CustomizeSheet(
    state: HomeState,
    onBarChange: (List<String>) -> Unit,
    graph: GraphChoices,
    onGraphChange: (GraphChoices) -> Unit,
    onDismiss: () -> Unit
) {
    var part by rememberSaveable { mutableStateOf(CustomizePart.BAR) }
    SheetFrame(stringResource(R.string.home_customize_title), onDismiss) {
        SecondaryTabRow(part.ordinal, containerColor = Color.Transparent) {
            for (choice in CustomizePart.entries) Tab(
                selected = part == choice,
                onClick = { part = choice },
                modifier = Modifier.heightIn(min = 48.dp),
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ) { Text(stringResource(choice.label), style = labelStyle.copy(fontWeight = FontWeight.Medium), textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp)) }
        }
        when (part) {
            CustomizePart.BAR   -> ActionBarSection(state, onBarChange)
            CustomizePart.GRAPH -> GraphSection(graph, onGraphChange)
        }
    }
}

/** Every change is stored at once, and home behind the sheet follows. */
@Composable
internal fun ActionBarSection(state: HomeState, onBarChange: (List<String>) -> Unit) {
    val actions = state.actions
    SheetHeading(stringResource(R.string.home_customize_bar, MAX_BAR_ACTIONS))
    Surface(Modifier.padding(bottom = HomeGrid.gap).clearAndSetSemantics { }, MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
        ActionBar(state, onUse = {}, onMore = {}, modifier = Modifier.padding(HomeGrid.gap))
    }
    if (actions.bar.isNotEmpty()) SheetGroup {
        actions.bar.forEachIndexed { position, entry ->
            key(entry.key) {
                val name = entry.label(state.availabilityOf(entry))
                ShownRow(
                    name, entry.barDetail(), entry.icon, position, actions.bar.lastIndex,
                    toStart = stringResource(R.string.home_a11y_move_earlier, name),
                    toEnd = stringResource(R.string.home_a11y_move_later, name),
                    onMove = { onBarChange(actions.moved(entry.key, it)) },
                    onHide = { onBarChange(actions.without(entry.key)) }
                )
            }
        }
    }
    for ((group, entries) in actions.notInBar) {
        SheetHeading(stringResource(group.label))
        SheetGroup {
            for (entry in entries) SwitchRow(entry.label(state.availabilityOf(entry)), entry.barDetail(), checked = false, entry.icon, enabled = !actions.barIsFull) { onBarChange(actions.with(entry.key)) }
        }
    }
}

@Composable
private fun HomeEntry.barDetail(): String? = if (onCard) stringResource(R.string.home_also_on_card) else detail

/** What is on home now: it can be moved among the others, by -1 or 1, and switched off. */
@Composable
@Suppress("LongParameterList")
internal fun ShownRow(name: String, detail: String?, icon: ImageVector?, position: Int, last: Int, toStart: String, toEnd: String, onMove: (Int) -> Unit, onHide: () -> Unit) = SheetItem {
    val controls = @Composable {
        MoveButton(Icons.Filled.ArrowUpward, toStart, enabled = position > 0) { onMove(-1) }
        MoveButton(Icons.Filled.ArrowDownward, toEnd, enabled = position < last) { onMove(1) }
        Switch(checked = true, onCheckedChange = { onHide() }, modifier = Modifier.padding(start = 4.dp).semantics { contentDescription = name })
    }
    Column {
        ItemRow(minHeight = 64.dp) {
            if (icon != null) ItemIcon(icon)
            ItemText(name, detail, Modifier.weight(1f).semantics(mergeDescendants = true) { })
            if (!isBigText) Row(verticalAlignment = Alignment.CenterVertically) { controls() }
        }
        if (isBigText) Row(Modifier.fillMaxWidth().padding(end = HomeGrid.tilePadding), Arrangement.End, Alignment.CenterVertically) { controls() }
    }
}

/** A setting with nothing but its switch: all of the row switches it, and a screen reader stops there once. */
@Composable
internal fun SwitchRow(name: String, detail: String?, checked: Boolean, icon: ImageVector? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) = SheetItem {
    ItemRow(Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)) {
        if (icon != null) ItemIcon(icon)
        ItemText(name, detail, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun MoveButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = description) }
