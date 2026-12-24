package app.aaps.plus.home.calculator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelSizes
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.lineDp
import app.aaps.plus.home.smaller

internal enum class TileLook {

    /** As usual. */
    PLAIN,

    /** The user chose something else than usual. */
    CHANGED,

    /** Its panel is open. */
    OPEN,

    /** Counts for nothing. */
    OFF,

    /** Nothing goes on without it. */
    REQUIRED
}

internal enum class CheckMark { ON, OFF, NONE, OPENS }

internal val tileHeight: Dp
    @Composable @ReadOnlyComposable
    get() = labelStyle.lineDp + maxOf(figureStyle.lineDp, HomeGrid.mark) + HomeGrid.tileInset * 2

/** The anatomy of home's tile: a name with a detail, below it the value with its unit, and at the end a check where it is a switch. */
@Composable
internal fun CalcTile(
    name: String,
    value: String,
    modifier: Modifier,
    onClick: () -> Unit,
    detail: String? = null,
    /** Follows the value, smaller. */
    unit: String = "",
    look: TileLook = TileLook.PLAIN,
    check: CheckMark = CheckMark.OPENS,
    struckValue: Boolean = false,
    struckUnit: Boolean = false,
    valueColor: Color? = null,
    detailPill: Boolean = false,
    after: (Pair<ImageVector, String>)? = null,
    shape: Shape = MaterialTheme.shapes.large
) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink, quiet) = when (look) {
        TileLook.PLAIN   -> Triple(scheme.surfaceContainer, scheme.onSurface, scheme.onSurfaceVariant)
        TileLook.CHANGED -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.onSecondaryContainer)
        TileLook.OPEN    -> Triple(scheme.surfaceContainerHighest, scheme.onSurface, scheme.onSurfaceVariant)
        TileLook.REQUIRED -> Triple(homeColors.act, homeColors.onAct, homeColors.onAct)
        TileLook.OFF     -> Triple(scheme.surface, scheme.onSurfaceVariant, scheme.onSurfaceVariant)
    }
    val itsShape = if (look == TileLook.OPEN) (shape as RoundedCornerShape).copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) else shape
    Surface(
        onClick = onClick,
        modifier = modifier.height(tileHeight),
        shape = itsShape,
        color = color,
        contentColor = ink,
        border = if (look == TileLook.OFF) BorderStroke(1.dp, scheme.outlineVariant) else null
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = HomeGrid.tilePadding), contentAlignment = Alignment.CenterStart) {
            val room = maxWidth
            Column {
                NameLine(name, detail, detailPill, look == TileLook.CHANGED, quiet, room)
                Row(Modifier.fillMaxWidth().height(maxOf(figureStyle.lineDp, HomeGrid.mark)), verticalAlignment = Alignment.CenterVertically) {
                    ValueText(value, unit, valueColor ?: ink, quiet, struckValue, struckUnit, after, Modifier.weight(1f))
                    when (check) {
                        CheckMark.NONE  -> Unit
                        CheckMark.OPENS -> if (look == TileLook.OPEN) Icon(
                            Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = quiet, modifier = Modifier.size(24.dp * HomeGrid.iconScale)
                        )
                        else            -> Check(check == CheckMark.ON)
                    }
                }
            }
        }
    }
}

