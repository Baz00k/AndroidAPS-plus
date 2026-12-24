package app.aaps.plus.home.calculator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.asDp
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.steady
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun CarbsField(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val scheme = MaterialTheme.colorScheme
    val typing = state.typing?.takeIf { it.field == TypedField.CARBS }
    val error = typing?.error
    val accent = if (error != null) homeColors.critical else scheme.primary
    val text = typing?.text ?: state.carbs.toString()
    val number = MaterialTheme.typography.displayLarge.steady.copy(fontSize = largeText(56, 0.4f), lineHeight = 1.1.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = scheme.surface,
        border = BorderStroke(if (typing != null) 2.dp else 1.dp, if (typing != null) accent else scheme.outline)
    ) {
        @Composable fun Name() = Row {
                Text("Carbs", style = labelStyle, color = if (typing != null) accent else scheme.onSurfaceVariant)
                val more = error ?: state.carbsPart?.takeIf { state.carbs > 0 }?.let { (if (state.laterCarbs != null) "${state.carbsNow} g now, " else "") + signedUnits(it) }
                if (more != null) Text(" · $more", style = if (error != null) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle, color = if (error != null) accent else scheme.onSurfaceVariant)
            }

        @Composable fun Number(modifier: Modifier) = Row(modifier) {
                Text(text, style = number, color = if (text == "0") homeColors.old else if (error != null) accent else scheme.onSurface, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                if (typing != null) Caret(number.fontSize.asDp() * 0.85f)
                Text(" g", style = MaterialTheme.typography.titleLarge.steady, color = scheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
        }

        @Composable fun Buttons() = Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            for (grams in state.addButtons) Surface(
                onClick = { callbacks.onAddCarbs(grams) }, modifier = Modifier.size(if (isBigText) 72.dp else 52.dp, if (isBigText) 60.dp else 52.dp), shape = CircleShape, color = scheme.surfaceContainerHigh, contentColor = scheme.primary
            ) { Box(contentAlignment = Alignment.Center) { Text((if (grams < 0) "−" else "+") + abs(grams), style = MaterialTheme.typography.titleMedium.steady.copy(fontSize = largeText(16, 0.6f)), maxLines = 1, softWrap = false) } }
        }
        val padding = Modifier.padding(start = HomeGrid.tilePadding, end = HomeGrid.tilePadding, top = HomeGrid.tileInset, bottom = 6.dp)
        if (isBigText) Column(padding, Arrangement.spacedBy(HomeGrid.gap)) { Name(); Number(Modifier); Buttons() }
        else Column(padding) { Name(); Row(verticalAlignment = Alignment.CenterVertically) { Number(Modifier.weight(1f)); Buttons() } }
    }
}

private fun CalculatorState.look(editor: CalculatorEditor, changed: Boolean) =
    if (this.editor == editor) TileLook.OPEN else if (changed) TileLook.CHANGED else TileLook.PLAIN

internal fun CalculatorState.clock(minutes: Int): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(now + minutes * 60_000L))

@Composable
internal fun CarbTimeTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) {
    val minutes = state.carbTime
    CalcTile(
        name = if (minutes == 0) "Eat" else if (minutes > 0) "Eat at ${state.clock(minutes)}" else "Eaten at ${state.clock(minutes)}",
        detail = "reminder".takeIf { state.reminder && minutes > 0 },
        value = if (minutes == 0) "Now" else if (minutes > 0) "In $minutes" else "${-minutes}",
        unit = if (minutes == 0) "" else if (minutes > 0) "min" else "min ago",
        look = state.look(CalculatorEditor.CARB_TIME, minutes != 0),
        modifier = modifier,
        onClick = { callbacks.onOpen(CalculatorEditor.CARB_TIME) }
    )
}

@Composable
internal fun CorrectionTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) = CalcTile(
    name = "Correction by hand",
    value = if (state.correction == 0.0) "0" else signedUnits(state.correction).removeSuffix(" U"),
    unit = "U",
    look = state.look(CalculatorEditor.CORRECTION, state.correction != 0.0),
    modifier = modifier,
    onClick = { callbacks.onOpen(CalculatorEditor.CORRECTION) }
)

/** One tile in two halves: the reading, which opens, and what it adds, which is a switch. */
@Composable
internal fun GlucoseRow(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val corner = CornerSize(4.dp)
    val shape = MaterialTheme.shapes.large as RoundedCornerShape
    if (isBigText) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ReadingTile(state, callbacks, Modifier.fillMaxWidth(), shape.copy(bottomStart = corner, bottomEnd = corner))
        SwitchTile(state, CalculatorSwitch.GLUCOSE, callbacks, Modifier.fillMaxWidth(), shape.copy(topStart = corner, topEnd = corner))
    } else BoxWithConstraints {
        // The right half begins where the right column does, so that its text stands in line with it.
        val column = (maxWidth - HomeGrid.gap) / 2
        val open = state.editor == CalculatorEditor.GLUCOSE
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ReadingTile(state, callbacks, Modifier.weight(1f), shape.copy(topEnd = corner, bottomEnd = corner))
            SwitchTile(state, CalculatorSwitch.GLUCOSE, callbacks, Modifier.width(column), if (open) shape.copy(topStart = corner, bottomStart = corner, bottomEnd = corner) else shape.copy(topStart = corner, bottomStart = corner))
        }
    }
}

