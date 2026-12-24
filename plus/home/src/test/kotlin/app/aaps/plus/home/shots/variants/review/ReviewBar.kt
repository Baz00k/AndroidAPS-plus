package app.aaps.plus.home.shots.variants.review

import app.aaps.plus.home.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The user's actions and More, always in one row. Only the Calculator is filled, and it is wide while it is alone. */
@Composable
internal fun ReviewBar(look: ReviewLook, state: HomeState, onUse: (HomeEntry) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val bar = state.actions.bar
    val wide = bar.singleOrNull()?.key == CALCULATOR_KEY
    Row(modifier.height(if (isBigText) 64.dp else 56.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (entry in bar) EntryButton(look.carbsBeforeCalculator && (state.carbs.required != null || (state.glucose as? Glucose.Current)?.range == GlucoseRange.LOW), entry, state.availabilityOf(entry), wide, { onUse(entry) }, Modifier.weight(1f))
        BarButton(
            icon = Icons.Filled.MoreHoriz,
            text = stringResource(R.string.home_more),
            wide = false,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onMore,
            modifier = if (wide) Modifier.width(80.dp) else Modifier.weight(1f)
        )
    }
}

@Composable
private fun EntryButton(quiet: Boolean, entry: HomeEntry, availability: Availability, wide: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val calculator = entry.key == CALCULATOR_KEY
    val name = entry.label(availability)
    val whyOff = availability.whyOff(name, LocalResources.current)
    BarButton(
        icon = entry.icon,
        text = entry.label(availability, short = !wide),
        wide = wide,
        color = if (!calculator) Color.Transparent else if (whyOff != null) scheme.surfaceContainer else if (quiet) scheme.primaryContainer else scheme.primary,
        contentColor = if (whyOff != null) homeColors.old else if (calculator && quiet) scheme.onPrimaryContainer else if (calculator) scheme.onPrimary else scheme.onSurfaceVariant,
        onClick = onClick,
        modifier = modifier.semantics { if (whyOff != null) stateDescription = whyOff.sentence },
        spoken = name
    )
}

@Composable
@Suppress("LongParameterList")
private fun BarButton(icon: ImageVector, text: String, wide: Boolean, color: Color, contentColor: Color, onClick: () -> Unit, modifier: Modifier, spoken: String? = null) = Surface(
    onClick = onClick,
    shape = MaterialTheme.shapes.large,
    color = color,
    contentColor = contentColor,
    modifier = modifier.fillMaxHeight().semantics { role = Role.Button }
) {
    if (wide) Row(Modifier.fillMaxSize(), Arrangement.spacedBy(HomeGrid.gap, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp * HomeGrid.iconScale))
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = largeText(16, 0.6f)), maxLines = 1)
    } else Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = largeText(12, 0.15f), lineHeight = 1.15.em, letterSpacing = 0.sp, hyphens = Hyphens.Auto, textAlign = TextAlign.Center),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = if (spoken == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken }
        )
    }
}
