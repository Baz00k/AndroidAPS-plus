package app.aaps.plus.home.shots.variants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.Forecast
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.R
import app.aaps.plus.home.ageText
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelSizes
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.lineDp
import app.aaps.plus.home.shortDuration
import app.aaps.plus.home.smaller
import app.aaps.plus.home.steady

/** `GlucoseHeader` as it is, except for [BESIDE_BIG]. Glucose stands over the first column of tiles, the forecast over the second one, built like a tile. Their figures share one baseline. */
@Composable
internal fun WideGlucoseHeader(glucose: Glucose, forecast: Forecast?, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val narrow = maxWidth < NARROW
    // A long number moves the forecast aside rather than losing its change.
    val column = if (isBigText) 0.dp else (maxWidth - HomeGrid.gap) / 2
    val forecastBelow = narrow && isBigText
    val description = spokenGlucose(glucose)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            Row(
                modifier = Modifier
                    .widthIn(min = column)
                    .alignBy(LastBaseline)
                    .padding(start = HomeGrid.tilePadding)
                    .clearAndSetSemantics { contentDescription = description },
                horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)
            ) {
                Number(glucose, if (narrow || isBigText && this@BoxWithConstraints.maxWidth < BESIDE_BIG) 58 else 64, Modifier.alignBy(LastBaseline))
                if (glucose is Glucose.Current) Movement(glucose, Modifier.alignBy(LastBaseline))
            }
            if (!forecastBelow) ForecastFigure(forecast, glucose.unit, Modifier.weight(1f).alignBy(LastBaseline).padding(start = HomeGrid.tilePadding))
        }
        // The line of the number leaves room under its digits.
        Details(glucose, this@BoxWithConstraints.maxWidth - HomeGrid.tilePadding * 2, onOpen, Modifier.offset(y = (-9).dp).padding(horizontal = HomeGrid.tilePadding))
        if (forecastBelow) ForecastLine(forecast, glucose.unit, Modifier.padding(horizontal = HomeGrid.tilePadding).padding(bottom = HomeGrid.gap))
    }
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
        color = if (glucose is Glucose.Old) homeColors.old else glucose.rangeColor(),
        style = MaterialTheme.typography.displayLarge.steady.copy(
            fontSize = largeText(size, 0.4f), lineHeight = 1.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em, textDirection = TextDirection.Ltr
        ),
        maxLines = 1,
        softWrap = false,
        modifier = if (glucose is Glucose.Old) modifier.drawWithContent {
            drawContent()
            val y = this.size.height * STRIKE_HEIGHT
            drawLine(strike, Offset(0f, y), Offset(this.size.width, y), strokeWidth = 4.dp.toPx())
        } else modifier
    )
}

@Composable
private fun Movement(glucose: Glucose.Current, modifier: Modifier) = Column(modifier) {
    glucose.trend?.let { trend ->
        Icon(
            imageVector = if (trend.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow,
            contentDescription = null,
            tint = glucose.rangeColor(),
            modifier = Modifier.size(26.dp * HomeGrid.iconScale).rotate(trend.degrees)
        )
    }
    Text(glucose.change ?: stringResource(R.string.home_unknown), style = headerFigure.copy(textDirection = TextDirection.Ltr), maxLines = 1, softWrap = false)
}

@Composable
private fun ForecastFigure(forecast: Forecast?, unit: GlucoseUnitLabel, modifier: Modifier) {
    val spoken = spokenForecast(forecast, unit)
    val label = headerLabel
    Column(modifier.clearAndSetSemantics { contentDescription = spoken }) {
        Text(
            text = forecastLabel(forecast),
            style = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = label.fontSize * 0.52f, maxFontSize = label.fontSize, stepSize = 0.5.sp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) { ForecastValue(forecast) }
    }
}

/** For a small phone at big text, where the forecast has no room beside the glucose. The label gives way to a low. */
@Composable
private fun ForecastLine(forecast: Forecast?, unit: GlucoseUnitLabel, modifier: Modifier) = BoxWithConstraints(modifier) {
    val spoken = spokenForecast(forecast, unit)
    val label = forecastLabel(forecast)
    val low = if (forecast?.lowAt == null) "" else " " + stringResource(R.string.home_low)
    val style = headerLabel
    val strong = style.copy(fontWeight = FontWeight.Medium)
    val figure = headerFigure
    val aside = HomeGrid.gap * 2 + if (low.isEmpty()) 0.dp else style.lineDp * RANGE_ICON
    val share = fitting(labelSizes, maxWidth - aside) { listOf(label to style.smaller(it), forecast?.value.orEmpty() to figure, low to strong) }
    Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        Text(label, style = style.smaller(share), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.alignByBaseline())
        ForecastValue(forecast)
    }
}

