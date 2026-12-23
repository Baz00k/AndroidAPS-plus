package app.aaps.plus.home.shots.variants.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.ONE_LINE_SCALE

/** How much a row asks for: nothing, a look, or something to do now. */
internal enum class RowTone { REST, OFFER, ACT }

/** The left half of a row: what it opens. [detail] is what limits it, such as the time left. */
internal class RowName(val icon: ImageVector, val label: String, val detail: String? = null, val iconTint: Color? = null)

/** The right half: how it stands. [note] says what [value] is. [sign] is read before the value, [mark] opens a half of its own. */
internal class RowValue(val value: String, val unit: String? = null, val note: String? = null, val sign: ImageVector? = null, val mark: RowMark? = null)

/** An icon with a count, as the bell has. */
internal class RowMark(val icon: ImageVector, val tint: Color, val count: Int)

/** Where a row or a half of one lies in the group: only the corners of the group itself are large. */
internal class Place(val top: Boolean = false, val bottom: Boolean = false, val start: Boolean = true, val end: Boolean = true)

/** The one anatomy of the screen: icon, name, detail, and at the other edge note and value. [width] is that of the row. */
@Composable
internal fun ListRow(name: RowName, value: RowValue, place: Place, minHeight: Dp, width: Dp, onClick: () -> Unit, tone: RowTone = RowTone.REST) =
    RowSurface(place, tone, onClick, Modifier.fillMaxWidth()) {
        val room = width - ROW_PADDING * 2 - ICON - ICON_GAP
        val fit = rowFit(name, value, room)
        Row(Modifier.heightIn(min = minHeight).padding(horizontal = ROW_PADDING), verticalAlignment = Alignment.CenterVertically) {
            LeadingIcon(name)
            if (fit == Fit.ONE_LINE) Row {
                NameText(name, tone, stacked = false, modifier = Modifier.weight(1f).alignByBaseline())
                ValueText(value, tone, stacked = false, modifier = Modifier.alignByBaseline())
            } else {
                NameText(name, tone, stacked = true, modifier = Modifier.weight(1f).padding(end = TEXT_GAP))
                ValueText(value, tone, stacked = fit == Fit.BOTH_STACKED)
            }
        }
    }

/** The same row, cut in the middle because it opens two things. Both halves keep their places. */
@Composable
internal fun SplitRow(
    place: Place,
    minHeight: Dp,
    width: Dp,
    name: RowName,
    onName: () -> Unit,
    value: RowValue,
    onValue: () -> Unit,
    nameTone: RowTone = RowTone.REST,
    running: Running? = null
) {
    val half = (width - INNER_GAP) / 2
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(INNER_GAP)) {
        RowSurface(Place(place.top, place.bottom, start = true, end = false), nameTone, onName, Modifier.width(half).fillMaxHeight()) {
            Row(Modifier.heightIn(min = minHeight).padding(start = ROW_PADDING, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                LeadingIcon(name)
                NameText(name, nameTone, stacked = name.detail != null, oneLine = LocalDensity.current.fontScale <= ONE_LINE_SCALE, modifier = Modifier.weight(1f))
            }
        }
        RowSurface(Place(place.top, place.bottom, start = false, end = true), RowTone.REST, onValue, Modifier.weight(1f).fillMaxHeight()) {
            Box(contentAlignment = Alignment.CenterEnd) {
                Column(Modifier.heightIn(min = minHeight).padding(horizontal = ROW_PADDING), Arrangement.Center, Alignment.End) {
                    ValueText(value, RowTone.REST, stacked = !value.fitsLine(half - ROW_PADDING * 2), fill = true)
                    if (running != null) Text(running.text, style = quietText, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.padding(bottom = 4.dp))
                }
                running?.share?.let { ProgressLine(it, Modifier.align(Alignment.BottomStart)) }
            }
        }
    }
}

/** Something under way: [share] of it is done, null when that is not known. */
internal class Running(val text: String, val share: Float?)

/** How the text of a row fits. Where one line is too short, the detail goes under the name first, then the value under its note. */
private enum class Fit { ONE_LINE, NAME_STACKED, BOTH_STACKED }

@Composable
private fun rowFit(name: RowName, value: RowValue, room: Dp): Fit {
    val measurer = rememberTextMeasurer()
    val label = measurer.width(name.label, labelText)
    val detail = name.detail?.let { measurer.width(it, quietText) } ?: 0.dp
    val trailing = value.width(measurer)
    return when {
        label + (if (name.detail != null) TEXT_GAP + detail else 0.dp) + TEXT_GAP * 2 + trailing <= room -> Fit.ONE_LINE
        maxOf(label, detail) + TEXT_GAP + trailing <= room                                               -> Fit.NAME_STACKED
        else                                                                                             -> Fit.BOTH_STACKED
    }
}

@Composable
private fun RowValue.fitsLine(room: Dp) = width(rememberTextMeasurer()) + (if (mark != null) ICON + TEXT_GAP * 3 else 0.dp) <= room

@Composable
private fun RowValue.width(measurer: TextMeasurer): Dp =
    measurer.width(amount(), valueText) + (note?.let { measurer.width(it, quietText) + TEXT_GAP } ?: 0.dp) + (if (sign != null) SIGN + 4.dp else 0.dp)

