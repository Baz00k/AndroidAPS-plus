package app.aaps.plus.home.shots.variants

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import app.aaps.core.ui.R as CoreUiR
import app.aaps.plus.home.Availability
import app.aaps.plus.home.CALCULATOR_KEY
import app.aaps.plus.home.HomeEntry
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.R
import app.aaps.plus.home.availabilityOf
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.whyOff

/**
 * The bar of upright home, stood on its end: the menu in its corner, and under it the user's actions and More at the lower end,
 * where the thumb of the holding hand lies. Only the Calculator is filled, and it is tall while it is alone.
 */
@Composable
internal fun ActionRail(state: HomeState, onMenu: () -> Unit, onUse: (HomeEntry) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val bar = state.actions.bar
    val alone = bar.singleOrNull()?.key == CALCULATOR_KEY
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, contentDescription = stringResource(CoreUiR.string.open_navigation)) }
        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
            val gap = if (maxHeight >= 290.dp) 4.dp else 0.dp
            val each = ((maxHeight - gap * bar.size) / (bar.size + 1)).coerceAtMost(64.dp)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                for (entry in bar) EntryButton(entry, state.availabilityOf(entry), false, { onUse(entry) }, Modifier.fillMaxWidth().height(if (alone) 96.dp else each))
                BarButton(
                    icon = Icons.Filled.MoreHoriz,
                    text = stringResource(R.string.home_more),
                    wide = false,
                    color = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onMore,
                    modifier = Modifier.fillMaxWidth().height(each)
                )
            }
        }
    }
}

@Composable
private fun EntryButton(entry: HomeEntry, availability: Availability, wide: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val calculator = entry.key == CALCULATOR_KEY
    val name = entry.label(availability)
    val whyOff = availability.whyOff(name, LocalResources.current)
    BarButton(
        icon = entry.icon,
        text = entry.label(availability, short = !wide),
        wide = wide,
        color = if (!calculator) Color.Transparent else if (whyOff != null) scheme.surfaceContainer else scheme.primary,
        contentColor = if (whyOff != null) homeColors.old else if (calculator) scheme.onPrimary else scheme.onSurfaceVariant,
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
    } else BoxWithConstraints(contentAlignment = Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Two lines of text have to fit under it on the lowest phone.
        Icon(icon, contentDescription = null, modifier = Modifier.size(if (this@BoxWithConstraints.maxHeight < 56.dp) 18.dp else 24.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = largeText(12, 0.15f), lineHeight = 1.15.em, letterSpacing = 0.sp, hyphens = Hyphens.Auto, textAlign = TextAlign.Center),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = if (spoken == null) Modifier else Modifier.clearAndSetSemantics { contentDescription = spoken }
        )
    } }
}
