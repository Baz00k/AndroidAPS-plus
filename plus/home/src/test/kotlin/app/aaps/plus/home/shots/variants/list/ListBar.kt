package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.CALCULATOR_KEY
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeEntry
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.R
import app.aaps.plus.home.homeText
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.whyOff

/** A docked bar with one filled action. The user's other actions and More are plain, all built alike. */
@Composable
internal fun BottomBar(state: HomeState, callbacks: HomeCallbacks) {
    val bar = state.actions.bar
    val wide = bar.size <= 2
    // Null is More. Large text takes two rows rather than cut a name off.
    val rows = if (isBigText && bar.size > 2) (bar + null).chunked(3) else listOf(bar + null)
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding().fillMaxWidth().padding(horizontal = MARGIN, vertical = 4.dp), Arrangement.spacedBy(4.dp)) {
            for (row in rows) Row(verticalAlignment = Alignment.CenterVertically) {
                for (entry in row) {
                    val calculator = entry?.key == CALCULATOR_KEY
                    when {
                        entry == null      -> BarItem(Icons.Filled.MoreHoriz, stringResource(R.string.home_more), callbacks.onMore, if (wide) Modifier.widthIn(min = 76.dp) else Modifier.weight(1f))
                        calculator && wide -> WideAction(state, entry, { callbacks.onUse(entry.opens) }, Modifier.weight(1f))
                        else               -> EntryItem(state, entry, filled = calculator, { callbacks.onUse(entry.opens) }, if (wide) Modifier.widthIn(min = 72.dp) else Modifier.weight(1f))
                    }
                }
                repeat(rows.first().size - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun WideAction(state: HomeState, entry: HomeEntry, onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val availability = state.availabilityOf(entry)
    val name = entry.label(availability)
    val whyOff = availability.whyOff(name, LocalResources.current)
    Button(
        // Stays a button while it is off: a tap says why.
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 24.dp),
        colors = if (whyOff == null) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(scheme.surfaceContainerHighest, scheme.onSurfaceVariant),
        modifier = modifier.heightIn(min = 56.dp).semantics { if (whyOff != null) stateDescription = whyOff.sentence }
    ) {
        Icon(entry.icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(24.dp))
        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

@Composable
private fun EntryItem(state: HomeState, entry: HomeEntry, filled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val availability = state.availabilityOf(entry)
    val whyOff = availability.whyOff(entry.label(availability), LocalResources.current)
    BarItem(entry.icon, entry.label(availability, short = true), onClick, modifier.semantics { if (whyOff != null) stateDescription = whyOff.sentence }, filled && whyOff == null)
}

@Composable
private fun BarItem(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier, filled: Boolean = false) = Surface(
    onClick = onClick,
    shape = if (filled) MaterialTheme.shapes.large else CircleShape,
    color = if (filled) MaterialTheme.colorScheme.primary else Color.Transparent,
    contentColor = if (filled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.semantics { role = Role.Button }
) {
    Column(Modifier.heightIn(min = 56.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Text(label, style = homeText(largeText(12, 0.4f), FontWeight.Medium).copy(textAlign = TextAlign.Center, hyphens = Hyphens.Auto), maxLines = 2)
    }
}
