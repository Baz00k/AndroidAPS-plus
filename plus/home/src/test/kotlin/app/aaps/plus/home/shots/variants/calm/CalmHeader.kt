package app.aaps.plus.home.shots.variants.calm

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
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
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.R
import app.aaps.plus.home.ageText
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.visibleForecast
import app.aaps.plus.home.largeText
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.clinicalColors
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle
import app.aaps.plus.home.shots.variants.grid.lineDp
import app.aaps.plus.home.shots.variants.grid.steady

/**
 * Glucose stands over the first column of tiles, the forecast over the second one, built like a tile: name over figure. All
 * figures share one baseline, and all text starts where the text of the tiles does.
 */
@Composable
internal fun CalmHeader(glucose: Glucose, forecast: String?, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    // A long number moves the forecast aside rather than losing its change.
    val column = if (isLargeText) 0.dp else (maxWidth - GridSize.gap) / 2
    val narrow = maxWidth < NARROW
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
            Row(Modifier.widthIn(min = column).alignBy(LastBaseline).padding(start = GridSize.tilePadding), horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
                Number(glucose, if (narrow) 58 else 64, Modifier.alignBy(LastBaseline))
                if (glucose is Glucose.Current) Movement(glucose, Modifier.alignBy(LastBaseline))
            }
            Column(Modifier.alignBy(LastBaseline).padding(start = GridSize.tilePadding)) {
                Text(stringResource(R.string.home_graph_forecast), style = labelStyle.copy(fontSize = largeText(14, 0.6f)), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Text(forecast ?: stringResource(R.string.home_unknown), style = figureStyles.first().copy(fontSize = largeText(22, 0.6f)), maxLines = 1)
            }
        }
        Details(glucose, onOpen, Modifier.offset(y = (-6).dp).padding(horizontal = GridSize.tilePadding))
    }
}

/** Where glucose ends in the part of the graph that lies ahead. */
@Composable
internal fun forecastText(data: GraphData, range: GraphRange): String? {
    val end = data.visibleForecast(data.now + range.future).lastOrNull()?.value ?: return null
    val profileUtil = LocalProfileUtil.current
    return if (end < LOWEST_KNOWN) "<" + profileUtil.fromMgdlToStringInUnits(LOWEST_KNOWN) else profileUtil.fromMgdlToStringInUnits(end)
}

@Composable
private fun Number(glucose: Glucose, size: Int, modifier: Modifier) {
    val text = when (glucose) {
        is Glucose.None    -> stringResource(R.string.home_unknown)
        is Glucose.Current -> glucose.value
        is Glucose.Old     -> glucose.value
    }
    val strike = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = text,
        color = if (glucose is Glucose.Old) strike.copy(alpha = 0.85f) else glucose.rangeColor(),
        style = MaterialTheme.typography.displayLarge.steady.copy(fontSize = largeText(size, 0.4f), lineHeight = 1.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em),
        maxLines = 1,
        softWrap = false,
        modifier = if (glucose is Glucose.Old) modifier.drawWithContent {
            drawContent()
            val y = this.size.height * 0.52f
            drawLine(strike, Offset(0f, y), Offset(this.size.width, y), strokeWidth = 4.dp.toPx())
        } else modifier
    )
}

@Composable
private fun Movement(glucose: Glucose.Current, modifier: Modifier) = Column(modifier) {
    glucose.trend?.let {
        Icon(
            imageVector = if (it.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow,
            contentDescription = stringResource(it.description),
            tint = glucose.rangeColor(),
            modifier = Modifier.size(26.dp * GridSize.iconScale).rotate(it.degrees)
        )
    }
    Text(glucose.change ?: stringResource(R.string.home_unknown), style = figureStyles.first().copy(fontSize = largeText(22, 0.6f)), maxLines = 1, softWrap = false)
}

/** The unit under its number, then the age and the range in words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(glucose: Glucose, onOpen: (HomeDestination) -> Unit, modifier: Modifier) = FlowRow(modifier.heightIn(min = labelStyle.lineDp + 6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(stringResource(glucose.unit.label), style = labelStyle, color = quiet)
    when (glucose) {
        is Glucose.Current -> {
            Text(" · " + ageText(glucose.ageMinutes), style = labelStyle, color = quiet)
            when (glucose.range) {
                GlucoseRange.IN_RANGE -> Unit
                GlucoseRange.LOW      -> RangeWord(R.string.home_low, up = false)
                GlucoseRange.HIGH     -> RangeWord(R.string.home_high, up = true)
            }
        }

        is Glucose.Old     -> {
            OldAge(ageText(glucose.ageMinutes))
            if (glucose.hasCgmApp) Help(R.string.home_cgm_app) { onOpen(HomeDestination.CGM_APP) }
        }

        is Glucose.None    -> {
            Text(" · " + stringResource(R.string.home_no_glucose), style = labelStyle.copy(fontWeight = FontWeight.Medium))
            if (glucose.hasSourceScreen) Help(R.string.home_glucose_source) { onOpen(HomeDestination.GLUCOSE_SOURCE) }
        }
    }
}

@Composable
private fun RangeWord(word: Int, up: Boolean) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(" · ", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Icon(if (up) HomeIcons.TriangleUp else HomeIcons.TriangleDown, contentDescription = null, modifier = Modifier.size(labelStyle.lineDp * 0.5f))
    Text(" " + stringResource(word), style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
}

@Composable
private fun OldAge(text: String) = Surface(
    shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(start = 8.dp)
) {
    Row(Modifier.padding(start = 6.dp, end = 10.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(labelStyle.lineDp * 0.9f))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun Help(text: Int, onClick: () -> Unit) = Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(text), style = labelStyle.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.primary)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(labelStyle.lineDp))
}

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> clinicalColors.low
    GlucoseRange.HIGH           -> clinicalColors.high
    GlucoseRange.IN_RANGE, null -> MaterialTheme.colorScheme.onSurface
}

private val NARROW = 350.dp
private const val LOWEST_KNOWN = 40.0
