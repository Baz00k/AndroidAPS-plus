package app.aaps.plus.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.icons.IcCannulaChange
import app.aaps.core.ui.compose.icons.IcCgmInsert
import app.aaps.core.ui.compose.icons.IcPatchPump
import app.aaps.core.ui.compose.icons.IcPumpBattery
import app.aaps.core.ui.compose.icons.IcPumpCartridge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SuppliesSheet(
    supplies: List<Supply>,
    availabilityOf: (HomeAction) -> Availability,
    onOpen: (HomeDestination) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        SuppliesList(supplies, availabilityOf, onOpen = {
            onDismiss()
            onOpen(it)
        })
    }
}

@Composable
internal fun SuppliesList(supplies: List<Supply>, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
    ) {
        Text(
            text = stringResource(R.string.home_supplies),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { heading() }
        )
        for (supply in supplies) SupplyRow(supply, availabilityOf, onOpen)
    }
}

@Composable
private fun SupplyRow(supply: Supply, availabilityOf: (HomeAction) -> Availability, onOpen: (HomeDestination) -> Unit) {
    val label = stringResource(supply.kind.label)
    val off = supply.change?.let { availabilityOf(it.action) as? Availability.Off }?.reason
    val notes = listOfNotNull(supply.note?.let { stringResource(it) }, off?.let { stringResource(it.message, stringResource(supply.change.label)) })
    ListItem(
        headlineContent = {
            Text(buildAnnotatedString {
                append("$label ")
                withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(supply.value ?: stringResource(R.string.home_unknown)) }
            })
        },
        supportingContent = if (notes.isEmpty()) null else ({ Text(notes.joinToString("\n")) }),
        leadingContent = {
            if (supply.level == SupplyLevel.OK) Icon(supply.kind.icon, contentDescription = null, modifier = Modifier.size(24.dp))
            else SupplyLevelIcon(supply.level, Modifier.size(24.dp))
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
        SupplyKind.INSULIN        -> IcPumpCartridge

        SupplyKind.CANNULA        -> IcCannulaChange
        SupplyKind.PATCH_PUMP     -> IcPatchPump
        SupplyKind.SENSOR         -> IcCgmInsert

        SupplyKind.SENSOR_BATTERY,
        SupplyKind.PUMP_BATTERY   -> IcPumpBattery
    }
