package app.aaps.plus.home.shots.variants.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.stringResource as upstreamString
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.plus.home.AlertUrgency
import app.aaps.plus.home.AutomaticBolus
import app.aaps.plus.home.Availability
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeEntry
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.InsulinParts
import app.aaps.plus.home.MAX_BAR_ACTIONS
import app.aaps.plus.home.MoreItem
import app.aaps.plus.home.MoveButton
import app.aaps.plus.home.R
import app.aaps.plus.home.Supply
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.SwitchRow
import app.aaps.plus.home.ToFix
import app.aaps.plus.home.availabilityOf
import app.aaps.plus.home.color
import app.aaps.plus.home.graph.GraphChoices
import app.aaps.plus.home.graph.LaneKind
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.icon
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.mostUrgentFirst
import app.aaps.plus.home.shots.variants.calm.CalmActionBar
import app.aaps.plus.home.shots.variants.calm.Choice
import app.aaps.plus.home.shots.variants.calm.figureStyles
import app.aaps.plus.home.shots.variants.calm.height
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.clinicalColors
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.steady
import app.aaps.plus.home.units
import app.aaps.plus.home.urgency
import app.aaps.plus.home.valueText
import app.aaps.plus.home.whyOff
import java.util.Locale

/** Two columns as on home, or one where large text needs the width. A single last one takes the whole row. */
@Composable
internal fun CalmMoreSheet(state: HomeState, attention: List<MoreItem>, onUse: (HomeEntry) -> Unit, onCustomize: () -> Unit, onDismiss: () -> Unit) = CalmSheet(
    title = stringResource(R.string.home_more_title),
    onDismiss = onDismiss,
    headerAction = {
        TextButton(onCustomize, contentPadding = PaddingValues(horizontal = GridSize.tilePadding)) {
            Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(20.dp))
            Text(stringResource(R.string.home_customize), style = labelStyle.copy(fontSize = largeText(14, 0.5f), fontWeight = FontWeight.Medium))
        }
    }
) {
    if (attention.isNotEmpty()) Group {
        for (item in attention) GroupItem(onClick = item.onClick) {
            ItemRow {
                ItemIcon(item.icon, MaterialTheme.colorScheme.primary)
                ItemText(item.label, item.attention)
            }
        }
    }
    for ((group, entries) in state.actions.more) {
        Heading(stringResource(group.label))
        Group {
            for (row in entries.chunked(if (isLargeText) 1 else 2)) Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(SheetSize.inGroup)) {
                for (entry in row) Action(entry, state.availabilityOf(entry), { onUse(entry) }, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun Action(entry: HomeEntry, availability: Availability, onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val label = entry.label(availability)
    val whyOff = availability.whyOff(label, LocalResources.current)
    val off = scheme.onSurfaceVariant.copy(alpha = 0.8f)
    val detail = when {
        whyOff == null                       -> entry.detail
        // The reason is about the amount, so it needs it.
        availability is Availability.Refused -> listOfNotNull(entry.detail, whyOff.short).joinToString("\n")
        else                                 -> whyOff.short
    }
    GroupItem(modifier, onClick, contentColor = if (whyOff == null) scheme.onSurface else off) {
        ItemRow {
            ItemIcon(entry.icon, if (whyOff == null) scheme.primary else off)
            ItemText(label, detail, if (whyOff == null) scheme.onSurfaceVariant else off)
        }
    }
}

@Composable
internal fun CalmAlertsSheet(
    notifications: List<AapsNotification>, toFix: List<ToFix>, onDismissNotification: (AapsNotification) -> Unit, onNotificationActionClick: (AapsNotification) -> Unit, onDismiss: () -> Unit
) = CalmSheet(if (notifications.isEmpty()) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, notifications.size, notifications.size), onDismiss) {
    if (notifications.isNotEmpty()) Group {
        for (notification in notifications.mostUrgentFirst()) {
            val lines = notification.text.trim().split('\n', limit = 2)
            val urgency = notification.level.urgency
            val tint = when (urgency) {
                AlertUrgency.URGENT  -> clinicalColors.critical
                AlertUrgency.WARNING -> clinicalColors.warning
                AlertUrgency.INFO    -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Notice(urgency.icon, tint, lines.first(), lines.getOrNull(1)?.trim(), LocalDateUtil.current.timeString(notification.date)) {
                // An alert with actions has no plain Dismiss, as upstream: that would drop a pump's alarm without confirming it.
                if (notification.actions.isEmpty()) WordButton(upstreamString(CoreUiStrings.dismiss)) { onDismissNotification(notification) }
                for (action in notification.actions) WordButton(upstreamString(action.buttonText)) {
                    action.action()
                    onNotificationActionClick(notification)
                    onDismissNotification(notification)
                }
            }
        }
    }
    if (toFix.isEmpty()) return@CalmSheet
    Heading(stringResource(R.string.home_to_fix))
    Group { for (item in toFix) Notice(item.icon, clinicalColors.warning, item.label, item.detail, time = null) { item.onOpen?.let { WordButton(stringResource(R.string.home_open), onClick = it) } } }
}

/** Laid out as a notification of Android's: the actions begin under the text. */
@Composable
private fun Notice(icon: ImageVector, tint: Color, title: String, detail: String?, time: String?, buttons: @Composable () -> Unit) = GroupItem {
    Row(Modifier.padding(start = GridSize.tilePadding, end = GridSize.tilePadding, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(GridSize.tilePadding)) {
        ItemIcon(icon, tint)
        Column(Modifier.weight(1f)) {
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Row(horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                Text(title, style = nameStyle.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f).alignByBaseline())
                if (time != null && !isLargeText) Text(time, style = labelStyle, color = quiet, maxLines = 1, modifier = Modifier.alignByBaseline())
            }
            val more = listOfNotNull(detail, time.takeIf { isLargeText }).joinToString("\n")
            if (more.isNotEmpty()) Text(more, style = labelStyle, color = quiet)
            FlowRow(Modifier.offset(x = -GridSize.tilePadding)) { buttons() }
        }
    }
}

@Composable
internal fun CalmInsulinSheet(parts: InsulinParts?, bolus: AutomaticBolus.Running?, onStop: () -> Unit, onDismiss: () -> Unit) = CalmSheet(stringResource(R.string.home_entry_insulin_on_board), onDismiss) {
    if (bolus != null) {
        RunningBolus(bolus, onStop)
        Spacer(Modifier.height(GridSize.margin))
    }
    Group {
        Part(stringResource(R.string.home_from_boluses), parts?.bolus)
        Part(stringResource(R.string.home_from_basal), parts?.basal)
        Part(stringResource(R.string.home_total), parts?.total, isTotal = true)
    }
}

/** A tile: its name over what was given. The other states of the bolus keep this place, with their own words and no line. */
@Composable
private fun RunningBolus(bolus: AutomaticBolus.Running, onStop: () -> Unit) = Surface(shape = MaterialTheme.shapes.large, color = itemColor, contentColor = MaterialTheme.colorScheme.onSurface) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(GridSize.tilePadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GridSize.tilePadding)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_automatic_bolus), style = labelStyle, color = scheme.onSurfaceVariant)
                Row {
                    Text(units(bolus.given), style = figureStyles.first(), modifier = Modifier.alignByBaseline())
                    Text(" " + stringResource(R.string.home_bolus_of, units(bolus.amount)), style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                }
            }
            if (!isLargeText) StopButton(onStop)
        }
        LinearProgressIndicator(
            progress = { (bolus.given / bolus.amount).toFloat().coerceIn(0f, 1f) }, color = scheme.primary, trackColor = scheme.outlineVariant, gapSize = 0.dp, drawStopIndicator = {}, modifier = Modifier.fillMaxWidth()
        )
        if (isLargeText) StopButton(onStop, Modifier.fillMaxWidth())
        Text(stringResource(R.string.home_bolus_not_counted), style = labelStyle, color = scheme.onSurfaceVariant)
    }
}

