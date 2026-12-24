package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.lineDp
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.smaller

/** How far a value is from what it usually is. [USUAL] is gray, [READ] comes from AAPS, [SET] is by the user, [CHANGED] is by the user and counts in a way that is easily forgotten. */
internal enum class Standing { USUAL, READ, SET, CHANGED }

/** A value with its unit, which is smaller and gray but has the same weight. [before] is a word in front, as in "in 20 min". */
internal class Value(val number: String, val unit: String = "", val before: String = "", val words: Boolean = false)

internal val quietInk: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
internal fun Card(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.fillMaxWidth()
) { Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), content = content) }

@Composable
internal fun RowScope.ValueText(value: Value, standing: Standing, style: TextStyle = nameStyle, number: Color? = null, caret: Boolean = false, filled: Boolean = standing == Standing.CHANGED, struck: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val weight = if (standing == Standing.SET || standing == Standing.CHANGED) FontWeight.Medium else FontWeight.Normal
    val line = if (struck) TextDecoration.LineThrough else null
    val ink = number ?: if (standing == Standing.USUAL) quietInk else if (filled) scheme.onPrimaryContainer else scheme.onSurface
    val unit = if (caret || filled) ink else quietInk
    val unitStyle = (if (value.words) style else labelStyle).copy(fontWeight = weight)
    if (value.before.isNotEmpty()) Text("${value.before} ", style = unitStyle, color = unit, modifier = Modifier.alignByBaseline())
    if (value.number.isNotEmpty()) Text(value.number, style = style.copy(fontWeight = weight, textDecoration = line), color = ink, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
    if (caret) Box(Modifier.align(Alignment.CenterVertically).padding(horizontal = 1.dp).size(2.dp, style.lineDp * 0.85f).background(number ?: scheme.primary))
    if (value.unit.isNotEmpty()) Text((if (value.number.isEmpty()) "" else " ") + value.unit, style = unitStyle.copy(textDecoration = line), color = if (struck) ink else unit, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
}

/** What a [Capsule] says about itself beside its value. */
internal enum class Input { RESTING, TYPED, WRONG }

private val Input.color: Color?
    @Composable @ReadOnlyComposable get() = when (this) {
        Input.RESTING -> null
        Input.TYPED   -> MaterialTheme.colorScheme.primary
        Input.WRONG   -> MaterialTheme.colorScheme.error
    }

/**
 * − value +, one surface. Tapping the value types it. A [bare] one has no surface until it is typed or changed, so that carbs are the only open field
 * at rest. A null [onStep] leaves out − and +, because there is nothing to step from, and [value] says what to do.
 */
@Composable
internal fun Capsule(
    value: Value,
    standing: Standing,
    name: String,
    modifier: Modifier = Modifier,
    input: Input = Input.RESTING,
    style: TextStyle = nameStyle,
    canLess: Boolean = true,
    canMore: Boolean = true,
    bare: Boolean = false,
    onType: () -> Unit = {},
    onStep: ((Int) -> Unit)? = {}
) {
    val scheme = MaterialTheme.colorScheme
    val changed = standing == Standing.CHANGED && input == Input.RESTING
    val ring = input.color
    val open = !bare || ring != null
    Row(
        modifier
            .heightIn(min = 48.dp)
            .background(if (changed) scheme.primaryContainer else if (open) scheme.surfaceBright else Color.Transparent, CircleShape)
            .then(if (ring == null) Modifier else Modifier.border(2.dp, ring, CircleShape))
            .clip(CircleShape)
            .clickable(onClickLabel = "Type", onClick = onType)
            .semantics { contentDescription = name },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onStep != null) StepCircle(Icons.Filled.Remove, "Less, $name", canLess, onFill = changed, bare = !open && !changed) { onStep(-1) }
        Row(Modifier.weight(1f), Arrangement.Center) {
            if (onStep == null && ring == null) Text(value.number, style = nameStyle.copy(fontWeight = FontWeight.Medium), color = scheme.primary, maxLines = 1)
            else ValueText(value, if (ring == null) standing else Standing.SET, style, number = if (input == Input.WRONG) scheme.error else null, caret = ring != null, filled = changed)
        }
        if (onStep != null) StepCircle(Icons.Filled.Add, "More, $name", canMore, onFill = changed, bare = !open && !changed) { onStep(1) }
    }
}

@Composable
private fun StepCircle(icon: ImageVector, spoken: String, enabled: Boolean, onFill: Boolean, bare: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (bare) scheme.surfaceBright else if (onFill && scheme.surface.luminance() > 0.5f) scheme.surface else scheme.surfaceContainerHigh,
            contentColor = scheme.primary, disabledContainerColor = if (bare) scheme.surfaceContainerHigh else scheme.surfaceContainer
        )
    ) { Icon(icon, contentDescription = spoken, modifier = Modifier.size(24.dp)) }
}

