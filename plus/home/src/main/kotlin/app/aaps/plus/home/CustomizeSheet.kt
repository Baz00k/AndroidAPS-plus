package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the user can change on home. Each part is a section of its own. */
@Composable
internal fun CustomizeSheet(state: HomeState, onBarChange: (List<String>) -> Unit, onDismiss: () -> Unit) {
    SheetFrame(stringResource(R.string.home_customize_title), onDismiss) {
        ActionBarSection(state, onBarChange)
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
    if (actions.bar.isNotEmpty()) Rows(actions.bar, state, controlsBelow = isBigText) { entry, name ->
        val position = actions.bar.indexOf(entry)
        MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.home_a11y_move_earlier, name), enabled = position > 0) { onBarChange(actions.moved(entry.key, -1)) }
        MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.home_a11y_move_later, name), enabled = position < actions.bar.lastIndex) { onBarChange(actions.moved(entry.key, 1)) }
        Switch(checked = true, onCheckedChange = { onBarChange(actions.without(entry.key)) }, modifier = Modifier.semantics { contentDescription = name })
    }
    for ((group, entries) in actions.notInBar) {
        SheetHeading(stringResource(group.label))
        Rows(entries, state) { entry, name ->
            Switch(
                checked = false,
                onCheckedChange = { onBarChange(actions.with(entry.key)) },
                enabled = !actions.barIsFull,
                modifier = Modifier.semantics { contentDescription = name }
            )
        }
    }
}

@Composable
private fun Rows(entries: List<HomeEntry>, state: HomeState, controlsBelow: Boolean = false, controls: @Composable RowScope.(HomeEntry, String) -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = homeColors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, homeColors.cardEdge)
    ) {
        Column {
            entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(color = homeColors.cardEdge)
                val name = entry.label(state.availabilityOf(entry))
                val detail = if (entry.onCard) stringResource(R.string.home_also_on_card) else entry.detail
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(entry.icon, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(24.dp))
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(name, style = homeText(14.sp))
                        if (!detail.isNullOrEmpty()) Text(detail, style = homeText(12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!controlsBelow) controls(entry, name)
                }
                if (controlsBelow) Row(Modifier.fillMaxWidth().padding(end = 12.dp), Arrangement.End, Alignment.CenterVertically) { controls(entry, name) }
            }
        }
    }
}

@Composable
private fun MoveButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = description) }
}
