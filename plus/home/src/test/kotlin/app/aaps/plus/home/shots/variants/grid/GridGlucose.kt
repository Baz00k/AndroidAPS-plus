package app.aaps.plus.home.shots.variants.grid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.R
import app.aaps.plus.home.ageText
import app.aaps.plus.home.largeText

/** The number in the first column of the grid, and what belongs to it in the second one. Its height never changes. */
@Composable
internal fun GridGlucose(glucose: Glucose, onOpen: (HomeDestination) -> Unit, modifier: Modifier = Modifier) {
    if (isLargeText) Column(modifier.fillMaxWidth().padding(bottom = GridSize.gap)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GridSize.margin)) {
            Number(glucose)
            Movement(glucose)
        }
        AgeAndHelp(glucose, onOpen)
    }
    else Row(modifier.fillMaxWidth().height(glucoseHeight()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GridSize.gap)) {
        Number(glucose, Modifier.weight(1f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Movement(glucose)
            AgeAndHelp(glucose, onOpen)
        }
    }
}

@Composable
private fun glucoseHeight(): Dp = maxOf(if (isShort) 72.dp else 80.dp, tileHeight() + if (isShort) 8.dp else 12.dp)

@Composable
private fun Number(glucose: Glucose, modifier: Modifier = Modifier) {
    val text = when (glucose) {
        is Glucose.None    -> stringResource(R.string.home_unknown)
        is Glucose.Current -> glucose.value
        is Glucose.Old     -> glucose.value
    }
    val old = glucose is Glucose.Old
    val strike = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier) {
        Text(
            text = text,
            color = if (old) MaterialTheme.colorScheme.outline else glucose.rangeColor(),
            style = MaterialTheme.typography.displayLarge.steady.copy(fontSize = largeText(64, 0.4f), lineHeight = 1.1.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.offset(x = (-2).dp).then(
                if (old) Modifier.drawWithContent {
                    drawContent()
                    val y = size.height * 0.52f
                    drawLine(strike, Offset(0f, y), Offset(size.width, y), strokeWidth = 4.dp.toPx())
                } else Modifier
            )
        )
    }
}

/** An old reading has no movement: its age stands there, so that nobody takes it for a new one. */
@Composable
private fun Movement(glucose: Glucose) {
    when (glucose) {
        is Glucose.Current -> Row(Modifier.heightIn(min = ARROW), verticalAlignment = Alignment.CenterVertically) {
            glucose.trend?.let {
                Icon(
                    imageVector = if (it.fast) HomeIcons.DoubleArrow else HomeIcons.Arrow,
                    contentDescription = stringResource(it.description),
                    tint = glucose.rangeColor(),
                    modifier = Modifier.padding(end = 8.dp).size(ARROW * GridSize.iconScale).rotate(it.degrees)
                )
            }
            Text(glucose.change ?: stringResource(R.string.home_unknown), style = valueStyles.first(), maxLines = 1, modifier = Modifier.alignByBaseline())
            Text(" " + stringResource(glucose.unit.label), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        }

        is Glucose.Old     -> OldAge(ageText(glucose.ageMinutes))
        is Glucose.None    -> Text(stringResource(R.string.home_no_glucose), style = valueStyles.first(), maxLines = if (isLargeText) 2 else 1)
    }
}

@Composable
private fun AgeAndHelp(glucose: Glucose, onOpen: (HomeDestination) -> Unit) {
    val unit = stringResource(glucose.unit.label)
    when (glucose) {
        is Glucose.Current -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ageText(glucose.ageMinutes), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            when (glucose.range) {
                GlucoseRange.IN_RANGE -> Unit
                GlucoseRange.LOW      -> RangeWord(R.string.home_low, up = false)
                GlucoseRange.HIGH     -> RangeWord(R.string.home_high, up = true)
            }
        }

        is Glucose.Old     -> UnitAndHelp(unit, R.string.home_cgm_app.takeIf { glucose.hasCgmApp }) { onOpen(HomeDestination.CGM_APP) }
        is Glucose.None    -> UnitAndHelp(unit, R.string.home_glucose_source.takeIf { glucose.hasSourceScreen }) { onOpen(HomeDestination.GLUCOSE_SOURCE) }
    }
}

@Composable
private fun RangeWord(word: Int, up: Boolean) {
    Text(" · ", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Icon(if (up) HomeIcons.TriangleUp else HomeIcons.TriangleDown, contentDescription = null, modifier = Modifier.size(labelStyle.fontSize.asDp() * 0.75f))
    Text(" " + stringResource(word), style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
}

@Composable
private fun OldAge(text: String) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(labelStyle.lineDp))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

/** The way to a remedy stands where the age is otherwise. */
@Composable
private fun UnitAndHelp(unit: String, help: Int?, onClick: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(unit, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (help != null) Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(help), style = labelStyle.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.primary)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(labelStyle.lineDp))
    }
}

@Composable
private fun Glucose.rangeColor(): Color = when ((this as? Glucose.Current)?.range) {
    GlucoseRange.LOW            -> clinicalColors.low
    GlucoseRange.HIGH           -> clinicalColors.high
    GlucoseRange.IN_RANGE, null -> MaterialTheme.colorScheme.onSurface
}

private val ARROW = 32.dp