@Composable
private fun StopButton(onStop: () -> Unit, modifier: Modifier = Modifier) = Button(
    onClick = onStop,
    shape = MaterialTheme.shapes.large,
    colors = ButtonDefaults.buttonColors(containerColor = homeColors.act, contentColor = homeColors.onAct),
    contentPadding = PaddingValues(start = 20.dp, end = 24.dp),
    modifier = modifier.heightIn(min = 56.dp)
) {
    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(GridSize.icon))
    Text(stringResource(R.string.home_stop), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Part(name: String, units: Double?, isTotal: Boolean = false) = GroupItem {
    ItemRow {
        Text(name, style = if (isTotal) nameStyle.copy(fontWeight = FontWeight.Medium) else nameStyle, modifier = Modifier.weight(1f))
        val value = units?.let { "%.2f %s".format(Locale.getDefault(), it, stringResource(R.string.home_unit_insulin)) } ?: stringResource(R.string.home_unknown)
        Text(value, style = nameStyle.steady.copy(fontWeight = if (isTotal) FontWeight.Medium else FontWeight.Normal))
    }
}

/** Each row reads as the tile on home does: its name and state over the figure. */
@Composable
internal fun CalmSuppliesSheet(supplies: List<Supply>, onOpen: (HomeDestination) -> Unit, onDismiss: () -> Unit) = CalmSheet(stringResource(R.string.home_supplies), onDismiss) {
    Group {
        for (supply in supplies) GroupItem {
            val due = supply.level != SupplyLevel.OK
            val name = stringResource(supply.kind.label)
            val change = @Composable { modifier: Modifier ->
                supply.change?.let { WordButton(stringResource(it.label), modifier, spoken = "${stringResource(it.label)}, $name") { onOpen(it.destination) } }
                Unit
            }
            ItemRow(minHeight = 64.dp) {
                when (supply.level) {
                    SupplyLevel.CRITICAL -> ItemIcon(Icons.Filled.Report, clinicalColors.critical)
                    SupplyLevel.WARNING  -> ItemIcon(AlertUrgency.WARNING.icon, clinicalColors.warning)
                    SupplyLevel.OK       -> ItemIcon(supply.kind.icon)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = listOfNotNull(name, supply.note?.let { stringResource(it) }).joinToString(" · "),
                        style = if (due) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle,
                        color = if (due) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(supply.valueText(), style = figureStyles.first())
                    supply.delivered?.let { Text(stringResource(R.string.home_delivered_since_change, it), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (isLargeText) change(Modifier.offset(x = -GridSize.tilePadding))
                }
                if (!isLargeText) change(Modifier.offset(x = GridSize.tilePadding))
            }
        }
    }
}

private val SupplyKind.icon: ImageVector
    get() = when (this) {
        SupplyKind.RESERVOIR, SupplyKind.INSULIN           -> HomeIcons.Reservoir
        SupplyKind.CANNULA                                 -> HomeIcons.Cannula
        SupplyKind.PATCH_PUMP                              -> HomeIcons.PatchPump
        SupplyKind.SENSOR                                  -> HomeIcons.Sensor
        SupplyKind.SENSOR_BATTERY, SupplyKind.PUMP_BATTERY -> HomeIcons.Battery
    }

/** [graph] shows its second tab, null the one of the action bar. */
@Composable
internal fun CalmCustomizeSheet(state: HomeState, graph: GraphChoices?, onDismiss: () -> Unit) = CalmSheet(stringResource(R.string.home_customize_title), onDismiss) {
    val parts = listOf(R.string.home_customize_bar_tab, R.string.home_customize_graph_tab).map { stringResource(it) }
    Choice(parts, chosen = if (graph == null) 0 else 1, role = Role.Tab, onChoose = {})
    if (graph == null) BarPart(state) else GraphPart(graph)
}

@Composable
private fun ColumnScope.BarPart(state: HomeState) {
    val actions = state.actions
    Heading(stringResource(R.string.home_customize_bar, MAX_BAR_ACTIONS))
    Surface(shape = MaterialTheme.shapes.large, color = itemColor) { CalmActionBar(state, HomeCallbacks({}, {}, {}, {}, {}, {}), Modifier.padding(8.dp)) }
    Spacer(Modifier.height(GridSize.gap))
    Group { actions.bar.forEachIndexed { i, entry -> ShownRow(entry.label(state.availabilityOf(entry)), detail(entry), entry.icon, first = i == 0, last = i == actions.bar.lastIndex) } }
    for ((group, entries) in actions.notInBar) {
        Heading(stringResource(group.label))
        Group { for (entry in entries) SwitchRow(entry.label(state.availabilityOf(entry)), detail(entry), checked = false, entry.icon, enabled = !actions.barIsFull) }
    }
}

@Composable
private fun detail(entry: HomeEntry) = if (entry.onCard) stringResource(R.string.home_also_on_card) else entry.detail

@Composable
private fun ColumnScope.GraphPart(choices: GraphChoices) {
    Heading(stringResource(R.string.home_customize_on_graph))
    Group { SwitchRow(stringResource(R.string.home_other_forecasts), stringResource(R.string.home_other_forecasts_meaning), choices.otherForecasts) }
    Heading(stringResource(R.string.home_customize_under_graph))
    Group { choices.lanes.forEachIndexed { i, lane -> ShownRow(stringResource(lane.label), stringResource(lane.meaning), icon = null, first = i == 0, last = i == choices.lanes.lastIndex) } }
    Heading(stringResource(R.string.home_customize_more_graphs))
    Group { for (lane: LaneKind in choices.notShown) SwitchRow(stringResource(lane.label), stringResource(lane.meaning), checked = false) }
}

/** Large text pushes the buttons under it. */
@Composable
private fun ShownRow(name: String, detail: String?, icon: ImageVector?, first: Boolean, last: Boolean) = GroupItem {
    Column {
        val controls = @Composable {
            MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.home_a11y_move_up, name), enabled = !first) {}
            MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.home_a11y_move_down, name), enabled = !last) {}
            Switch(checked = true, onCheckedChange = {}, modifier = Modifier.padding(start = 4.dp).semantics { contentDescription = name })
        }
        ItemRow(minHeight = 64.dp) {
            icon?.let { ItemIcon(it) }
            ItemText(name, detail)
            if (!isLargeText) Row(verticalAlignment = Alignment.CenterVertically) { controls() }
        }
        if (isLargeText) Row(Modifier.fillMaxWidth().padding(end = GridSize.tilePadding), Arrangement.End, Alignment.CenterVertically) { controls() }
    }
}

@Composable
private fun SwitchRow(name: String, detail: String?, checked: Boolean, icon: ImageVector? = null, enabled: Boolean = true) = GroupItem {
    ItemRow(modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch) {}) {
        icon?.let { ItemIcon(it) }
        ItemText(name, detail)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}