/** What helps with the value of the capsule above it, and is as wide as that. */
@Composable
internal fun HelpButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, spoken: String = text, enabled: Boolean = true, onClick: () -> Unit) = Surface(
    onClick = onClick,
    enabled = enabled,
    shape = CircleShape,
    color = MaterialTheme.colorScheme.surfaceBright,
    contentColor = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.38f),
    modifier = modifier.heightIn(min = 40.dp)
) {
    Row(Modifier.clearAndSetSemantics { contentDescription = spoken }.padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
    }
}

/** The switch at the right edge of a line. */
@Composable
internal fun CountSwitch(on: Boolean, enabled: Boolean, name: String, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = on,
        onCheckedChange = onChange,
        enabled = enabled,
        thumbContent = if (on) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }) else null,
        colors = SwitchDefaults.colors(checkedIconColor = if (scheme.surface.luminance() > 0.5f) scheme.primary else scheme.onPrimaryContainer, disabledUncheckedTrackColor = Color.Transparent),
        modifier = Modifier.semantics { contentDescription = name }
    )
}

internal enum class TileLook { USUAL, CHANGED, URGENT }

/** An option: its value alone, with an icon that says of what. */
@Composable
internal fun OptionSquare(icon: ImageVector, text: String, look: TileLook, spoken: String, urgent: Color, onUrgent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink) = when (look) {
        TileLook.USUAL   -> scheme.surfaceContainer to quietInk
        TileLook.CHANGED -> scheme.primaryContainer to scheme.onPrimaryContainer
        TileLook.URGENT  -> urgent to onUrgent
    }
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = color, contentColor = ink, modifier = modifier) {
        Row(Modifier.clearAndSetSemantics { contentDescription = spoken }.padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), Arrangement.spacedBy(HomeGrid.tilePadding), Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp * HomeGrid.iconScale))
            val style = if (look == TileLook.USUAL) nameStyle else nameStyle.copy(fontWeight = FontWeight.Medium)
            BoxWithConstraints { Text(text, style = fitting(listOf(1f, 0.94f, 0.88f).map(style::smaller), maxWidth) { listOf(text to it) }, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** Name left and [capsule] right, both on one baseline. With large text the capsule has a line of its own. */
@Composable
internal fun EnterLine(name: String, input: Input, minHeight: Dp, mark: @Composable () -> Unit = {}, helps: (@Composable RowScope.() -> Unit)? = null, capsule: @Composable (Modifier) -> Unit) = BoxWithConstraints {
    val wide = capsuleWidth(maxWidth)
    val big = isBigText
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        val label: @Composable (Modifier) -> Unit = {
            Text(name, style = if (input != Input.RESTING) nameStyle.copy(fontWeight = FontWeight.Medium) else nameStyle, color = input.color ?: Color.Unspecified, maxLines = 1, softWrap = false, modifier = it)
        }
        if (big) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                label(Modifier.weight(1f))
                mark()
            }
            capsule(Modifier.fillMaxWidth().padding(bottom = 8.dp))
        } else Box(Modifier.heightIn(min = minHeight), contentAlignment = Alignment.Center) {
            Row {
                label(Modifier.weight(1f).alignByBaseline())
                Box(Modifier.align(Alignment.CenterVertically).padding(end = 4.dp)) { mark() }
                capsule(Modifier.width(wide).alignByBaseline())
            }
        }
        if (helps != null) Row(
            (if (big) Modifier.fillMaxWidth() else Modifier.width(wide)).padding(bottom = if (big) 8.dp else 4.dp),
            Arrangement.spacedBy(HomeGrid.gap),
            content = helps
        )
    }
}

/** Of [room] inside a card. The names need 92 dp, and more than 240 dp would tear − and + apart. */
internal fun capsuleWidth(room: Dp): Dp = minOf(240.dp, room - 92.dp)
