package app.aaps.plus.home.calculator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.HomeGrid

/** Off, a changed field keeps the tone of the others. Only for a pair of pictures. */
internal val LocalFilledFields = staticCompositionLocalOf { true }

internal val FIELD_WIDTH = 104.dp
/** Of a unit in a filled field. */
internal val filledUnit: Color
    @Composable get() = if (LocalFilledFields.current) MaterialTheme.colorScheme.onSecondaryContainer else quiet

internal val ROW = 56.dp

private val buttonColor: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest
private val buttonInk: Color
    @Composable get() = MaterialTheme.colorScheme.primary

/** Names and values. */
internal val textStyle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp, fontFeatureSettings = "tnum")

/** The value of carbs, and the title. */
internal val leadStyle: TextStyle
    @Composable get() = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum")

internal val quiet: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** The digits of [text] in ink, its words and units one step quieter. */
@Composable
internal fun figure(text: String, unitSize: Int = 14, ink: Color = Color.Unspecified, unitInk: Color = quiet): AnnotatedString = buildAnnotatedString {
    for (part in Regex("[+−\\-]?[\\d.]+|[^\\d.+−\\-]+").findAll(text).map { it.value }) {
        if (part.any(Char::isDigit)) withStyle(SpanStyle(color = ink)) { append(part) }
        else withStyle(SpanStyle(fontSize = unitSize.sp, color = unitInk, fontWeight = FontWeight.Normal)) { append(part) }
    }
}

/** Rows that belong together, as in the sheets of home. */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)

@Composable
internal fun Segment(content: @Composable ColumnScope.() -> Unit) = Surface(
    Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface
) { Column(content = content) }

@Composable
internal fun RoundButton(icon: ImageVector, spoken: String, enabled: Boolean = true, onClick: () -> Unit) = FilledTonalIconButton(
    onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp),
    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = buttonColor, contentColor = buttonInk)
) { Icon(icon, contentDescription = spoken, modifier = Modifier.size(20.dp)) }

@Composable
internal fun AddButton(text: String, modifier: Modifier, onClick: () -> Unit) = FilledTonalButton(
    onClick = onClick, modifier = modifier.height(40.dp), contentPadding = ButtonDefaults.TextButtonContentPadding,
    colors = ButtonDefaults.filledTonalButtonColors(containerColor = buttonColor, contentColor = buttonInk)
) { Text(text, style = textStyle, maxLines = 1, softWrap = false) }

/** A value that is typed after a tap, filled like an [OptionTile] when it is [changed]. [typed] is what stands there while the keyboard is open. */
@Composable
internal fun Field(value: AnnotatedString, typed: String?, unit: String, changed: Boolean = false, style: TextStyle = textStyle, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val filled = changed && typed == null && LocalFilledFields.current
    Surface(
        onClick = onClick, modifier = Modifier.size(FIELD_WIDTH, 40.dp), shape = RoundedCornerShape(12.dp),
        color = if (filled) scheme.secondaryContainer else scheme.surfaceBright, contentColor = if (filled) scheme.onSecondaryContainer else scheme.onSurface,
        border = if (typed != null) BorderStroke(2.dp, scheme.primary) else null
    ) {
        Row(Modifier, Arrangement.Center, Alignment.CenterVertically) {
            if (typed == null) Text(value, style = style, maxLines = 1, softWrap = false)
            else {
                Text(typed.replace('-', '−'), style = style, maxLines = 1, softWrap = false)
                Box(Modifier.padding(start = 1.dp).size(2.dp, 24.dp).background(scheme.primary))
                Text(figure(" $unit"), style = style, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** − and + stand at the same place whatever the value is. */
@Composable
internal fun Stepper(name: String, canStep: Boolean = true, onStep: (Int) -> Unit, field: @Composable () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    RoundButton(Icons.Filled.Remove, "$name −", canStep) { onStep(-1) }
    Box(Modifier.padding(horizontal = 8.dp)) { field() }
    RoundButton(Icons.Filled.Add, "$name +") { onStep(1) }
}

@Composable
internal fun OnOff(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked = on, onCheckedChange = onChange, enabled = enabled,
    thumbContent = if (on) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }) else null
)

/** Only the value. Filled when it is not the usual one. */
@Composable
internal fun OptionTile(text: AnnotatedString, changed: Boolean, modifier: Modifier, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = modifier.height(60.dp), shape = MaterialTheme.shapes.large,
        color = if (changed) scheme.secondaryContainer else scheme.surfaceContainer,
        contentColor = if (changed) scheme.onSecondaryContainer else scheme.onSurface
    ) {
        Row(Modifier.padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            icon()
            Text(text, style = textStyle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