@Composable
private fun TextMeasurer.width(text: String, style: TextStyle) = width(AnnotatedString(text), style)

@Composable
private fun TextMeasurer.width(text: AnnotatedString, style: TextStyle) = with(LocalDensity.current) { measure(text, style, softWrap = false, maxLines = 1).size.width.toDp() }

@Composable
private fun RowValue.amount(): AnnotatedString {
    val unitStyle = quietText.toSpanStyle()
    return buildAnnotatedString {
        append(value)
        if (unit != null) withStyle(unitStyle) { append("\u00A0$unit") }
    }
}

@Composable
private fun LeadingIcon(name: RowName) {
    Icon(name.icon, contentDescription = null, tint = name.iconTint ?: quietColor(), modifier = Modifier.padding(end = ICON_GAP).size(ICON))
}

@Composable
private fun NameText(name: RowName, tone: RowTone, stacked: Boolean, modifier: Modifier, oneLine: Boolean = false) {
    val label = @Composable { place: Modifier -> Text(name.label, style = labelText, maxLines = if (oneLine) 1 else 3, overflow = TextOverflow.Ellipsis, modifier = place) }
    val detail = @Composable { place: Modifier -> name.detail?.let { Text(it, style = quietText, color = tone.quietColor(), modifier = place) } }
    if (stacked) Column(modifier) {
        label(Modifier)
        detail(Modifier)
    } else Row(modifier, horizontalArrangement = Arrangement.spacedBy(TEXT_GAP)) {
        label(Modifier.alignByBaseline())
        detail(Modifier.alignByBaseline())
        // As high as a value, so that a name alone in its half stands on the same line as the value beside it.
        Text("", style = valueText, modifier = Modifier.alignByBaseline())
    }
}

/** [fill] lets a mark stand at the start of a half of a row. */
@Composable
private fun ValueText(value: RowValue, tone: RowTone, stacked: Boolean, modifier: Modifier = Modifier, fill: Boolean = false) = Row(
    modifier = if (fill) modifier.fillMaxWidth() else modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.End
) {
    value.mark?.let { mark ->
        Icon(mark.icon, contentDescription = null, tint = mark.tint, modifier = Modifier.size(ICON))
        if (mark.count > 1) Text("${mark.count}", style = quietText, modifier = Modifier.padding(start = 4.dp))
        Box(Modifier.weight(1f))
    }
    val note = @Composable { place: Modifier -> value.note?.let { Text(it, style = quietText, color = tone.quietColor(), maxLines = 1, modifier = place) } }
    if (stacked) Column(horizontalAlignment = Alignment.End) {
        note(Modifier)
        SignedAmount(value)
    } else {
        note(Modifier.alignByBaseline().padding(end = TEXT_GAP))
        SignedAmount(value, Modifier.alignByBaseline())
    }
}

@Composable
private fun SignedAmount(value: RowValue, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    value.sign?.let { Icon(it, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size(SIGN)) }
    Text(value.amount(), style = valueText, maxLines = 1, softWrap = false)
}

@Composable
private fun RowSurface(place: Place, tone: RowTone, onClick: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = place.shape(),
        color = when (tone) {
            RowTone.REST  -> scheme.surfaceContainer
            RowTone.OFFER -> scheme.secondaryContainer
            RowTone.ACT   -> scheme.errorContainer
        },
        contentColor = when (tone) {
            RowTone.REST  -> scheme.onSurface
            RowTone.OFFER -> scheme.onSecondaryContainer
            RowTone.ACT   -> scheme.onErrorContainer
        },
        modifier = modifier.semantics { role = Role.Button },
        content = content
    )
}

@Composable
private fun Place.shape(): Shape {
    val outer = MaterialTheme.shapes.large
    val inner = MaterialTheme.shapes.extraSmall
    fun corner(isOuter: Boolean, outerSize: CornerSize, innerSize: CornerSize) = if (isOuter) outerSize else innerSize
    return outer.copy(
        topStart = corner(top && start, outer.topStart, inner.topStart),
        topEnd = corner(top && end, outer.topEnd, inner.topEnd),
        bottomStart = corner(bottom && start, outer.bottomStart, inner.bottomStart),
        bottomEnd = corner(bottom && end, outer.bottomEnd, inner.bottomEnd)
    )
}

@Composable
private fun RowTone.quietColor(): Color = if (this == RowTone.REST) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current

@Composable
private fun quietColor(): Color {
    val content = LocalContentColor.current
    return if (content == MaterialTheme.colorScheme.onSurface) MaterialTheme.colorScheme.onSurfaceVariant else content
}

@Composable
private fun ProgressLine(share: Float, modifier: Modifier) = Box(modifier.fillMaxWidth().height(4.dp)) {
    Surface(Modifier.fillMaxWidth().fillMaxHeight(), color = clinicalColors.insulinFill) {}
    Surface(Modifier.fillMaxWidth(share).fillMaxHeight(), color = clinicalColors.insulin) {}
}

private val TEXT_GAP = 8.dp
private val SIGN = 20.dp
