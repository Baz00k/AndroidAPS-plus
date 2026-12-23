package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            ) { Text(stringResource(choice.label), style = homeText(14.sp, FontWeight.Medium), textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp)) }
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
    BoxWithConstraints(Modifier.padding(bottom = 8.dp).clearAndSetSemantics { }) {
        // The frame stands out by its padding, so that the bar in it is as wide as on home and wraps the same.
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = homeColors.page,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.requiredWidth(maxWidth + 16.dp)
        ) {
            ActionBar(state, onUse = {}, onMore = {}, modifier = Modifier.padding(8.dp))
        }
    }
    if (actions.bar.isNotEmpty()) Rows(actions.bar, state) { entry, name, detail ->
        val position = actions.bar.indexOf(entry)
        SettingRow(name, detail, controlsBelow = isBigText, entry.icon) {
            MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.home_a11y_move_earlier, name), enabled = position > 0) { onBarChange(actions.moved(entry.key, -1)) }
            MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.home_a11y_move_later, name), enabled = position < actions.bar.lastIndex) { onBarChange(actions.moved(entry.key, 1)) }
            Switch(checked = true, onCheckedChange = { onBarChange(actions.without(entry.key)) }, modifier = Modifier.semantics { contentDescription = name })
        }
    }
    for ((group, entries) in actions.notInBar) {
        SheetHeading(stringResource(group.label))
        Rows(entries, state) { entry, name, detail ->
            SwitchRow(name, detail, checked = false, entry.icon, enabled = !actions.barIsFull) { onBarChange(actions.with(entry.key)) }
        }
    }
}

@Composable
private fun Rows(entries: List<HomeEntry>, state: HomeState, row: @Composable (entry: HomeEntry, name: String, detail: String?) -> Unit) = SettingCard {
    entries.forEachIndexed { index, entry ->
        if (index > 0) HorizontalDivider(color = homeColors.cardEdge)
        val name = entry.label(state.availabilityOf(entry))
        val detail = if (entry.onCard) stringResource(R.string.home_also_on_card) else entry.detail
        row(entry, name, detail)
    }
}

@Composable
internal fun SettingCard(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = RoundedCornerShape(16.dp),
    color = homeColors.card,
    contentColor = MaterialTheme.colorScheme.onSurface,
    border = BorderStroke(1.dp, homeColors.cardEdge)
) { Column(content = content) }

@Composable
internal fun SettingRow(name: String, detail: String?, controlsBelow: Boolean, icon: ImageVector? = null, controls: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingText(name, detail, icon, Modifier.semantics(mergeDescendants = true) { })
        if (!controlsBelow) controls()
    }
    if (controlsBelow) Row(Modifier.fillMaxWidth().padding(end = 12.dp), Arrangement.End, Alignment.CenterVertically) { controls() }
}

/** A setting with nothing but its switch: all of the row switches it, and a screen reader stops there once. */
@Composable
internal fun SwitchRow(name: String, detail: String?, checked: Boolean, icon: ImageVector? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    modifier = Modifier
        .fillMaxWidth()
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp)
        .padding(start = 16.dp, end = 12.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    SettingText(name, detail, icon)
    Switch(checked, onCheckedChange = null, enabled = enabled)
}

@Composable
private fun RowScope.SettingText(name: String, detail: String?, icon: ImageVector?, modifier: Modifier = Modifier) {
    if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(24.dp))
    Column(modifier.weight(1f).padding(top = 6.dp, end = 8.dp, bottom = 6.dp)) {
        Text(name, style = homeText(14.sp))
        if (!detail.isNullOrEmpty()) Text(detail, style = homeText(12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun MoveButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = description) }
}
