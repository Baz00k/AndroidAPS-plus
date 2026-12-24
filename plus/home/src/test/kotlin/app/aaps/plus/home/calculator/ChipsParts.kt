package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.lineDp
import app.aaps.plus.home.nameStyle

/** The width of every stepper, so that − and + stand under each other whatever the value is. */
internal val StepperWidth = 224.dp

/** A number with its unit, which is one step quieter. [before] is a quiet word in front, as in "in 20 min". */
internal val LocalTrial = androidx.compose.runtime.staticCompositionLocalOf { "" }

internal class Amount(val number: String, val unit: String = "", val before: String = "", val usual: Boolean = false)

internal val amountStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = nameStyle.copy(fontWeight = FontWeight.Medium)

internal val strongStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = figureStyle.copy(fontWeight = FontWeight.Medium)

@Composable
internal fun ChipsGroup(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    modifier = Modifier.fillMaxWidth()
) { Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), content = content) }

@Composable
internal fun GroupRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable
internal fun RowName(text: String, modifier: Modifier = Modifier) = Text(text, style = nameStyle, maxLines = 1, modifier = modifier)

@Composable
internal fun RowScope.AmountText(amount: Amount, style: TextStyle, caret: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    if (amount.before.isNotEmpty()) Text("${amount.before} ", style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
    Text(amount.number, style = if (amount.usual) style.copy(fontWeight = FontWeight.Normal) else style, color = if (amount.usual) scheme.onSurfaceVariant else scheme.onSurface, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
    if (caret) Box(Modifier.align(Alignment.CenterVertically).padding(start = 1.dp).size(2.dp, style.lineDp * 0.85f).background(scheme.primary))
    if (amount.unit.isNotEmpty()) Text(" ${amount.unit}", style = labelStyle, color = scheme.onSurfaceVariant, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
}

@Composable
internal fun Stepper(amount: Amount, spoken: String, typed: Boolean = false, style: TextStyle = amountStyle, canLess: Boolean = true, modifier: Modifier = Modifier, onType: () -> Unit = {}, onStep: (Int) -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    if (LocalTrial.current == "apart") {
        Row(modifier.width(StepperWidth), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            StepButton(Icons.Filled.Remove, "Less $spoken", canLess, scheme.secondaryContainer) { onStep(-1) }
            Row(
                Modifier.weight(1f).height(40.dp).background(scheme.surfaceBright, CircleShape).then(if (typed) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier),
                Arrangement.Center, Alignment.CenterVertically
            ) { Row { AmountText(amount, style, caret = typed) } }
            StepButton(Icons.Filled.Add, "More $spoken", true, scheme.secondaryContainer) { onStep(1) }
        }
        return
    }
    Row(
        modifier
            .width(StepperWidth)
            .height(48.dp)
            .background(scheme.surfaceBright, CircleShape)
            .then(if (typed) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier)
            .clip(CircleShape)
            .clickable(onClick = onType),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StepButton(Icons.Filled.Remove, "Less $spoken", canLess) { onStep(-1) }
        Row(Modifier.weight(1f), Arrangement.Center) { AmountText(amount, style, caret = typed) }
        StepButton(Icons.Filled.Add, "More $spoken") { onStep(1) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, spoken: String, enabled: Boolean = true, color: Color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick: () -> Unit) = IconButton(
    onClick = onClick,
    enabled = enabled,
    colors = IconButtonDefaults.iconButtonColors(containerColor = color, contentColor = MaterialTheme.colorScheme.primary, disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer)
) { Icon(icon, contentDescription = spoken, modifier = Modifier.size(24.dp)) }

/** What the rows of the second group count: signed units, then the switch. */
@Composable
internal fun RowScope.Counted(state: CalculatorState, which: CalculatorSwitch, callbacks: CalculatorCallbacks) {
    val scheme = MaterialTheme.colorScheme
    val switch = state.switch(which)
    val unknown = switch.position is SwitchPosition.Unavailable
    Row(Modifier.weight(1f), Arrangement.End) {
        if (switch.isOn) AmountText(Amount(signedUnits(switch.units).removeSuffix(" U"), "U"), nameStyle)
        else if (unknown && which != CalculatorSwitch.GLUCOSE) Text("--", style = nameStyle, color = scheme.onSurfaceVariant)
    }
    Switch(
        checked = switch.isOn,
        onCheckedChange = { callbacks.onSwitch(which, it) },
        enabled = !unknown || (switch.position as SwitchPosition.Unavailable).reason == SwitchReason.OLD_GLUCOSE,
        thumbContent = if (switch.isOn) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }) else null,
        colors = SwitchDefaults.colors(checkedIconColor = if (scheme.surface.luminance() > 0.5f) scheme.primary else scheme.onPrimaryContainer, disabledUncheckedTrackColor = Color.Transparent),
        modifier = Modifier.padding(start = 12.dp)
    )
}

@Composable
internal fun AddButton(grams: Int, modifier: Modifier = Modifier, onClick: () -> Unit) = Surface(
    onClick = onClick,
    shape = CircleShape,
    color = MaterialTheme.colorScheme.surfaceBright,
    contentColor = MaterialTheme.colorScheme.primary,
    modifier = modifier.height(40.dp)
) {
    Box(contentAlignment = Alignment.Center) { Text(if (grams < 0) "−${-grams}" else "+$grams", style = labelStyle.copy(fontWeight = FontWeight.Medium)) }
}
