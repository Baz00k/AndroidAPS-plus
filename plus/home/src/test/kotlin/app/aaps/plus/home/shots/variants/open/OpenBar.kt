package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.plus.home.CALCULATOR_KEY
import app.aaps.plus.home.HomeAction
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeEntry
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.R
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.whyOff

/**
 * More, Carbs, Insulin and the Calculator always stand in the lowest row, in the same places. The actions the user adds
 * get a row above them. Only the Calculator is filled.
 */
@Composable
internal fun Bar(state: HomeState, callbacks: HomeCallbacks) {
    val entries = state.actions.entries
    val carbs = entries.find { it.needs == HomeAction.CARBS && it.canBeInBar }
    val insulin = entries.find { it.needs == HomeAction.INSULIN && it.canBeInBar }
    val calculator = entries.find { it.key == CALCULATOR_KEY }
    val added = state.actions.bar - setOfNotNull(carbs, insulin, calculator)
    val height = if (isBigText) 72.dp else Grid.dose
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Grid.margin, vertical = Grid.gap),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (added.isNotEmpty()) Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
                for (entry in added) EntryButton(state, entry, callbacks, Modifier.weight(1f))
            }
            Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
                SmallButton(Icons.Filled.MoreHoriz, stringResource(R.string.home_more), whyOff = null, callbacks.onMore, Modifier.weight(1f))
                for (entry in listOfNotNull(carbs, insulin)) EntryButton(state, entry, callbacks, Modifier.weight(1f))
                if (calculator != null) CalculatorButton(state, calculator, stacked = isBigText, callbacks, Modifier.weight(if (isBigText) 1.7f else 2.2f))
            }
        }
    }
}

@Composable
private fun EntryButton(state: HomeState, entry: HomeEntry, callbacks: HomeCallbacks, modifier: Modifier) {
    val availability = state.availabilityOf(entry)
    SmallButton(
        icon = entry.icon,
        text = entry.label(availability, short = true),
        whyOff = availability.whyOff(entry.label(availability), LocalResources.current)?.sentence,
        onClick = { callbacks.onUse(entry.opens) },
        modifier = modifier
    )
}

@Composable
private fun SmallButton(icon: ImageVector, text: String, whyOff: String?, onClick: () -> Unit, modifier: Modifier) = Surface(
    onClick = onClick,
    shape = RoundedCornerShape(16.dp),
    color = Color.Transparent,
    contentColor = if (whyOff == null) MaterialTheme.colorScheme.onSurface else quietest,
    modifier = modifier.semantics {
        role = Role.Button
        if (whyOff != null) stateDescription = whyOff
    }
) { IconOverText(icon, text) }

@Composable
private fun IconOverText(icon: ImageVector, text: String) = Column(Modifier.fillMaxSize(), Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
    Text(text, style = Type.small.copy(fontSize = largeText(12, 0.4f), lineHeight = 1.15.em), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun CalculatorButton(state: HomeState, entry: HomeEntry, stacked: Boolean, callbacks: HomeCallbacks, modifier: Modifier) {
    val availability = state.availabilityOf(entry)
    val name = entry.label(availability)
    val whyOff = availability.whyOff(name, LocalResources.current)
    Surface(
        onClick = { callbacks.onUse(entry.opens) },
        shape = CircleShape,
        color = if (whyOff == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (whyOff == null) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics {
            role = Role.Button
            if (whyOff != null) stateDescription = whyOff.sentence
        }
    ) {
        if (stacked) IconOverText(entry.icon, name)
        else Row(Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Icon(entry.icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
        }
    }
}
