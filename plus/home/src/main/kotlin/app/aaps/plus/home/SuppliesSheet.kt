package app.aaps.plus.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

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
internal fun SuppliesList(supplies: List<Supply>, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) = SheetGroup {
    for (supply in supplies) SupplyRow(supply, availabilityOf, onOpen)
}

@Composable
private fun SupplyRow(supply: Supply, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) = SheetItem {
    val label = stringResource(supply.kind.label)
    val off = supply.change?.let { availabilityOf(it.action) as? Availability.Off }?.reason
    val notes = listOfNotNull(
        supply.note?.let { stringResource(it) },
        supply.delivered?.let { stringResource(R.string.home_delivered_since_change, it) },
        off?.let { stringResource(it.message, stringResource(supply.change.label)) }
    )
    val button = @Composable { modifier: Modifier ->
        if (supply.change != null) {
            val text = stringResource(off?.remedyLabel ?: supply.change.label)
            WordButton(text, modifier, spoken = "$text, $label") { onOpen(off?.remedy ?: supply.change.destination) }
        }
    }
    Column {
        ItemRow {
            ItemIcon(supply.level.icon ?: supply.kind.icon, supply.level.color)
            ItemText(
                name = buildAnnotatedString {
                    append("$label ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(supply.valueText()) }
                },
                detail = notes.joinToString("\n"),
                modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { }
            )
            if (!isBigText) button(Modifier.offset(x = HomeGrid.tilePadding))
        }
        if (isBigText) button(Modifier.align(Alignment.End))
    }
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
