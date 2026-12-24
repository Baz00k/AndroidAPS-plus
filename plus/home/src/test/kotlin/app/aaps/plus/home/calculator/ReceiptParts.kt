package app.aaps.plus.home.calculator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.steady

/** Where the box to tick stands. Every amount ends before it, with or without a box. */
internal val BoxColumn = 48.dp

/** The number that is being typed. */
internal val entryStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.typography.displaySmall.steady.copy(fontSize = largeText(36, 0.4f), lineHeight = 1.15.em, letterSpacing = 0.em)

@Composable
internal fun Paper(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = modifier.fillMaxWidth()
) { Column(content = content) }

private val isTall: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalWindowInfo.current.containerDpSize.height >= 880.dp

internal enum class Amount { COUNTS, OFF, NOTHING }

@Composable
internal fun AmountText(value: Double?, amount: Amount, modifier: Modifier = Modifier, style: TextStyle = nameStyle) {
    val zero = value != null && signedUnits(value).first().isDigit()
    Text(
        text = signedUnits(value),
        style = style.copy(fontWeight = if (amount == Amount.COUNTS && value != null && !zero) FontWeight.Medium else FontWeight.Normal, textAlign = TextAlign.End),
        color = if (amount == Amount.COUNTS && !zero) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        textDecoration = if (amount == Amount.OFF && value != null) TextDecoration.LineThrough else null,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
    )
}

@Composable
internal fun Name(name: String, opens: Boolean = false, open: Boolean = false, style: TextStyle = nameStyle, color: Color = Color.Unspecified) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(name, style = style, color = color, modifier = Modifier.weight(1f, fill = false))
    if (opens) Icon(
        if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 2.dp).size(20.dp * HomeGrid.iconScale)
    )
}

@Composable
internal fun Detail(text: String, strong: Boolean = false) = Text(
    text = text,
    style = if (strong) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle,
    color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
)

/** A line of the receipt: what it is, where the amount comes from, the amount, and the box that lets it count. */
@Composable
internal fun Line(
    onClick: () -> Unit,
    amount: @Composable () -> Unit,
    box: @Composable () -> Unit = {},
    enabled: Boolean = true,
    text: @Composable ColumnScope.() -> Unit
) = Surface(onClick = onClick, enabled = enabled, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (isTall) 56.dp else 52.dp).padding(start = HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 5.dp), content = text)
        Box(Modifier.padding(start = 8.dp)) { amount() }
        Box(Modifier.width(BoxColumn), contentAlignment = Alignment.Center) { box() }
    }
}

@Composable
internal fun Tick(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Checkbox(checked = on, onCheckedChange = onChange, enabled = enabled)

/** An option that is no line of the sum: its name over its value. */
@Composable
internal fun Option(name: String, value: String, changed: Boolean, open: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Surface(onClick = onClick, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface, modifier = modifier) {
        Column(Modifier.heightIn(min = 52.dp).padding(horizontal = HomeGrid.tilePadding, vertical = 5.dp), Arrangement.Center) {
            Name(name, opens = true, open = open)
            Detail(value, strong = changed)
        }
    }

@Composable
internal fun Pair(modifier: Modifier = Modifier, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) =
    if (isBigText) Column(modifier) {
        first(Modifier.fillMaxWidth())
        second(Modifier.fillMaxWidth())
    } else Row(modifier) {
        first(Modifier.weight(1f))
        second(Modifier.weight(1f))
    }

/** 40 dp high in a target of 48 dp. */
@Composable
internal fun RowScope.Chip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) scheme.primary else scheme.surfaceBright,
        contentColor = if (selected) scheme.onPrimary else scheme.primary,
        modifier = Modifier.weight(1f).padding(vertical = 4.dp)
    ) {
        Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
            Text(text, style = labelStyle.copy(fontSize = largeText(14, 0.4f), fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
        }
    }
}

@Composable
internal fun Chips(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(8.dp), content = content)

/** The field for a number, with its unit inside. [text] is null when nothing was entered. */
@Composable
internal fun NumberField(text: String?, unit: String, typing: Boolean, error: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val line = if (error) scheme.error else scheme.primary
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceBright,
        contentColor = if (error) scheme.error else scheme.onSurface,
        border = if (typing) BorderStroke(2.dp, line) else null,
        modifier = modifier
    ) {
        Box(Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) { Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text ?: "0", style = entryStyle, color = if (text == null) homeColors.old else Color.Unspecified, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
            if (typing) Box(Modifier.padding(start = 2.dp).size(2.dp, 34.dp).background(line))
            Text(" $unit", style = nameStyle, color = scheme.onSurfaceVariant, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        } }
    }
}
