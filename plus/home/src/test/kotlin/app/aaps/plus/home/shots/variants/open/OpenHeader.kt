package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeCard
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.ONE_LINE_SCALE
import app.aaps.plus.home.R
import app.aaps.plus.home.ageText
import app.aaps.plus.home.alertToSpellOut
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.largeText
import app.aaps.core.ui.compose.stringResource as upstreamString

/** Empty while all is well. A running scene and an urgent alert come into the free middle and move nothing. */
@Composable
internal fun TopBar(state: HomeState, callbacks: HomeCallbacks, narrow: Boolean) {
    val alerts = state.alerts
    val roomy = !narrow && LocalDensity.current.fontScale <= ONE_LINE_SCALE && LocalDensity.current.fontScale <= ONE_LINE_SCALE
    val urgent = state.alertToSpellOut(HomeCard.entries.toSet())
    Row(
        // An icon button is 12 dp wider than its icon on each side: so the icons stand on the margins.
        modifier = Modifier.fillMaxWidth().heightIn(min = if (isBigText) 64.dp else 52.dp).padding(start = 4.dp, end = if (urgent == null) 4.dp else Grid.margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Grid.gap)
    ) {
        IconButton(callbacks.onMenu) { Icon(Icons.Filled.Menu, upstreamString(CoreUiStrings.open_navigation)) }
        state.scene?.let { scene ->
            Chip(
                icon = HomeIcons.Scenes,
                text = scene.name.takeIf { urgent == null },
                detail = scene.minutesLeft?.takeIf { urgent == null || roomy }?.let { stringResource(R.string.home_duration_minutes, it) },
                spoken = stringResource(R.string.home_a11y_end_scene, scene.name),
                onClick = callbacks.onScene
            )
        }
        if (urgent == null) Spacer(Modifier.weight(1f))
        if (urgent == null) IconButton(callbacks.onAlerts) {
            val spoken = if (alerts.count == 0) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, alerts.count, alerts.count)
            BadgedBox(badge = { if (alerts.count > 0) Badge { Text("${alerts.count}") } else if (alerts.toFix > 0) Badge(containerColor = clinical.warning) }) {
                Icon(Icons.Outlined.Notifications, spoken)
            }
        } else Chip(
            icon = Icons.Filled.Report,
            text = urgent.text,
            detail = if (alerts.count > 1) "+${alerts.count - 1}" else null,
            tone = ChipTone.ACT,
            // Two lines of it still fit the bar, so that an alert never moves the glucose.
            textStyle = Type.strong.copy(fontSize = largeText(14, 0.5f), lineHeight = 1.15.em),
            maxLines = if (LocalDensity.current.fontScale <= ONE_LINE_SCALE) 1 else 2,
            modifier = Modifier.weight(1f).wrapContentWidth(Alignment.End),
            onClick = callbacks.onAlerts
        )
    }
}

/** The number, how it moves, and one line about the reading. At the end of the first line stands what to do about it, if anything. */
@Composable
internal fun GlucoseHeader(state: HomeState, narrow: Boolean, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) {
    val glucose = state.glucose
    val help = @Composable { Help(state, narrow, onOpen) }
    if (isBigText) Column(modifier.fillMaxWidth().padding(vertical = Grid.gap), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Number(glucose, narrow)
            Movement(glucose, Modifier.weight(1f))
            help()
        }
        About(glucose)
    } else Row(
        modifier.fillMaxWidth().heightIn(min = 80.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Number(glucose, narrow)
        Column(Modifier.weight(1f)) {
            // Lower than the touch target of the chip in it, so that the line below stays where it is.
            Row(Modifier.height(Grid.chip), verticalAlignment = Alignment.CenterVertically) {
                Movement(glucose, Modifier.weight(1f))
                help()
            }
            About(glucose)
        }
    }
}