@Composable
private fun NameLine(name: String, detail: String?, pill: Boolean, strong: Boolean, quiet: Color, room: Dp) {
    val base = if (strong) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle
    val end = if (pill) detail.orEmpty() else detail?.let { " · $it" }.orEmpty()
    val aside = if (pill) 22.dp else 0.dp
    val style = fitting(labelSizes.map { base.smaller(it) }, room - aside) { listOf(name + end to it) }
    Row(Modifier.height(labelStyle.lineDp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = style, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (pill) {
            val scheme = MaterialTheme.colorScheme
            Surface(Modifier.padding(start = 6.dp), CircleShape, scheme.inverseSurface, scheme.inverseOnSurface) {
                Text(end, style = style.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 8.dp))
            }
        } else if (end.isNotEmpty()) Text(end, style = style, color = quiet, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ValueText(
    value: String, unit: String, ink: Color, quiet: Color, struckValue: Boolean, struckUnit: Boolean, after: Pair<ImageVector, String>?, modifier: Modifier
) = BoxWithConstraints(modifier) {
    val small = labelStyle
    val shares = labelSizes
    val looks = listOf(1f, 0.93f, 0.86f, 0.8f, 0.73f).map { figureStyle.smaller(it) }.flatMap { figure -> shares.take(3).map { figure to small.smaller(it) } }
    val afterRoom = if (after == null) 0.dp else 20.dp
    val (figure, unitStyle) = fitting(looks, maxWidth - afterRoom) { (its, itsUnit) -> listOf(value to its, " $unit" to itsUnit, after?.second.orEmpty() to itsUnit) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, style = figure.struck(struckValue), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
        if (unit.isNotEmpty()) {
            Text(" ", style = unitStyle, modifier = Modifier.alignByBaseline())
            Text(unit, style = unitStyle.struck(struckUnit), color = quiet, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        }
        if (after != null) {
            Icon(after.first, contentDescription = null, modifier = Modifier.padding(start = 8.dp, end = 4.dp).size(9.dp * HomeGrid.iconScale))
            Text(after.second, style = unitStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        }
    }
}

internal fun TextStyle.struck(on: Boolean) = if (on) copy(textDecoration = TextDecoration.LineThrough) else this

@Composable
private fun Check(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val size = 24.dp * HomeGrid.iconScale
    if (on) Box(Modifier.size(size).background(scheme.primary, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Check, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(size * 0.7f))
    } else Box(Modifier.size(size).border(2.dp, scheme.outline, CircleShape))
}

/** What an open tile holds. It hangs under the row and has the tone of its tile. */
@Composable
internal fun Panel(
    /** Whether the open tile is the left one of its row, null when it takes the whole width. */
    left: Boolean?, content: @Composable ColumnScope.() -> Unit) = Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = (MaterialTheme.shapes.large as RoundedCornerShape).let { if (left != false) it.copy(topStart = CornerSize(0.dp)) else it }
        .let { if (left != true) it.copy(topEnd = CornerSize(0.dp)) else it },
    color = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor = MaterialTheme.colorScheme.onSurface
) { Column(Modifier.padding(HomeGrid.tilePadding), verticalArrangement = Arrangement.spacedBy(HomeGrid.gap), content = content) }

/** Fixed values to choose from with one tap. */
@Composable
internal fun Choices(texts: List<String>, chosen: Int?, onChoose: (Int) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (line in texts.withIndex().chunked(if (isBigText) 3 else texts.size)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        for ((index, text) in line) PanelButton(text, Modifier.weight(1f), index == chosen) { onChoose(index) }
    }
}

@Composable
internal fun PanelButton(text: String, modifier: Modifier = Modifier, chosen: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (chosen) scheme.primary else scheme.surface,
        contentColor = if (chosen) scheme.onPrimary else scheme.onSurface
    ) {
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(text, style = labelStyle.copy(fontSize = labelStyle.fontSize * 1.07f, fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
        }
    }
}

/** A number to type, with its unit. It has an outline, which no tile has. */
@Composable
internal fun NumberField(name: String, text: String, unit: String, typing: Boolean, modifier: Modifier = Modifier, quietText: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = scheme.surface,
        border = BorderStroke(if (typing) 2.dp else 1.dp, if (typing) scheme.primary else scheme.outline)
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(name, style = labelStyle, color = if (typing) scheme.primary else scheme.onSurfaceVariant, maxLines = 1)
            Row {
                Text(text, style = figureStyle, color = if (quietText) scheme.onSurfaceVariant else scheme.onSurface, maxLines = 1, modifier = Modifier.alignByBaseline())
                if (typing) Caret(figureStyle.lineDp * 0.85f)
                Text(" $unit", style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
            }
        }
    }
}

@Composable
internal fun RowScope.Caret(height: Dp) = Box(Modifier.align(Alignment.CenterVertically).padding(start = 1.dp).width(2.dp).height(height).background(MaterialTheme.colorScheme.primary))
