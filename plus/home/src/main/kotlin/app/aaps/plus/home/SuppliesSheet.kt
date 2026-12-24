package app.aaps.plus.home

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

@Composable
internal fun SuppliesSheet(
    supplies: List<Supply>,
    availabilityOf: (HomeAction) -> Availability,
    onOpen: (HomeDestination) -> Unit,
    onDismiss: () -> Unit
) {
    SheetFrame(stringResource(R.string.home_supplies), onDismiss) {
        SuppliesList(supplies, availabilityOf, onOpen = {
            onDismiss()
            onOpen(it)
        })
    }
}

@Composable
internal fun SuppliesList(supplies: List<Supply>, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) = SettingCard {
    supplies.forEachIndexed { index, supply ->
        if (index > 0) HorizontalDivider(color = homeColors.cardEdge)
        SupplyRow(supply, availabilityOf, onOpen)
    }
}

@Composable
private fun SupplyRow(supply: Supply, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) {
    val label = stringResource(supply.kind.label)
    val off = supply.change?.let { availabilityOf(it.action) as? Availability.Off }?.reason
    val notes = listOfNotNull(
        supply.note?.let { stringResource(it) },
        supply.delivered?.let { stringResource(R.string.home_delivered_since_change, it) },
        off?.let { stringResource(it.message, stringResource(supply.change.label)) }
    )
    ListItem(
        headlineContent = {
            Text(buildAnnotatedString {
                append("$label ")
                withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(supply.valueText()) }
            })
        },
        supportingContent = if (notes.isEmpty()) null else ({ Text(notes.joinToString("\n")) }),
        leadingContent = {
            Icon(supply.level.icon ?: supply.kind.icon, contentDescription = null, tint = supply.level.color, modifier = Modifier.size(24.dp))
        },
        trailingContent = supply.change?.let { change ->
            {
                val text = stringResource(off?.remedyLabel ?: change.label)
                TextButton(onClick = { onOpen(off?.remedy ?: change.destination) }) {
                    Text(text, Modifier.clearAndSetSemantics { contentDescription = "$text, $label" })
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

private val SupplyKind.icon: ImageVector
    get() = when (this) {
        SupplyKind.RESERVOIR,
        SupplyKind.INSULIN        -> HomeIcons.Reservoir

        SupplyKind.CANNULA        -> HomeIcons.Cannula
        SupplyKind.PATCH_PUMP     -> HomeIcons.PatchPump
        SupplyKind.SENSOR         -> HomeIcons.Sensor

        SupplyKind.SENSOR_BATTERY,
        SupplyKind.PUMP_BATTERY   -> HomeIcons.Battery
    }

/** Null when there is nothing to warn of. */
internal val SupplyLevel.icon: ImageVector?
    get() = when (this) {
        SupplyLevel.CRITICAL -> Icons.Filled.Report
        SupplyLevel.WARNING  -> Icons.Outlined.WarningAmber
        SupplyLevel.OK       -> null
    }

internal val SupplyLevel.color: Color
    @Composable @ReadOnlyComposable
    get() = when (this) {
        SupplyLevel.CRITICAL -> homeColors.critical
        SupplyLevel.WARNING  -> homeColors.warning
        SupplyLevel.OK       -> LocalContentColor.current
    }
