package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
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
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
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
internal fun Card(vertical: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.fillMaxWidth()
) { Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = vertical), content = content) }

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

/** What a [Field] says about itself beside its value. */
internal enum class Input { RESTING, TYPED, WRONG }

private val Input.color: Color?
    @Composable @ReadOnlyComposable get() = when (this) {
        Input.RESTING -> null
        Input.TYPED   -> MaterialTheme.colorScheme.primary
        Input.WRONG   -> MaterialTheme.colorScheme.error
    }

/** Between Material's `outlineVariant` and `outline`: a field at rest is also told by its fill, its form and its place. */
internal val quietEdge: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.run { lerp(outlineVariant, outline, 0.35f) }

/** Material's outlined field in its round form. Only what can be typed has an edge. */
@Composable
internal fun Field(name: String, changed: Boolean, input: Input, onType: () -> Unit, modifier: Modifier = Modifier, minHeight: Dp = 40.dp, content: @Composable RowScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val fill = if (changed) scheme.primaryContainer else scheme.surfaceContainerLowest
    Box(
        modifier.minimumInteractiveComponentSize().clip(CircleShape).clickable(onClickLabel = "Type", onClick = onType).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true
    ) {
        Edge(fill, input, Modifier.matchParentSize())
        Box(Modifier.heightIn(min = minHeight).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Row(verticalAlignment = Alignment.CenterVertically, content = content) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Edge(fill: Color, input: Input, modifier: Modifier) {
    val ring = input.color
    OutlinedTextFieldDefaults.Container(
        enabled = true,
        isError = input == Input.WRONG,
        interactionSource = remember { MutableInteractionSource() },
        modifier = modifier,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = fill, errorContainerColor = fill, unfocusedBorderColor = ring ?: quietEdge),
        shape = CircleShape,
        unfocusedBorderThickness = if (ring == null) 1.dp else 2.dp
    )
}

/**
 * − field +. Tapping the value types it. A null [onStep] leaves out − and +, because there is nothing to step from, and [value] says what to do.
 */
@Composable
internal fun Stepper(
    value: Value,
    standing: Standing,
    name: String,
    modifier: Modifier = Modifier,
    input: Input = Input.RESTING,
    style: TextStyle = nameStyle,
    canLess: Boolean = true,
    canMore: Boolean = true,
    minHeight: Dp = 40.dp,
    onType: () -> Unit = {},
    onStep: ((Int) -> Unit)? = {}
) {
    val changed = standing == Standing.CHANGED && input == Input.RESTING
    val typed = input != Input.RESTING
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (onStep != null) StepButton(Icons.Filled.Remove, "Less, $name", canLess) { onStep(-1) }
        Field(name, changed, input, onType, Modifier.weight(1f), minHeight) {
            ValueText(value, if (typed) Standing.SET else standing, style, number = if (input == Input.WRONG) MaterialTheme.colorScheme.error else null, caret = typed, filled = changed)
        }
        if (onStep != null) StepButton(Icons.Filled.Add, "More, $name", canMore) { onStep(1) }
    }
}

/** What does something is a tone without an edge, in the ink of an action. */
@Composable
private fun StepButton(icon: ImageVector, spoken: String, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        FilledTonalIconButton(
            onClick = onClick,
            enabled = enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.primary, disabledContainerColor = scheme.surfaceContainerHigh)
        ) { Icon(icon, contentDescription = spoken, modifier = Modifier.size(24.dp)) }
    }
}

/** What helps with the value of the field above it. */
@Composable
internal fun HelpButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, spoken: String = text, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.primary, disabledContainerColor = scheme.surfaceContainerHigh),
        contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = modifier
    ) {
        Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
        }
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

/** An option: its value alone, with an icon that says of what. The arrow of a drop-down says that it is a [choice]. */
@Composable
internal fun OptionButton(icon: ImageVector, text: String, look: TileLook, spoken: String, modifier: Modifier = Modifier, choice: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink) = when (look) {
        TileLook.USUAL   -> scheme.surfaceContainerHigh to scheme.onSurface
        TileLook.CHANGED -> scheme.primaryContainer to scheme.onPrimaryContainer
        TileLook.URGENT  -> homeColors.act to homeColors.onAct
    }
    val quiet = if (look == TileLook.USUAL) scheme.onSurfaceVariant else ink
    FilledTonalButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = color, contentColor = ink),
        contentPadding = PaddingValues(start = HomeGrid.tilePadding, end = if (choice) 4.dp else HomeGrid.tilePadding, top = 4.dp, bottom = 4.dp),
        modifier = modifier
    ) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = quiet, modifier = Modifier.padding(end = 8.dp).size(24.dp * HomeGrid.iconScale))
            val style = if (look == TileLook.USUAL) nameStyle else nameStyle.copy(fontWeight = FontWeight.Medium)
            BoxWithConstraints(Modifier.weight(1f)) { Text(text, style = fitting(listOf(1f, 0.94f, 0.88f).map(style::smaller), maxWidth) { listOf(text to it) }, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (choice) Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = quiet, modifier = Modifier.size(24.dp))
        }
    }
}

/** Name left and [stepper] right, both on one baseline. With large text the stepper has a line of its own. */
@Composable
internal fun EnterLine(name: String, input: Input, minHeight: Dp, mark: @Composable () -> Unit = {}, helps: (@Composable RowScope.() -> Unit)? = null, stepper: @Composable (Modifier) -> Unit) = BoxWithConstraints {
    val wide = stepperWidth(maxWidth, LocalDensity.current.fontScale)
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
            stepper(Modifier.fillMaxWidth().padding(bottom = 8.dp))
        } else Box(Modifier.heightIn(min = minHeight), contentAlignment = Alignment.Center) {
            Row {
                label(Modifier.weight(1f).alignByBaseline())
                Box(Modifier.align(Alignment.CenterVertically).padding(end = 4.dp)) { mark() }
                stepper(Modifier.width(wide).alignByBaseline())
            }
        }
        if (helps != null) Row(
            (if (big) Modifier.fillMaxWidth() else Modifier.width(wide)).padding(bottom = if (big) 8.dp else if (minHeight < 50.dp) 0.dp else 4.dp),
            Arrangement.spacedBy(HomeGrid.gap),
            content = helps
        )
    }
}

/** Of [room] inside a card. The names need 92 dp and more with larger text, and more than 240 dp would tear − and + apart. */
internal fun stepperWidth(room: Dp, fontScale: Float): Dp = minOf(240.dp, room - maxOf(92.dp, 88.dp * fontScale))
