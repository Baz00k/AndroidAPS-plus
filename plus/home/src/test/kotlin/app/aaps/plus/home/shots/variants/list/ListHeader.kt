package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.NotificationImportant
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.Alert
import app.aaps.plus.home.AlertUrgency
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.ONE_LINE_SCALE
import app.aaps.plus.home.R
import app.aaps.plus.home.RunningScene
import app.aaps.plus.home.ageText
import app.aaps.plus.home.alertToSpellOut
import app.aaps.plus.home.homeText
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.largeText
import app.aaps.core.ui.compose.stringResource as upstreamString

/** The menu, a running scene and the alerts. The outer icons are moved out so that their drawing, not their box, ends on the margin. */
@Composable
internal fun TopRow(state: HomeState, callbacks: HomeCallbacks) {
    val urgent = state.alertToSpellOut(HomeCard.entries.toSet())
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 1.dp, end = if (urgent == null) 0.dp else MARGIN),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = callbacks.onMenu) { Icon(Icons.Filled.Menu, upstreamString(CoreUiStrings.open_navigation)) }
        state.scene?.let { SceneChip(it, short = urgent != null, onClick = callbacks.onScene) }
        if (urgent == null) {
            Spacer(Modifier.weight(1f))
            Bell(state, callbacks.onAlerts)
        } else UrgentAlert(urgent, others = state.alerts.count - 1, toFix = state.alerts.toFix > 0, onClick = callbacks.onAlerts, modifier = Modifier.weight(1f).padding(start = 8.dp))
    }
}

