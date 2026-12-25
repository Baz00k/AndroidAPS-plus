package app.aaps.plus.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import kotlin.math.max

private val COUNT_HEIGHT = 52.dp

/** From this age on, a reading that still counts says how old it is. */
private const val AGING_MINUTES = 5

@Composable
internal fun CountsCard(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp = COUNT_HEIGHT) = LineCard { BoxWithConstraints {
    // A name, its units and the switch need that much beside each other.
    val narrow = isBigText || maxWidth < 225.dp * LocalDensity.current.fontScale
    Column { CountLines(state, callbacks, height, narrow) }
} }

@Composable
private fun CountLines(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp, narrow: Boolean) {
    val focus = rememberFieldFocus()
    val fits = state.glucose is CalculatorGlucose.Current || state.glucose is CalculatorGlucose.Typed && state.glucose.hasCurrentReading
    // A reading that comes or turns old must not take the field away from under the fingers.
    var inLine by remember { mutableStateOf(fits) }
    if (!focus.has) inLine = fits
    val sides = LocalSides.current
    Column(Modifier.at(Spot.GLUCOSE).typedLine(TypedField.GLUCOSE)) {
        Restrained(sides?.typed == TypedField.GLUCOSE) { if (inLine) GlucoseInLine(state, callbacks, focus, height) else GlucoseOpened(state, callbacks, focus, height) }
        if (sides?.typed == TypedField.GLUCOSE) sides.under?.invoke()
    }
    CountLine(stringResource(R.string.calculator_trend), state.trend, state.decimals, Spot.TREND, CountSwitch.TREND, callbacks, height, narrow)
    if (state.target != null) CountLine(stringResource(R.string.calculator_target, state.target.value), state.target.line, state.decimals, Spot.TARGET, CountSwitch.TARGET, callbacks, height, narrow, enabled = state.glucoseLine.on)
    CountLine(stringResource(R.string.calculator_carbs_on_board), state.carbsOnBoard, state.decimals, Spot.CARBS_ON_BOARD, CountSwitch.CARBS_ON_BOARD, callbacks, height, narrow)
    CountLine(stringResource(R.string.calculator_insulin_on_board), state.insulinOnBoard, state.decimals, Spot.INSULIN_ON_BOARD, CountSwitch.INSULIN_ON_BOARD, callbacks, height, narrow)
}

@Composable
private fun CountLine(name: String, line: CountedLine, decimals: Int, spot: Spot, which: CountSwitch, callbacks: CalculatorCallbacks, height: Dp, narrow: Boolean, enabled: Boolean = true) =
    Row(Modifier.at(spot).fillMaxWidth().heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
        if (narrow) Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(name, style = nameStyle)
            CountUnits(line, decimals)
        } else {
            Text(name, style = nameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            CountUnits(line, decimals)
        }
        LineSwitch(name, line, decimals, which, callbacks, Modifier.padding(start = 12.dp), enabled)
    }

