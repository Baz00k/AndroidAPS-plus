package app.aaps.plus.home.shots.variants.calm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.R
import app.aaps.plus.home.RunningScene
import app.aaps.plus.home.alertToSpellOut
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.label
import app.aaps.plus.home.largeText
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.clinicalColors
import app.aaps.plus.home.shots.variants.grid.duration
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.lineDp
import app.aaps.plus.home.whyOff

/** Scene and urgent alert have two lines each, so that both keep their words beside each other. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalmTopBar(state: HomeState, callbacks: HomeCallbacks) {
    val urgent = state.alertToSpellOut(HomeCard.entries.toSet())
    TopAppBar(
        title = {
            Row(Modifier.fillMaxWidth().padding(end = if (urgent != null) 8.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                state.scene?.let { ScenePill(it, callbacks.onScene) }
                if (urgent != null) AlertPill(urgent, state.alerts.count - 1, state.alerts.toFix > 0, callbacks.onAlerts, Modifier.weight(1f))
            }
        },
        navigationIcon = { IconButton(callbacks.onMenu) { Icon(Icons.Filled.Menu, contentDescription = null) } },
        actions = { if (urgent == null) Bell(state.alerts, callbacks.onAlerts) },
        expandedHeight = 48.dp,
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
private fun ScenePill(scene: RunningScene, onClick: () -> Unit) = Pill(onClick, MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface, Modifier.widthIn(max = 140.dp)) {
    Column {
        Text(scene.name, style = pillStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
        scene.minutesLeft?.let { Text(duration(it), style = pillStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
    }
}

@Composable
private fun AlertPill(alert: Alert, more: Int, toFix: Boolean, onClick: () -> Unit, modifier: Modifier) = Pill(onClick, homeColors.act, homeColors.onAct, modifier.fillMaxWidth()) {
    BadgedBox(badge = { if (toFix) Badge(Modifier.offset(x = 4.dp, y = (-2).dp), containerColor = homeColors.onAct) }) { Icon(Icons.Filled.Report, contentDescription = null, modifier = Modifier.size(20.dp)) }
    Text(alert.text.replace('\n', ' '), style = pillStyle.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    if (more > 0) Text("+$more", style = pillStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
}

/** Two lines of it have to fit a pill at any text size. */
private val pillStyle
    @Composable get() = labelStyle.copy(fontSize = largeText(13, 0.3f), lineHeight = 1.2.em, letterSpacing = 0.sp)

@Composable
private fun Pill(onClick: () -> Unit, color: Color, contentColor: Color, modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = color, contentColor = contentColor, modifier = modifier.height(if (isLargeText) 48.dp else 40.dp)) {
        Row(Modifier.padding(horizontal = GridSize.tilePadding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GridSize.gap), content = content)
    }

@Composable
internal fun RangeChoice(chosen: GraphRange, onRange: (GraphRange) -> Unit, modifier: Modifier = Modifier) =
    Choice(GraphRange.entries.map { stringResource(R.string.home_graph_range, it.hours) }, chosen.ordinal, Role.RadioButton, onChoose = { onRange(GraphRange.entries[it]) }, modifier)

/** Equal parts of the width. Only the chosen one has a fill. */
@Composable
internal fun Choice(texts: List<String>, chosen: Int, role: Role, onChoose: (Int) -> Unit, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth().selectableGroup()) {
    texts.forEachIndexed { index, text ->
        val isChosen = index == chosen
        Surface(
            onClick = { onChoose(index) },
            shape = CircleShape,
            color = if (isChosen) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
            contentColor = if (isChosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).semantics { this.role = role; selected = isChosen }
        ) {
            Row(Modifier.height(maxOf(32.dp, labelStyle.lineDp + 8.dp)), Arrangement.Center, Alignment.CenterVertically) {
                Text(text, style = if (isChosen) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle, maxLines = 1)
            }
        }
    }
}

/** One row, whatever the user puts in it. The Calculator is the only fill, and wide while it is alone. */
@Composable
internal fun CalmActionBar(state: HomeState, callbacks: HomeCallbacks, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth().height(if (isLargeText) 64.dp else 56.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    val bar = state.actions.bar
    val wide = bar.size == 1
    val resources = LocalResources.current
    val scheme = MaterialTheme.colorScheme
    for (entry in bar) {
        val availability = state.availabilityOf(entry)
        val off = availability.whyOff(entry.label(availability), resources) != null
        val main = entry.key == CALCULATOR_KEY
        BarButton(
            icon = entry.icon,
            text = entry.label(availability, short = !wide),
            wide = wide,
            color = if (off) scheme.surfaceContainer else if (main) scheme.primary else Color.Transparent,
            contentColor = if (off) scheme.onSurfaceVariant.copy(alpha = 0.8f) else if (main) scheme.onPrimary else scheme.onSurfaceVariant,
            onClick = { callbacks.onUse(entry.opens) },
            modifier = Modifier.weight(1f)
        )
    }
    BarButton(Icons.Filled.MoreHoriz, stringResource(R.string.home_more), wide = false, Color.Transparent, scheme.onSurfaceVariant, callbacks.onMore, if (wide) Modifier.width(80.dp) else Modifier.weight(1f))
}

@Composable
private fun BarButton(icon: ImageVector, text: String, wide: Boolean, color: Color, contentColor: Color, onClick: () -> Unit, modifier: Modifier) =
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = color, contentColor = contentColor, modifier = modifier.fillMaxHeight().semantics { role = Role.Button }) {
        if (wide) Row(Modifier.fillMaxSize(), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(GridSize.icon))
            Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = largeText(16, 0.6f)), maxLines = 1)
        } else Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = largeText(12, 0.15f), lineHeight = 1.15.em, letterSpacing = 0.sp, hyphens = Hyphens.Auto, textAlign = TextAlign.Center),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
