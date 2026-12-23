package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** [showHelp] is false where the button beside an old or missing reading has no room. */
@Composable
internal fun GlucoseHeader(glucose: Glucose, showHelp: Boolean, tight: Boolean, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) {
    val help = when {
        !showHelp                                          -> null
        glucose is Glucose.None && glucose.hasSourceScreen -> HomeDestination.GLUCOSE_SOURCE to R.string.home_glucose_source
        glucose is Glucose.Old && glucose.hasCgmApp        -> HomeDestination.CGM_APP to R.string.home_cgm_app
        else                                               -> null
    }
    val description = spokenGlucose(glucose)
    val padding = if (tight && !isBigText) 4.dp else 8.dp
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (isBigText) 146.dp else maxOf(if (tight) 72.dp else 92.dp, wrappedHeight() + padding * 2))
            .padding(vertical = padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Reading(glucose, Modifier.weight(1f).clearAndSetSemantics { contentDescription = description })
        if (help != null) HelpButton(stringResource(help.second)) { onOpen(help.first) }
    }
}

/** Kept free where the range may take a line of its own, so that the cards stay where they are when glucose leaves its range. */
@Composable
private fun wrappedHeight(): Dp = if (LocalDensity.current.fontScale <= ONE_LINE_SCALE) 0.dp else movementHeight() + textHeight(14) * 1.15f * 2 + LINE_GAP

@Composable
private fun Reading(glucose: Glucose, modifier: Modifier) {
    if (isBigText) Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Number(glucose)
            Column {
                Movement(glucose)
                Unit(glucose)
            }
        }
        Details(Modifier.heightIn(min = oldAgeHeight())) { AgeAndRange(glucose) }
    } else Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Number(glucose)
        // An old reading has no movement, so its label may take a line of its own without moving the cards.
        Column(if (glucose is Glucose.Old) Modifier.align(Alignment.Bottom).padding(bottom = 2.dp) else Modifier) {
            if (glucose !is Glucose.Old) Movement(glucose)
            Details {
                Unit(glucose)
                AgeAndRange(glucose)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(LINE_GAP),
        itemVerticalAlignment = Alignment.CenterVertically
    ) { content() }
}

@Composable
private fun Number(glucose: Glucose) {
    val colors = homeColors
    val text = when (glucose) {
        is Glucose.None    -> stringResource(R.string.home_unknown)
        is Glucose.Current -> glucose.value
        is Glucose.Old     -> glucose.value
    }
    val strike = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = text,
        color = if (glucose is Glucose.Old) colors.old else glucose.rangeColor(),
        style = homeText(largeText(64, 0.4f), FontWeight.Medium).copy(letterSpacing = (-0.03).em, lineHeight = 1.em, textDirection = TextDirection.Ltr),
        maxLines = 1,
        softWrap = false,
        modifier = if (glucose is Glucose.Old) Modifier.drawWithContent {
            drawContent()
            val y = size.height * STRIKE_HEIGHT
            drawLine(strike, Offset(-2.dp.toPx(), y), Offset(size.width + 2.dp.toPx(), y), strokeWidth = size.height * STRIKE_WIDTH)
        } else Modifier
    )
}

/** At large text it keeps its height for an old reading, so that the unit stays where it is. */
@Composable
private fun Movement(glucose: Glucose) {
    val iconSize = movementHeight()
    if (glucose is Glucose.None) {
        Text(stringResource(R.string.home_no_glucose), style = homeText(16.sp, FontWeight.Medium))
        return
    }
    Row(
        modifier = Modifier.heightIn(min = iconSize),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (glucose !is Glucose.Current) return@Row
        glucose.trend?.let { trend ->
            Icon(
                imageVector = if (trend.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow,
                contentDescription = null,
                tint = glucose.rangeColor(),
                modifier = Modifier
                    .size(iconSize)
                    .rotate(trend.degrees)
            )
        }
        Text(
            text = glucose.change ?: stringResource(R.string.home_unknown),
            style = homeText(largeText(26, 0.5f), FontWeight.Medium).copy(textDirection = TextDirection.Ltr),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun Unit(glucose: Glucose) {
    Text(stringResource(glucose.unit.label), style = homeText(14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

@Composable
private fun AgeAndRange(glucose: Glucose) {
    when (glucose) {
        is Glucose.None    -> return
        is Glucose.Old     -> OldAge(ageText(glucose.ageMinutes))
        is Glucose.Current -> {
            Text(ageText(glucose.ageMinutes), style = homeText(14.sp), maxLines = 1)
            when (glucose.range) {
                GlucoseRange.IN_RANGE -> return
                GlucoseRange.LOW      -> RangeWord(R.string.home_low, up = false)
                GlucoseRange.HIGH     -> RangeWord(R.string.home_high, up = true)
            }
        }
    }
}

@Composable
private fun RangeWord(word: Int, up: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(if (up) HomeIcons.TriangleUp else HomeIcons.TriangleDown, contentDescription = null, modifier = Modifier.size(textHeight(12)))
        Text(stringResource(word), style = homeText(14.sp, FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun OldAge(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface
    ) {
        Row(
            modifier = Modifier
                .height(oldAgeHeight())
                .padding(start = 6.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(textHeight(18)))
            Text(text, style = homeText(14.sp, FontWeight.Medium), maxLines = 1)
        }
    }
}

@Composable
private fun HelpButton(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = homeText(14.sp, FontWeight.Medium), maxLines = 1)
        }
    }
}

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> homeColors.low
    GlucoseRange.HIGH           -> homeColors.high
    GlucoseRange.IN_RANGE, null -> MaterialTheme.colorScheme.onSurface
}

/** Kept free at large text also while the age is plain, so that the cards below never move. */
@Composable
private fun oldAgeHeight() = textHeight(18) + 8.dp

@Composable
private fun movementHeight() = (34 * (1 + (LocalDensity.current.fontScale - 1) * 0.3f)).dp

/** The size of an icon that grows with the text beside it. */
@Composable
private fun textHeight(size: Int) = with(LocalDensity.current) { size.sp.toDp() }

@Composable
internal fun ageText(minutes: Int): String = when {
    minutes < 60      -> stringResource(R.string.home_minutes_ago, minutes)
    minutes < 24 * 60 -> stringResource(R.string.home_hours_ago, minutes / 60)
    else              -> stringResource(R.string.home_days_ago, minutes / (24 * 60))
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

private val LINE_GAP = 4.dp
private const val STRIKE_HEIGHT = 0.55f
private const val STRIKE_WIDTH = 0.08f