/** A line that is off keeps its units, struck: they are what the dose lacks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CountUnits(line: CountedLine, decimals: Int, modifier: Modifier = Modifier) = FlowRow(modifier.clearAndSetSemantics { }) {
    if (line.units == null) Text(stringResource(R.string.calculator_unknown), style = nameStyle, color = quietInk)
    else {
        val struck = if (line.on) null else TextDecoration.LineThrough
        val number = if (line.on) MaterialTheme.colorScheme.onSurface else homeColors.old
        Text(signedUnitsText(line.units, decimals), style = nameStyle.copy(textDecoration = struck), color = number, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        Text(" " + stringResource(R.string.calculator_unit_insulin), style = labelStyle.copy(textDecoration = struck), color = if (line.on) quietInk else number, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
    }
}

@Composable
private fun LineSwitch(name: String, line: CountedLine, decimals: Int, which: CountSwitch, callbacks: CalculatorCallbacks, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val spoken = when {
        line.units == null -> stringResource(R.string.calculator_a11y_unknown, name)
        line.on            -> stringResource(R.string.calculator_a11y_counted, name, signedUnitsText(line.units, decimals))
        else               -> stringResource(R.string.calculator_a11y_not_counted, name)
    }
    Switch(
        checked = line.on,
        onCheckedChange = { callbacks.onSwitch(which, it) },
        enabled = line.available && enabled,
        thumbContent = if (line.on) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }) else null,
        colors = SwitchDefaults.colors(checkedIconColor = if (scheme.surface.luminance() > 0.5f) scheme.primary else scheme.onPrimaryContainer, disabledUncheckedTrackColor = Color.Transparent),
        modifier = modifier.semantics { contentDescription = spoken }
    )
}

/**
 * The value begins where the steppers begin. It gives way to long units, then has a line of its own, as always with large text.
 * Whatever does not fit beside something else stands under it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlucoseInLine(state: CalculatorState, callbacks: CalculatorCallbacks, focus: FieldFocus, height: Dp) {
    val big = isBigText
    val name = stringResource(R.string.calculator_glucose)
    val unit = stringResource(state.unit.label)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = maxWidth
        Layout(content = {
            FlowRow {
                Text(name, style = nameStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                val age = (state.glucose as? CalculatorGlucose.Current)?.ageMinutes ?: 0
                if (age >= AGING_MINUTES) Text(stringResource(R.string.calculator_minutes, age), style = labelStyle, color = quietInk, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp).alignByBaseline())
            }
            GlucoseField(state, callbacks, focus, unit)
            // Only measured: how wide the value is with its unit.
            Row(Modifier.clearAndSetSemantics { }) {
                Text(state.typing[TypedField.GLUCOSE].textOr(state.glucose.value.ifEmpty { ask(unit) }), style = nameStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                if (state.glucose.range != GlucoseRange.IN_RANGE) Box(Modifier.size(14.dp * HomeGrid.iconScale))
                Text(" $unit", style = labelStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
            }
            CountUnits(state.glucoseLine, state.decimals)
            LineSwitch(name, state.glucoseLine, state.decimals, CountSwitch.GLUCOSE, callbacks)
        }) { children, constraints ->
            val whole = constraints.maxWidth
            val gap = 8.dp.roundToPx()
            val switch = children[4].measure(Constraints(maxWidth = whole))
            val besideSwitch = Constraints(maxWidth = max(0, whole - switch.width - gap))
            val label = children[0].measure(besideSwitch)
            val text = children[2].measure(Constraints())
            val units = children[3].measure(besideSwitch)
            val least = minOf(text.width + 20.dp.roundToPx(), whole)
            fun field(width: Int) = children[1].measure(Constraints.fixedWidth(width))
            if (big) {
                val pad = 6.dp.roundToPx()
                val room = besideSwitch.maxWidth - units.width - gap
                if (least <= room) {
                    val field = field(minOf(text.width + 24.dp.roundToPx(), room))
                    val height = pad + label.height + field.height + pad
                    return@Layout layout(whole, height) {
                        label.placeRelative(0, pad)
                        field.placeRelative(0, pad + label.height)
                        units.placeRelative(field.width + gap, pad + label.height + field.baseline() - units.baseline())
                        switch.placeRelative(whole - switch.width, (height - switch.height) / 2)
                    }
                }
                val field = field(least)
                val line = max(label.height, switch.height)
                return@Layout layout(whole, pad + line + field.height + units.height + pad) {
                    label.placeRelative(0, pad + (line - label.height) / 2)
                    switch.placeRelative(whole - switch.width, pad + (line - switch.height) / 2)
                    field.placeRelative(0, pad + line)
                    units.placeRelative(0, pad + line + field.height)
                }
            }
            val unitsStart = whole - switch.width - 12.dp.roundToPx() - units.width
            val wanted = whole - stepperWidth(room, fontScale).roundToPx()
            val end = unitsStart - gap
            val own = end - least < label.width + gap
            val start = if (own) minOf(wanted, whole - least) else minOf(maxOf(wanted, label.width + gap), end - least)
            val field = field(if (own) whole - start else end - start)
            val line = maxOf(height.roundToPx(), label.height)
            val base = (line - label.height) / 2 + label.baseline()
            val under = unitsStart < label.width + gap
            val space = 4.dp.roundToPx()
            layout(whole, line + (if (own) field.height + space else 0) + if (under) units.height + space else 0) {
                label.placeRelative(0, base - label.baseline())
                switch.placeRelative(whole - switch.width, (line - switch.height) / 2)
                if (under) units.placeRelative(whole - units.width, line + field.height + space) else units.placeRelative(unitsStart, base - units.baseline())
                field.placeRelative(start, if (own) line else base - field.baseline())
            }
        }
    }
}

private fun Placeable.baseline(): Int = this[FirstBaseline]

@Composable
private fun GlucoseField(state: CalculatorState, callbacks: CalculatorCallbacks, focus: FieldFocus, unit: String) {
    val typing = state.typing[TypedField.GLUCOSE]
    val range = state.glucose.range
    val spokenRange = when (range) {
        GlucoseRange.LOW      -> stringResource(R.string.calculator_a11y_low)
        GlucoseRange.IN_RANGE -> null
        GlucoseRange.HIGH     -> stringResource(R.string.calculator_a11y_high)
    }
    NumberField(
        field = TypedField.GLUCOSE, value = state.glucose.value, unit = unit,
        spoken = listOfNotNull(stringResource(R.string.calculator_a11y_field, stringResource(R.string.calculator_glucose), typing.textOr(state.glucose.value), unit), spokenRange).joinToString(", "),
        typing = typing, wrong = typing?.isWrong == true, standing = if (state.glucose is CalculatorGlucose.Typed) Standing.CHANGED else Standing.READ,
        callbacks = callbacks, decimals = state.unit.decimals, focus = focus, ink = range.color, ask = ask(unit).takeIf { state.glucose.value.isEmpty() },
        mark = range.icon?.let { icon -> { RangeMark(icon, range.color ?: LocalContentColor.current) } }
    )
}

@Composable
private fun RangeMark(icon: ImageVector, color: Color) = Icon(icon, contentDescription = null, tint = color, modifier = Modifier.padding(end = 4.dp).size(10.dp * HomeGrid.iconScale))

@Composable
private fun ask(unit: String): String = stringResource(R.string.calculator_enter, unit)

private val GlucoseUnitLabel.decimals: Int get() = if (this == GlucoseUnitLabel.MGDL) 0 else 1

internal val CalculatorGlucose.value: String
    get() = when (this) {
        is CalculatorGlucose.Current -> value
        is CalculatorGlucose.Typed   -> value
        // Too old to be offered again.
        is CalculatorGlucose.Old,
        CalculatorGlucose.None       -> ""
    }

internal val CalculatorGlucose.range: GlucoseRange
    get() = when (this) {
        is CalculatorGlucose.Current -> range
        is CalculatorGlucose.Typed   -> range
        is CalculatorGlucose.Old,
        CalculatorGlucose.None       -> GlucoseRange.IN_RANGE
    }

internal val GlucoseRange.color: Color?
    @Composable get() = when (this) {
        GlucoseRange.LOW      -> homeColors.low
        GlucoseRange.IN_RANGE -> null
        GlucoseRange.HIGH     -> homeColors.high
    }

internal val GlucoseRange.icon: ImageVector?
    get() = when (this) {
        GlucoseRange.LOW      -> HomeIcons.TriangleDown
        GlucoseRange.IN_RANGE -> null
        GlucoseRange.HIGH     -> HomeIcons.TriangleUp
    }

/** Without a current reading the field is open by itself, and stays so after a value was typed. */
@Composable
private fun GlucoseOpened(state: CalculatorState, callbacks: CalculatorCallbacks, focus: FieldFocus, height: Dp) {
    val name = stringResource(R.string.calculator_glucose)
    val old = state.glucose as? CalculatorGlucose.Old
    val before: @Composable () -> Unit = {
        if (old != null) {
            val spoken = stringResource(R.string.calculator_a11y_old_value, old.value)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(old.value, style = nameStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = spoken })
                Age(old.ageMinutes)
            }
        }
    }
    val hasValue = state.glucose is CalculatorGlucose.Typed
    val sides = LocalSides.current
    val beside = sides?.typed == TypedField.GLUCOSE
    if (!beside) Row(Modifier.fillMaxWidth().heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
        if (isBigText) Column(Modifier.weight(1f).padding(bottom = 8.dp)) {
            Text(name, style = nameStyle)
            before()
            if (hasValue) CountUnits(state.glucoseLine, state.decimals)
        } else {
            Text(name, style = nameStyle, modifier = Modifier.padding(end = 12.dp))
            Box(Modifier.weight(1f)) { before() }
            if (hasValue) CountUnits(state.glucoseLine, state.decimals)
        }
        LineSwitch(name, state.glucoseLine, state.decimals, CountSwitch.GLUCOSE, callbacks, Modifier.padding(start = 12.dp))
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 4.dp), contentAlignment = Alignment.CenterEnd) {
        val unit = stringResource(state.unit.label)
        val typing = state.typing[TypedField.GLUCOSE]
        val nothing = !hasValue && typing?.text.isNullOrEmpty()
        val widest = widestField(TypedField.GLUCOSE, unit, state.unit.decimals, ask = ask(unit))
        val wide = stepperWidth(maxWidth, LocalDensity.current.fontScale)
        val own = needsOwnLine(wide, widest, if (nothing) 0.dp else fieldWidth(typing.textOr(state.glucose.value), unit), left = !focus.has)
        val close = beside && (sides?.isBig == true || own)
        if (beside) Text(name, style = nameStyle, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.CenterStart).widthIn(max = (maxWidth - 8.dp - if (close) maxOf(wide, widest) else wide).coerceAtLeast(0.dp)))
        CompositionLocalProvider(LocalHasSteps provides (!own || !close && maxWidth >= widest + STEPS_WIDTH)) { Stepper(
            field = TypedField.GLUCOSE, value = state.glucose.value, unit = unit, name = name, spokenUnit = unit, typing = typing, wrong = typing?.isWrong == true,
            standing = if (hasValue) Standing.CHANGED else Standing.USUAL, callbacks = callbacks, canLess = (hasValue || typing?.isWrong == true) && typing.canLess, canMore = (hasValue || typing?.isWrong == true) && typing.canMore,
            modifier = if (close) Modifier.width(maxOf(wide, widest)) else if (own) Modifier.fillMaxWidth() else Modifier.width(wide),
            decimals = state.unit.decimals, focus = focus, ask = ask(unit).takeIf { nothing }, hasSteps = !nothing
        ) }
    }
}

/** As beside an old glucose on home. */
@Composable
private fun Age(minutes: Int?) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 6.dp, end = 10.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp * HomeGrid.iconScale))
        Text(ageText(minutes), style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

@Composable
internal fun ageText(minutes: Int?): String = when {
    minutes == null -> stringResource(R.string.calculator_wrong_time)
    minutes < 60    -> stringResource(R.string.calculator_minutes_ago, minutes)
    else            -> stringResource(R.string.calculator_hours_ago, minutes / 60)
}
