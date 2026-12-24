package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString

/** [attention] says what the user has to do there, null when nothing waits. */
internal class MoreItem(val label: String, val icon: ImageVector, val attention: String? = null, val onClick: () -> Unit)

/** Every action home does not show itself. [attention] is what waits for the user, above the groups. */
@Composable
internal fun MoreSheet(state: HomeState, attention: List<MoreItem>, onUse: (HomeEntry) -> Unit, onCustomize: () -> Unit, onDismiss: () -> Unit) {
    SheetFrame(
        title = stringResource(R.string.home_more_title),
        onDismiss = onDismiss,
        headerAction = { WordButton(stringResource(R.string.home_customize), icon = Icons.Filled.Tune, style = labelStyle.copy(fontSize = largeText(14, 0.5f)), onClick = onCustomize) }
    ) {
        if (attention.isNotEmpty()) SheetGroup {
            for (item in attention) Action(item.label, item.attention, item.icon, off = false, onClick = {
                onDismiss()
                item.onClick()
            })
        }
        // Two columns as on home, or one where large text needs the width. A single last entry takes the whole row.
        val columns = if (isBigText) 1 else 2
        for ((group, entries) in state.actions.more) {
            SheetHeading(stringResource(group.label))
            SheetGroup {
                for (row in entries.chunked(columns)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(SheetGap)) {
                    for (entry in row) EntryAction(entry, state.availabilityOf(entry), Modifier.weight(1f).fillMaxHeight()) {
                        onDismiss()
                        onUse(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryAction(entry: HomeEntry, availability: Availability, modifier: Modifier, onClick: () -> Unit) {
    val label = entry.label(availability)
    val whyOff = availability.whyOff(label, LocalResources.current)
    val detail = when {
        whyOff == null                       -> entry.detail
        // The reason is about the amount, so it needs it.
        availability is Availability.Refused -> listOfNotNull(entry.detail, whyOff.short).joinToString("\n")
        else                                 -> whyOff.short
    }
    Action(label, detail, entry.icon, off = whyOff != null, onClick, modifier)
}

@Composable
private fun Action(label: String, detail: String?, icon: ImageVector, off: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    SheetItem(
        modifier = modifier.semantics {
            // On the button itself: a text still below the edge of the sheet is not there for a screen reader.
            text = AnnotatedString(label)
            if (!detail.isNullOrEmpty()) stateDescription = detail.replace("\n", ", ")
        },
        contentColor = if (off) homeColors.old else scheme.onSurface,
        onClick = onClick
    ) {
        ItemRow(Modifier.clearAndSetSemantics { }) {
            ItemIcon(icon, if (off) homeColors.old else scheme.primary)
            ItemText(label, detail, Modifier.weight(1f), quiet = if (off) homeColors.old else scheme.onSurfaceVariant)
        }
    }
}
