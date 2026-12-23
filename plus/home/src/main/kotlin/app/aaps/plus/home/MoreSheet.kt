package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** [attention] says what the user has to do there, null when nothing waits. */
internal class MoreItem(val label: String, val icon: ImageVector, val attention: String? = null, val onClick: () -> Unit)

/** Every action home does not show itself. [attention] is what waits for the user, above the groups. */
@Composable
internal fun MoreSheet(state: HomeState, attention: List<MoreItem>, onUse: (HomeEntry) -> Unit, onCustomize: () -> Unit, onDismiss: () -> Unit) {
    SheetFrame(
        title = stringResource(R.string.home_more_title),
        onDismiss = onDismiss,
        headerAction = {
            TextButton(onClick = onCustomize) {
                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(24.dp))
                Text(stringResource(R.string.home_customize), style = homeText(largeText(14, 0.6f)))
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in attention) Tile(
                label = item.label,
                detail = item.attention,
                icon = item.icon,
                tint = MaterialTheme.colorScheme.primary,
                off = false,
                onClick = {
                    onDismiss()
                    item.onClick()
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
        for ((group, entries) in state.actions.more) {
            SheetHeading(stringResource(group.label))
            Tiles(entries) { entry, modifier ->
                val availability = state.availabilityOf(entry)
                val label = entry.label(availability)
                val whyOff = availability.whyOff(label, LocalResources.current)
                Tile(
                    label = label,
                    detail = when {
                        whyOff == null                       -> entry.detail
                        // The reason is about the amount, so it needs it.
                        availability is Availability.Refused -> listOfNotNull(entry.detail, whyOff.short).joinToString("\n")
                        else                                 -> whyOff.short
                    },
                    icon = entry.icon,
                    tint = if (whyOff == null) MaterialTheme.colorScheme.primary else homeColors.old,
                    off = whyOff != null,
                    onClick = {
                        onDismiss()
                        onUse(entry)
                    },
                    modifier = modifier
                )
            }
        }
    }
}

/** Two columns, or one where large text needs the width. */
@Composable
private fun Tiles(entries: List<HomeEntry>, tile: @Composable (HomeEntry, Modifier) -> Unit) {
    val columns = if (isBigText) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in entries.chunked(columns)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (entry in row) tile(entry, Modifier.weight(1f).fillMaxHeight())
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Tile(label: String, detail: String?, icon: ImageVector, tint: Color, off: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (off) Color.Transparent else homeColors.card,
        contentColor = if (off) homeColors.old else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, homeColors.cardEdge),
        modifier = modifier.semantics {
            role = Role.Button
            // On the button itself: a text still below the edge of the sheet is not there for a screen reader.
            text = AnnotatedString(label)
            if (!detail.isNullOrEmpty()) stateDescription = detail.replace("\n", ", ")
        }
    ) {
        Row(
            modifier = Modifier
                .clearAndSetSemantics { }
                .heightIn(min = 56.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = homeText(14.sp))
                if (!detail.isNullOrEmpty()) Text(detail, style = homeText(12.sp), color = if (off) homeColors.old else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
