package app.aaps.plus.home.shots.variants.grid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.Alert
import app.aaps.plus.home.AlertUrgency
import app.aaps.plus.home.Alerts
import app.aaps.plus.home.CALCULATOR_KEY
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.R
import app.aaps.plus.home.RunningScene
import app.aaps.plus.home.alertToSpellOut
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.whyOff

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GridTopBar(state: HomeState, callbacks: HomeCallbacks) {
    val urgent = state.alertToSpellOut(HomeCard.entries.toSet())
    val narrow = LocalWindowInfo.current.containerDpSize.width < 390.dp
    TopAppBar(
        title = {
            Row(Modifier.fillMaxWidth().padding(end = if (urgent != null) 8.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                state.scene?.let { ScenePill(it, compact = urgent != null && (narrow || LocalDensity.current.fontScale > 1.1f), callbacks.onScene) }
                if (urgent != null) AlertPill(urgent, state.alerts.count - 1, toFix = state.alerts.toFix > 0, callbacks.onAlerts, Modifier.weight(1f))
            }
        },
        navigationIcon = { IconButton(callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = null) } },
        actions = { if (urgent == null) Bell(state.alerts, callbacks.onAlerts) },
        expandedHeight = TOP_BAR,
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
    )
}

@Composable
private fun Bell(alerts: Alerts, onClick: () -> Unit) = IconButton(onClick) {
    BadgedBox(badge = {
        if (alerts.count > 0) Badge { Text("${alerts.count}") } else if (alerts.toFix > 0) Badge(containerColor = clinicalColors.warning)
    }) {
        Icon(if (alerts.urgency == null || alerts.urgency == AlertUrgency.INFO) Icons.Outlined.Notifications else Icons.Outlined.NotificationImportant, contentDescription = null)
    }
}

@Composable
private fun ScenePill(scene: RunningScene, compact: Boolean, onClick: () -> Unit) {
    val left = scene.minutesLeft?.let { duration(it) }
    TopPill(onClick, MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface, Modifier.widthIn(max = 164.dp)) {
        if (compact) Icon(HomeIcons.Scenes, contentDescription = scene.name, modifier = Modifier.size(GridSize.icon))
        else Text(scene.name, style = labelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (left != null && !(compact && isLargeText)) Text(left, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun AlertPill(alert: Alert, more: Int, toFix: Boolean, onClick: () -> Unit, modifier: Modifier) =
    TopPill(onClick, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError, modifier.fillMaxWidth()) {
        // Two lines have to fit the pill at any text size.
        val textStyle = labelStyle.copy(fontSize = largeText(14, 0.4f), lineHeight = 1.2.em, letterSpacing = 0.sp)
        BadgedBox(badge = { if (toFix) Badge(Modifier.offset(x = 4.dp, y = (-2).dp), containerColor = MaterialTheme.colorScheme.onError) }) { Icon(Icons.Filled.Report, contentDescription = null, modifier = Modifier.size(20.dp)) }
        Text(alert.text.replace('\n', ' '), style = textStyle, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (more > 0) Text("+$more", style = textStyle, maxLines = 1)
    }

@Composable
private fun TopPill(onClick: () -> Unit, color: Color, contentColor: Color, modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = color, contentColor = contentColor, modifier = modifier.height(if (isLargeText) 48.dp else 40.dp)) {
        Row(Modifier.padding(horizontal = GridSize.tilePadding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GridSize.gap), content = content)
    }

/** A connected button group: Material 3 1.4.0 has none. */
@Composable
internal fun RangeButtons(chosen: GraphRange, onRange: (GraphRange) -> Unit, modifier: Modifier = Modifier) {
    val round = CornerSize(50)
    val inner = CornerSize(8.dp)
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        GraphRange.entries.forEachIndexed { i, range ->
            val isChosen = range == chosen
            val start = if (isChosen || i == 0) round else inner
            val end = if (isChosen || i == GraphRange.entries.lastIndex) round else inner
            Surface(
                onClick = { onRange(range) },
                shape = RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end),
                color = if (isChosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                contentColor = if (isChosen) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton; selected = isChosen }
            ) {
                Row(Modifier.heightIn(min = 40.dp), Arrangement.Center, Alignment.CenterVertically) { Text(stringResource(R.string.home_graph_range, range.hours), style = labelStyle, maxLines = 1) }
            }
        }
    }
}

/** One action and More stand on the columns of the grid. More of them share the width, in two rows where a word needs it. */
@Composable
internal fun GridActionBar(state: HomeState, callbacks: HomeCallbacks, modifier: Modifier = Modifier) = BoxWithConstraints(modifier) {
    val bar = state.actions.bar
    val few = bar.size <= 1
    val narrowest = 58.dp * (1 + (LocalDensity.current.fontScale - 1) * 0.6f)
    val fitting = if (few) 2 else ((maxWidth + GridSize.gap) / (narrowest + GridSize.gap)).toInt()
    val rows = (bar.size + fitting) / fitting
    val height = if (few) 56.dp else 64.dp * GridSize.iconScale
    val resources = LocalResources.current
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(GridSize.gap)) {
        // Null is More.
        for (row in (bar + null).chunked((bar.size + rows) / rows)) Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
            for (entry in row) {
                if (entry == null) {
                    BarButton(Icons.Filled.MoreHoriz, stringResource(R.string.home_more), few, scheme.surfaceContainerHigh, scheme.onSurface, callbacks.onMore, Modifier.weight(1f))
                    continue
                }
                val availability = state.availabilityOf(entry)
                val off = availability.whyOff(entry.label(availability), resources) != null
                val main = entry.key == CALCULATOR_KEY
                BarButton(
                    icon = entry.icon,
                    text = entry.label(availability, short = !few),
                    few = few,
                    color = if (off) scheme.surfaceContainer else if (main) scheme.primary else scheme.surfaceContainerHigh,
                    contentColor = if (off) scheme.onSurfaceVariant.copy(alpha = 0.8f) else if (main) scheme.onPrimary else scheme.onSurface,
                    onClick = { callbacks.onUse(entry.opens) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, text: String, few: Boolean, color: Color, contentColor: Color, onClick: () -> Unit, modifier: Modifier) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = color, contentColor = contentColor, modifier = modifier.semantics { role = Role.Button }) {
        if (few) Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(GridSize.icon))
            Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = largeText(16, 0.6f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else Column(Modifier.fillMaxSize().padding(horizontal = 1.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(GridSize.icon))
            Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = largeText(12, 0.4f), lineHeight = 1.3.em, letterSpacing = 0.sp, hyphens = Hyphens.Auto, textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }

internal val TOP_BAR = 56.dp
