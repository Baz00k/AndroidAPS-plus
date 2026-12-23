package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The user's actions and More. The Calculator is wide while there is room, and More is always there. */
@Composable
internal fun ActionBar(state: HomeState, onUse: (HomeEntry) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val big = isBigText
    val fontScale = LocalDensity.current.fontScale
    val bar = state.actions.bar
    val wide = bar.any { it.key == CALCULATOR_KEY } && bar.size <= if (big) 1 else 2
    val height = if (big) 70.dp else 56.dp
    BoxWithConstraints(modifier) {
        val narrowest = (62 * (1 + (fontScale - 1) * 0.6f)).dp
        val fitting = if (wide) bar.size + 1 else ((maxWidth + GAP) / (narrowest + GAP)).toInt().coerceAtLeast(1)
        val rows = (bar.size + fitting) / fitting
        val perRow = (bar.size + rows) / rows
        Column(verticalArrangement = Arrangement.spacedBy(GAP)) {
            // Null is More.
            for (row in (bar + null).chunked(perRow)) Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                for (entry in row) {
                    val calculator = entry?.key == CALCULATOR_KEY
                    val size = when {
                        !wide      -> Modifier.weight(1f)
                        calculator -> Modifier.weight(1f)
                        else       -> Modifier.width(if (big) 104.dp else 84.dp)
                    }.fillMaxHeight()
                    if (entry == null) MoreButton(state.moreNeedsAttention, onMore, size)
                    else EntryButton(entry, state.availabilityOf(entry), wide = wide && calculator, { onUse(entry) }, size)
                }
            }
        }
    }
}

@Composable
private fun EntryButton(entry: HomeEntry, availability: Availability, wide: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val calculator = entry.key == CALCULATOR_KEY
    val name = entry.label(availability)
    val whyOff = availability.whyOff(name, LocalResources.current)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = when {
            whyOff != null -> Color.Transparent
            calculator     -> MaterialTheme.colorScheme.primary
            else           -> MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = when {
            whyOff != null -> homeColors.old
            calculator     -> MaterialTheme.colorScheme.onPrimary
            else           -> MaterialTheme.colorScheme.onSecondaryContainer
        },
        border = if (whyOff == null) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.semantics {
            role = Role.Button
            if (whyOff != null) stateDescription = whyOff.sentence
        }
    ) {
        if (wide) Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isBigText) 6.dp else 10.dp, Alignment.CenterHorizontally)
        ) {
            Icon(entry.icon, contentDescription = null, modifier = Modifier.size(if (isBigText) 32.dp else 24.dp))
            Text(name, style = homeText(largeText(18, 0.8f), FontWeight.Medium), maxLines = 1)
        } else SmallButtonContent {
            Icon(entry.icon, contentDescription = null, modifier = Modifier.size(24.dp))
            SmallLabel(entry.label(availability, short = true), Modifier.clearAndSetSemantics { contentDescription = name })
        }
    }
}

@Composable
private fun MoreButton(needsAttention: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val attention = if (needsAttention) stringResource(R.string.home_more_needs_attention) else null
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier.semantics {
            role = Role.Button
            if (attention != null) stateDescription = attention
        }
    ) {
        Box {
            SmallButtonContent {
                Icon(Icons.Filled.MoreHoriz, contentDescription = null, modifier = Modifier.size(24.dp))
                SmallLabel(stringResource(R.string.home_more))
            }
            if (attention != null) Badge(Modifier.align(Alignment.TopEnd).padding(10.dp))
        }
    }
}

@Composable
private fun SmallButtonContent(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 2.dp), Arrangement.Center, Alignment.CenterHorizontally) { content() }
}

@Composable
private fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = homeText(largeText(12, 0.4f), FontWeight.Medium).copy(hyphens = Hyphens.Auto, textAlign = TextAlign.Center),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

private val GAP = 8.dp