@Composable
private fun SceneChip(scene: RunningScene, short: Boolean, onClick: () -> Unit) = Chip(onClick, MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface) {
    val spoken = stringResource(R.string.home_a11y_end_scene, scene.name)
    // Beside an alert at large text only the icon has room.
    val iconOnly = short && LocalDensity.current.fontScale > ONE_LINE_SCALE
    val narrow = short && LocalWindowInfo.current.containerDpSize.width < 390.dp
    if (iconOnly) Icon(HomeIcons.Scenes, spoken, Modifier.size(20.dp))
    else Text(scene.name, style = quietText, maxLines = 1, modifier = Modifier.semantics { contentDescription = spoken })
    if (!iconOnly && !narrow) scene.minutesLeft?.let { Text(shortDuration(it), style = quietText, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
}

@Composable
private fun UrgentAlert(alert: Alert, others: Int, toFix: Boolean, onClick: () -> Unit, modifier: Modifier) =
    Chip(onClick, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError, modifier) {
        WithDot(toFix, MaterialTheme.colorScheme.onError, edge = MaterialTheme.colorScheme.error) { Icon(Icons.Filled.Report, contentDescription = null, modifier = Modifier.size(24.dp)) }
        Text(alert.text.replace('\n', ' '), style = alertText, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (others > 0) Text("+$others", style = alertText, maxLines = 1)
    }

/** Grows by less than other text, so that two lines fit the top row. */
private val alertText @Composable get() = homeText(largeText(14, 0.6f))

/** 40 dp high in a target of 48 dp. */
@Composable
private fun Chip(onClick: () -> Unit, color: Color, contentColor: Color, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Surface(onClick = onClick, shape = CircleShape, color = color, contentColor = contentColor, modifier = modifier) {
        Row(
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }

@Composable
private fun Bell(state: HomeState, onClick: () -> Unit) {
    val alerts = state.alerts
    val spoken = if (alerts.count == 0) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, alerts.count, alerts.count)
    IconButton(onClick) {
        WithDot(alerts.toFix > 0, clinicalColors.warning, edge = MaterialTheme.colorScheme.surface) {
            Icon(
                imageVector = when (alerts.urgency) {
                    AlertUrgency.URGENT     -> Icons.Filled.NotificationImportant
                    AlertUrgency.WARNING    -> Icons.Outlined.NotificationImportant
                    AlertUrgency.INFO, null -> Icons.Outlined.Notifications
                },
                contentDescription = spoken
            )
        }
    }
}

/** The dot says that something is to fix, without counting it. */
@Composable
private fun WithDot(shown: Boolean, color: Color, edge: Color, icon: @Composable () -> Unit) = Box {
    icon()
    if (shown) Box(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).background(edge, CircleShape).padding(2.dp).size(8.dp).background(color, CircleShape))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlucoseHeader(glucose: Glucose, tight: Boolean, onOpen: (HomeDestination) -> Unit) = Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = if (tight) 64.dp else 72.dp).padding(bottom = if (tight) 0.dp else 4.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    val old = glucose is Glucose.Old
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Number(glucose)
        Column(Modifier.weight(1f)) {
            when (glucose) {
                is Glucose.Current -> Movement(glucose)
                is Glucose.None    -> Text(stringResource(R.string.home_no_glucose), style = labelText)
                is Glucose.Old     -> OldAge(ageText(glucose.ageMinutes))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(glucose.unit.label), style = quietText, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (glucose is Glucose.Current) {
                    Text(ageText(glucose.ageMinutes), style = quietText, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    RangeWord(glucose.range)
                }
            }
        }
    }
    when {
        glucose is Glucose.None && glucose.hasSourceScreen -> HelpButton(R.string.home_glucose_source) { onOpen(HomeDestination.GLUCOSE_SOURCE) }
        old && glucose.hasCgmApp                           -> HelpButton(R.string.home_cgm_app) { onOpen(HomeDestination.CGM_APP) }
    }
}

@Composable
private fun HelpButton(label: Int, onClick: () -> Unit) {
    if (!isBigText) FilledTonalButton(onClick) { Text(stringResource(label), style = quietText) }
}

@Composable
private fun Number(glucose: Glucose) {
    val scheme = MaterialTheme.colorScheme
    val text = when (glucose) {
        is Glucose.None    -> stringResource(R.string.home_unknown)
        is Glucose.Current -> glucose.value
        is Glucose.Old     -> glucose.value
    }
    Text(
        text = text,
        color = if (glucose is Glucose.Old) scheme.outline else glucose.rangeColor(),
        style = homeText(NUMBER, FontWeight.Medium).copy(letterSpacing = (-0.02).em, lineHeight = 1.em),
        maxLines = 1,
        softWrap = false,
        // The first digit has space of its own to its left. Without it the drawing starts on the margin.
        modifier = Modifier.offset(x = (-3).dp).then(if (glucose is Glucose.Old) Modifier.drawWithContent {
            drawContent()
            val y = size.height * 0.55f
            drawLine(scheme.onSurfaceVariant, Offset(3.dp.toPx(), y), Offset(size.width, y), strokeWidth = 4.dp.toPx())
        } else Modifier)
    )
}

@Composable
private fun Movement(glucose: Glucose.Current) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    glucose.trend?.let {
        Icon(if (it.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow, stringResource(it.description), Modifier.size(28.dp).rotate(it.degrees), tint = glucose.rangeColor())
    }
    Text(glucose.change ?: stringResource(R.string.home_unknown), style = valueText, maxLines = 1)
}

/** The state in a word and a shape, so that it does not rest on the color of the number. */
@Composable
private fun RangeWord(range: GlucoseRange) {
    if (range == GlucoseRange.IN_RANGE) return
    val low = range == GlucoseRange.LOW
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(if (low) HomeIcons.TriangleDown else HomeIcons.TriangleUp, contentDescription = null, modifier = Modifier.size(12.dp))
        Text(stringResource(if (low) R.string.home_low else R.string.home_high), style = quietText)
    }
}

@Composable
private fun OldAge(text: String) = Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text, style = quietText, maxLines = 1)
    }
}

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> clinicalColors.low
    GlucoseRange.HIGH           -> clinicalColors.high
    GlucoseRange.IN_RANGE, null -> LocalContentColor.current
}

/** The only size that is not from Material's scale. It grows by less than the text, so that all of it still fits. */
private val NUMBER: TextUnit @Composable get() = largeText(64, 0.4f)