/** The figure, and in what room it leaves a low that comes before its time: with the clock time if that fits, else the word. */
@Composable
private fun RowScope.ForecastValue(forecast: Forecast?) {
    Text(forecast?.value ?: stringResource(R.string.home_unknown), style = headerFigure.copy(textDirection = TextDirection.Ltr), maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
    val lowAt = forecast?.lowAt ?: return
    BoxWithConstraints(Modifier.weight(1f).alignByBaseline()) {
        val strong = headerLabel.copy(fontWeight = FontWeight.Medium)
        val word = stringResource(R.string.home_low)
        val withTime = stringResource(R.string.home_low_at, lowAt)
        val sizes = labelSizes
        // The time is spoken too, so large text rather leaves it out than makes it small.
        val looks = (sizes.filter { it >= 0.75f }.map { withTime to it } + sizes.map { word to it }).map { (text, share) -> text to strong.smaller(share) }
        val (text, style) = fitting(looks, maxWidth - strong.lineDp * RANGE_ICON) { (text, its) -> listOf(" $text" to its) }
        RangeWord(HomeIcons.TriangleDown, text, style)
    }
}

@Composable
private fun RangeWord(icon: ImageVector, text: String, style: TextStyle) = Row(verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(style.lineDp * RANGE_ICON))
    Text(" $text", style = style, maxLines = 1, softWrap = false)
}

@Composable
private fun forecastLabel(forecast: Forecast?): String =
    if (forecast == null) stringResource(R.string.home_graph_forecast) else stringResource(R.string.home_forecast_in, shortDuration(forecast.minutesAhead))

@Composable
private fun spokenForecast(forecast: Forecast?, unit: GlucoseUnitLabel): String =
    if (forecast == null) stringResource(R.string.home_a11y_forecast_unknown)
    else listOfNotNull(
        stringResource(R.string.home_a11y_forecast, forecast.value, stringResource(unit.label), shortDuration(forecast.minutesAhead)),
        forecast.lowAt?.let { stringResource(R.string.home_a11y_low_from, it) }
    ).joinToString(", ")