@Composable
private fun ReadingTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier, shape: RoundedCornerShape) {
    val glucose = state.glucose
    val sensor = glucose as? CalculatorGlucose.Sensor
    val typed = glucose as? CalculatorGlucose.Typed
    val range = typed?.range ?: sensor?.takeUnless { it.old }?.range
    CalcTile(
        name = "Glucose",
        detail = when {
            sensor != null -> "${sensor.ageMinutes} min ago"
            typed != null  -> "typed"
            else           -> "no reading"
        },
        detailPill = sensor?.old == true,
        value = sensor?.value ?: typed?.value ?: "--",
        unit = if (glucose == CalculatorGlucose.None) "tap to type" else stringResource(state.unit.label),
        struckValue = sensor?.old == true,
        valueColor = when {
            sensor?.old == true       -> homeColors.old
            range == GlucoseRange.LOW  -> homeColors.low
            range == GlucoseRange.HIGH -> homeColors.high
            else                       -> null
        },
        after = when (range) {
            GlucoseRange.LOW  -> HomeIcons.TriangleDown to "Low"
            GlucoseRange.HIGH -> HomeIcons.TriangleUp to "High"
            else              -> null
        },
        look = state.look(CalculatorEditor.GLUCOSE, typed != null),
        modifier = modifier,
        shape = shape,
        onClick = { callbacks.onOpen(CalculatorEditor.GLUCOSE) }
    )
}

/** What the part of [switch] is in a sum in which every part stands once: that of a temporary target is taken out of glucose. */
internal fun CalculatorState.part(switch: CalculatorSwitch): Double? {
    val units = switch(switch).units ?: return null
    return if (switch == CalculatorSwitch.GLUCOSE) units - (switch(CalculatorSwitch.TEMPORARY_TARGET).takeIf { it.isOn }?.units ?: 0.0) else units
}

@Composable
internal fun SwitchTile(state: CalculatorState, switch: CalculatorSwitch, callbacks: CalculatorCallbacks, modifier: Modifier, shape: RoundedCornerShape = MaterialTheme.shapes.large as RoundedCornerShape) {
    val its = state.switch(switch)
    val reason = (its.position as? SwitchPosition.Unavailable)?.reason
    val sensor = state.glucose as? CalculatorGlucose.Sensor
    val detail = when (switch) {
        CalculatorSwitch.TREND            -> sensor?.change?.let { "$it in 5 min" }
        CalculatorSwitch.CARBS_ON_BOARD   -> state.carbsOnBoard?.let { "%.0f g".format(it) }
        CalculatorSwitch.TEMPORARY_TARGET -> state.target.value.takeIf { reason == null }
        else                              -> null
    }
    val part = signedUnits(state.part(switch))
    CalcTile(
        name = if (switch == CalculatorSwitch.GLUCOSE) "To target ${state.usualTarget ?: "--"}" else switch.label,
        detail = detail,
        value = when {
            its.isOn                                   -> part.removeSuffix(" U")
            reason == null                             -> "Off"
            reason == SwitchReason.NO_TEMPORARY_TARGET -> "None"
            reason == SwitchReason.OLD_GLUCOSE         -> "Off"
            else                                       -> "--"
        },
        unit = when {
            its.isOn                                   -> "U"
            reason == null                             -> part
            reason == SwitchReason.NO_TEMPORARY_TARGET -> ""
            reason == SwitchReason.OLD_GLUCOSE         -> "too old"
            reason == SwitchReason.NO_PROFILE          -> "no profile"
            reason == SwitchReason.NO_GLUCOSE          -> "no glucose"
            else                                       -> "not known"
        },
        struckUnit = reason == null && !its.isOn,
        look = if (its.isOn || reason != null && reason != SwitchReason.OLD_GLUCOSE) TileLook.PLAIN else TileLook.OFF,
        valueColor = MaterialTheme.colorScheme.onSurfaceVariant.takeIf { !its.isOn },
        check = if (its.isOn) CheckMark.ON else if (reason == null || reason == SwitchReason.OLD_GLUCOSE) CheckMark.OFF else CheckMark.NONE,
        modifier = modifier,
        shape = shape,
        onClick = { callbacks.onSwitch(switch, !its.isOn) }
    )
}

@Composable
internal fun PercentageTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) {
    val change = if (state.percentage == 100 || state.subtotal == null) null else state.afterPercentage!! - state.subtotal
    CalcTile(
        name = "Percentage",
        detail = state.subtotal?.takeIf { change != null }?.let { "of ${units(it)}" },
        value = "${state.percentage}",
        unit = if (change == null) "%" else "%  ${signedUnits(change)}",
        look = state.look(CalculatorEditor.PERCENTAGE, state.percentage != state.usualPercentage),
        modifier = modifier,
        onClick = { callbacks.onOpen(CalculatorEditor.PERCENTAGE) }
    )
}

internal val CarbsType.words: String get() = name.lowercase().replaceFirstChar { it.uppercase() }

@Composable
internal fun MealTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) = CalcTile(
    name = "Meal type",
    detail = state.laterCarbs?.let { "${it.grams} g later" },
    value = state.meal.words,
    look = state.look(CalculatorEditor.MEAL, state.meal != CarbsType.BREAD),
    modifier = modifier,
    onClick = { callbacks.onOpen(CalculatorEditor.MEAL) }
)

@Composable
internal fun ProfileTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) = CalcTile(
    name = "Profile",
    detail = "not active".takeIf { state.profile != state.activeProfile },
    value = state.profile ?: "Choose one",
    look = if (state.profile == null) TileLook.REQUIRED else state.look(CalculatorEditor.PROFILE, state.profile != state.activeProfile),
    modifier = modifier,
    onClick = { callbacks.onOpen(CalculatorEditor.PROFILE) }
)

@Composable
internal fun NotesTile(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) = CalcTile(
    name = "Notes",
    value = state.notes.ifEmpty { "None" },
    look = state.look(CalculatorEditor.NOTES, state.notes.isNotEmpty()),
    modifier = modifier,
    onClick = { callbacks.onOpen(CalculatorEditor.NOTES) }
)