@Composable
private fun Number(glucose: Glucose, narrow: Boolean) {
    val old = glucose is Glucose.Old
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = when (glucose) {
            is Glucose.None    -> stringResource(R.string.home_unknown)
            is Glucose.Current -> glucose.value
            is Glucose.Old     -> glucose.value
        },
        color = if (old) MaterialTheme.colorScheme.outline else glucose.rangeColor(),
        style = TextStyle(fontSize = largeText(if (narrow) 64 else 72, 0.35f), fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em, lineHeight = 1.em, fontFeatureSettings = "tnum"),
        maxLines = 1,
        softWrap = false,
        modifier = if (!old) Modifier else Modifier.drawWithContent {
            drawContent()
            drawLine(quiet, Offset(0f, size.height * 0.54f), Offset(size.width, size.height * 0.54f), strokeWidth = 4.dp.toPx())
        }
    )
}

@Composable
private fun Movement(glucose: Glucose, modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    when (glucose) {
        is Glucose.None    -> Text(stringResource(R.string.home_no_glucose), style = Type.value)
        is Glucose.Old     -> Unit
        is Glucose.Current -> {
            glucose.trend?.let { trend ->
                Icon(
                    imageVector = if (trend.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow,
                    contentDescription = stringResource(trend.description),
                    tint = glucose.rangeColor(),
                    modifier = Modifier.size(growing(28.dp)).rotate(trend.degrees)
                )
            }
            Text(glucose.change ?: stringResource(R.string.home_unknown), style = Type.value, maxLines = 1, softWrap = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(glucose: Glucose) = FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.gap), itemVerticalAlignment = Alignment.CenterVertically) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(stringResource(glucose.unit.label), style = Type.text, color = quiet)
    when (glucose) {
        is Glucose.None    -> Unit

        is Glucose.Old     -> Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.inverseSurface) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(ageText(glucose.ageMinutes), style = Type.strong)
            }
        }

        is Glucose.Current -> {
            Text(ageText(glucose.ageMinutes), style = Type.text, color = quiet)
            when (glucose.range) {
                GlucoseRange.IN_RANGE -> Unit
                GlucoseRange.LOW      -> RangeWord(R.string.home_low, HomeIcons.TriangleDown)
                GlucoseRange.HIGH     -> RangeWord(R.string.home_high, HomeIcons.TriangleUp)
            }
        }
    }
}

@Composable
private fun RangeWord(word: Int, shape: ImageVector) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Icon(shape, contentDescription = null, modifier = Modifier.size(growing(10.dp)))
    Text(stringResource(word), style = Type.strong)
}

/** At most one: carbs the loop asks for, or where to look when there is no reading to trust. */
@Composable
private fun Help(state: HomeState, narrow: Boolean, onOpen: (HomeDestination) -> Unit) {
    val glucose = state.glucose
    val required = state.carbs.required
    when {
        glucose is Glucose.Old && glucose.hasCgmApp        -> Chip(null, stringResource(R.string.home_cgm_app), onClick = { onOpen(HomeDestination.CGM_APP) })
        glucose is Glucose.None && glucose.hasSourceScreen -> Chip(null, stringResource(R.string.home_glucose_source), onClick = { onOpen(HomeDestination.GLUCOSE_SOURCE) })
        required != null                                   -> Chip(
            icon = Icons.Filled.Restaurant,
            text = requiredText(required, short = (glucose as? Glucose.Current)?.value.orEmpty().count(Char::isDigit) <= 2, narrow),
            tone = ChipTone.ACT,
            spoken = stringResource(R.string.home_a11y_carbs_required, required),
            onClick = { onOpen(HomeDestination.CARBS) }
        )
    }
}

/** As many words as fit beside the number, which is [short] with two digits. The icon says "carbs" in any case. */
@Composable
private fun requiredText(grams: Int, short: Boolean, narrow: Boolean): String {
    val amount = stringResource(R.string.home_graph_grams, "$grams")
    val required = stringResource(R.string.home_required)
    return when {
        isBigText || narrow && !short -> amount
        narrow || !short || LocalDensity.current.fontScale > ONE_LINE_SCALE -> "$amount $required"
        else -> "$amount ${stringResource(R.string.home_carbs).lowercase()} $required"
    }
}

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> clinical.low
    GlucoseRange.HIGH           -> clinical.high
    GlucoseRange.IN_RANGE, null -> MaterialTheme.colorScheme.onSurface
}