/** One line at every text size, so that the tiles stay where they are when glucose leaves its range or gets old. */
@Composable
private fun Details(glucose: Glucose, room: Dp, onOpen: (HomeDestination) -> Unit, modifier: Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val unit = stringResource(glucose.unit.label)
    val middle = when (glucose) {
        is Glucose.None    -> SEPARATOR + stringResource(R.string.home_no_glucose)
        is Glucose.Current -> SEPARATOR + ageText(glucose.ageMinutes)
        is Glucose.Old     -> ageText(glucose.ageMinutes)
    }
    val range = when ((glucose as? Glucose.Current)?.range) {
        GlucoseRange.LOW            -> HomeIcons.TriangleDown to stringResource(R.string.home_low)
        GlucoseRange.HIGH           -> HomeIcons.TriangleUp to stringResource(R.string.home_high)
        GlucoseRange.IN_RANGE, null -> null
    }
    val help = when {
        glucose is Glucose.None && glucose.hasSourceScreen -> HomeDestination.GLUCOSE_SOURCE to stringResource(R.string.home_glucose_source)
        glucose is Glucose.Old && glucose.hasCgmApp        -> HomeDestination.CGM_APP to stringResource(R.string.home_cgm_app)
        else                                               -> null
    }
    val base = labelStyle
    val sizes = labelSizes
    val line = base.lineDp
    val beside = (if (range == null) 0.dp else line * RANGE_ICON) + if (glucose is Glucose.Old) line * 0.9f + 28.dp else 0.dp
    val texts = unit + middle + (range?.let { "$SEPARATOR ${it.second}" }.orEmpty())
    val withHelp = help?.let { texts + it.second }
    // A smaller line first. Where even that is too long, the button goes.
    val looks = listOfNotNull(withHelp?.let { it to line + 16.dp }, texts to 0.dp).flatMap { (text, more) -> sizes.map { Triple(text, more, base.smaller(it)) } }
    val (shown, _, style) = fitting(looks, room - beside, aside = { it.second }) { (text, _, its) -> listOf(text to its.copy(fontWeight = FontWeight.Medium)) }
    val strong = style.copy(fontWeight = FontWeight.Medium)
    Row(modifier.height(line + 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
            Text(unit, style = style, color = quiet, maxLines = 1)
            when (glucose) {
                is Glucose.None    -> Text(middle, style = strong, maxLines = 1)
                is Glucose.Current -> Text(middle, style = style, color = quiet, maxLines = 1)
                is Glucose.Old     -> OldAge(middle, strong)
            }
            if (range != null) {
                Text(SEPARATOR, style = style, color = quiet)
                RangeWord(range.first, range.second, strong)
            }
        }
        if (help != null && shown == withHelp) Help(help.second, strong) { onOpen(help.first) }
    }
}

@Composable
private fun OldAge(text: String, style: TextStyle) = Surface(
    shape = CircleShape,
    color = MaterialTheme.colorScheme.inverseSurface,
    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    modifier = Modifier.padding(start = 8.dp)
) {
    Row(Modifier.fillMaxHeight().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(labelStyle.lineDp * 0.9f))
        Text(text, style = style, maxLines = 1)
    }
}

/** Higher than its line for the finger, which moves nothing. */
@Composable
private fun Help(text: String, style: TextStyle, onClick: () -> Unit) = Row(
    modifier = Modifier.requiredHeight(48.dp).clickable(role = Role.Button, onClick = onClick).padding(start = 16.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Text(text, style = style, color = MaterialTheme.colorScheme.primary, maxLines = 1)
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(labelStyle.lineDp))
}

/** The figures beside the glucose take less of the text size than those of the tiles: they share a line with a large number. */
private val headerFigure: TextStyle
    @Composable @ReadOnlyComposable
    get() = figureStyle.copy(fontSize = largeText(22, 0.6f))

private val headerLabel: TextStyle
    @Composable @ReadOnlyComposable
    get() = labelStyle.copy(fontSize = largeText(14, 0.6f))

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> homeColors.low
    GlucoseRange.HIGH           -> homeColors.high
    GlucoseRange.IN_RANGE, null -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun spokenGlucose(glucose: Glucose): String {
    val unit = stringResource(glucose.unit.label)
    return when (glucose) {
        is Glucose.None    -> stringResource(R.string.home_no_glucose)
        is Glucose.Old     -> stringResource(R.string.home_a11y_old_glucose, ageText(glucose.ageMinutes), glucose.value, unit)
        is Glucose.Current -> listOfNotNull(
            stringResource(R.string.home_a11y_glucose, glucose.value, unit),
            stringResource(
                when (glucose.range) {
                    GlucoseRange.LOW      -> R.string.home_low
                    GlucoseRange.IN_RANGE -> R.string.home_a11y_in_range
                    GlucoseRange.HIGH     -> R.string.home_high
                }
            ),
            glucose.trend?.let { stringResource(it.description) },
            glucose.change?.let { stringResource(R.string.home_a11y_change, it) },
            ageText(glucose.ageMinutes)
        ).joinToString(", ")
    }
}

private val NARROW = 350.dp

/** Below it, at big text, the number is smaller so that the forecast keeps its hours. */
private val BESIDE_BIG = 380.dp
private const val RANGE_ICON = 0.5f
private const val SEPARATOR = " · "
private const val STRIKE_HEIGHT = 0.52f
