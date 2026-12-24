package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.BreakfastDining
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LocalPizza
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.labelStyle

@Composable
internal fun StepperCalculator(state: CalculatorState, callbacks: CalculatorCallbacks) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.statusBarsPadding().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
        val scroll = rememberScrollState()
        val page = MaterialTheme.colorScheme.surface
        TopBar(callbacks)
        Column(
            Modifier.weight(1f).drawWithContent {
                drawContent()
                val fade = 16.dp.toPx()
                if (scroll.canScrollForward) drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.6f to page, startY = size.height - fade, endY = size.height), Offset(0f, size.height - fade))
            }.verticalScroll(scroll).padding(horizontal = HomeGrid.margin).padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Enter(state, callbacks)
            Counts(state, callbacks)
            Options(state, callbacks)
        }
        DoseButton(state, callbacks)
    }
}

@Composable
private fun TopBar(callbacks: CalculatorCallbacks) = Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") }
    Text("Calculator", style = leadStyle, modifier = Modifier.padding(start = 4.dp).weight(1f))
    IconButton({}) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = "Sum", tint = quiet) }
    IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = quiet) }
}

private fun CalculatorState.typed(field: TypedField): String? = typing?.takeIf { it.field == field }?.text

@Composable
private fun Enter(state: CalculatorState, callbacks: CalculatorCallbacks) = Group {
    val ink = MaterialTheme.colorScheme.onSurface
    Segment {
        Column(Modifier.padding(bottom = 8.dp)) {
            EnterRow("Carbs", Modifier.offset(y = 2.75.dp), onStep = { callbacks.onAddCarbs(it) }) {
                Field(figure("${state.carbs} g", unitSize = 14, ink = if (state.carbs == 0) quiet else ink), state.typed(TypedField.CARBS), "g", style = leadStyle) {}
            }
            Row(Modifier.align(Alignment.End).padding(end = 12.dp).width(200.dp), Arrangement.spacedBy(8.dp)) {
                for (grams in state.addButtons) AddButton(if (grams < 0) "−${-grams}" else "+$grams", Modifier.weight(1f)) { callbacks.onAddCarbs(grams) }
            }
        }
    }
    Segment {
        EnterRow("Correction", Modifier, onStep = {}) {
            val text = if (state.correction == 0.0) "0 U" else signedUnits(state.correction)
            Field(if (state.correction == 0.0) figure(text, ink = quiet) else figure(text, unitInk = filledUnit), state.typed(TypedField.CORRECTION), "U", changed = state.correction != 0.0) { callbacks.onOpen(CalculatorEditor.CORRECTION) }
        }
    }
    Segment {
        val minutes = state.carbTime
        EnterRow("Eat", Modifier, onStep = { callbacks.onCarbTime(minutes + 5 * it) }, extra = {
            if (minutes > 0) IconButton({ callbacks.onReminder(!state.reminder) }) {
                Icon(if (state.reminder) Icons.Filled.Notifications else Icons.Outlined.Notifications, contentDescription = "Reminder", tint = if (state.reminder) MaterialTheme.colorScheme.primary else quiet)
            }
        }) {
            Field(if (minutes == 0) figure("Now", unitSize = 16) else figure(if (minutes > 0) "in $minutes min" else "${-minutes} min ago", unitInk = filledUnit), null, "min", changed = minutes != 0) { callbacks.onOpen(CalculatorEditor.CARB_TIME) }
        }
    }
}

@Composable
private fun EnterRow(name: String, modifier: Modifier, onStep: (Int) -> Unit, canStep: Boolean = true, extra: @Composable () -> Unit = {}, field: @Composable () -> Unit) =
    Row(Modifier.height(ROW).padding(horizontal = HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = textStyle, modifier = modifier.weight(1f))
        extra()
        Stepper(name, canStep, onStep, field)
    }

@Composable
private fun Counts(state: CalculatorState, callbacks: CalculatorCallbacks) = Group {
    GlucoseRow(state, callbacks)
    CountRow(state, CalculatorSwitch.TREND, "Trend", callbacks)
    if (state.switch(CalculatorSwitch.TEMPORARY_TARGET).units != null) CountRow(state, CalculatorSwitch.TEMPORARY_TARGET, "Target ${state.target.value}", callbacks)
    CountRow(state, CalculatorSwitch.CARBS_ON_BOARD, "Carbs on board", callbacks)
    CountRow(state, CalculatorSwitch.INSULIN_ON_BOARD, "Insulin on board", callbacks)
}

@Composable
private fun CountRow(state: CalculatorState, which: CalculatorSwitch, name: String, callbacks: CalculatorCallbacks) = Segment { CountLine(state, which, name, callbacks) }

@Composable
private fun CountLine(state: CalculatorState, which: CalculatorSwitch, name: String, callbacks: CalculatorCallbacks, middle: @Composable () -> Unit = {}) {
    val switch = state.switch(which)
    val oldGlucose = switch.position == SwitchPosition.Unavailable(SwitchReason.OLD_GLUCOSE)
    val noGlucose = switch.position == SwitchPosition.Unavailable(SwitchReason.NO_GLUCOSE)
    Row(Modifier.height(ROW).padding(horizontal = HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = textStyle)
        Row(Modifier.weight(1f).padding(start = 8.dp, end = 12.dp), Arrangement.End, Alignment.CenterVertically) { middle() }
        val units = when {
            switch.isOn                               -> figure(signedUnits(switch.units))
            switch.position == SwitchPosition.Off || oldGlucose || noGlucose -> null
            else                                      -> AnnotatedString("--")
        }
        if (units != null) Text(units, style = textStyle, color = if (switch.isOn) MaterialTheme.colorScheme.onSurface else quiet, textAlign = TextAlign.End, modifier = Modifier.padding(end = 12.dp))
        OnOff(switch.isOn, enabled = switch.position !is SwitchPosition.Unavailable || oldGlucose) { callbacks.onSwitch(which, it) }
    }
}

@Composable
private fun GlucoseRow(state: CalculatorState, callbacks: CalculatorCallbacks) = Segment {
    val glucose = state.glucose
    val unit = stringResource(state.unit.label)
    val sensor = glucose as? CalculatorGlucose.Sensor
    val typed = state.typed(TypedField.GLUCOSE)
    val empty = glucose is CalculatorGlucose.None || sensor?.old == true
    val open = { callbacks.onOpen(CalculatorEditor.GLUCOSE) }
    if (empty) {
        CountLine(state, CalculatorSwitch.GLUCOSE, "Glucose", callbacks) {
            if (sensor != null) {
                Text(sensor.value, style = textStyle, color = homeColors.old, textDecoration = TextDecoration.LineThrough)
                Spacer(Modifier.width(8.dp))
                OldAge("${sensor.ageMinutes} min ago")
                Spacer(Modifier.weight(1f))
            }
        }
        Row(Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 8.dp)) {
            Stepper("Glucose", onStep = {}) { Field(figure(unit), typed, unit, onClick = open) }
        }
    } else {
        val value = sensor?.value ?: (glucose as CalculatorGlucose.Typed).value
        val range = sensor?.range ?: (glucose as CalculatorGlucose.Typed).range
        val ink = when (range) {
            GlucoseRange.LOW      -> homeColors.low
            GlucoseRange.HIGH     -> homeColors.high
            GlucoseRange.IN_RANGE -> MaterialTheme.colorScheme.onSurface
        }
        CountLine(state, CalculatorSwitch.GLUCOSE, "Glucose", callbacks) { Field(figure("$value $unit", ink = ink, unitInk = if (sensor == null) filledUnit else quiet), typed, unit, changed = glucose is CalculatorGlucose.Typed, onClick = open) }
    }
}

/** As beside an old glucose on home. */
@Composable
private fun OldAge(text: String) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Options(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
    @Composable fun Symbol(icon: ImageVector, changed: Boolean) = Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = if (changed) LocalContentColor.current else quiet)
    Row(Modifier, Arrangement.spacedBy(HomeGrid.gap)) {
        OptionTile(AnnotatedString("${state.percentage} %"), state.percentage != state.usualPercentage, Modifier.weight(1f), { callbacks.onOpen(CalculatorEditor.PERCENTAGE) }) {
            Symbol(Icons.Outlined.Tune, state.percentage != state.usualPercentage)
        }
        val (word, icon) = when (state.meal) {
            CarbsType.BREAD -> "Bread" to Icons.Outlined.BreakfastDining
            CarbsType.CAKE  -> "Cake" to Icons.Outlined.Cake
            CarbsType.PIZZA -> "Pizza" to Icons.Outlined.LocalPizza
        }
        OptionTile(AnnotatedString(word), state.meal != CarbsType.BREAD, Modifier.weight(1f), { callbacks.onOpen(CalculatorEditor.MEAL) }) { Symbol(icon, state.meal != CarbsType.BREAD) }
    }
    Row(Modifier, Arrangement.spacedBy(HomeGrid.gap)) {
        OptionTile(AnnotatedString(state.profile ?: "--"), state.profile != state.activeProfile, Modifier.weight(1f), { callbacks.onOpen(CalculatorEditor.PROFILE) }) { Symbol(Icons.Outlined.Person, state.profile != state.activeProfile) }
        OptionTile(AnnotatedString(state.notes.ifEmpty { "Note" }), state.notes.isNotEmpty(), Modifier.weight(1f), { callbacks.onOpen(CalculatorEditor.NOTES) }) { Symbol(Icons.Outlined.Edit, state.notes.isNotEmpty()) }
    }
}

@Composable
private fun DoseButton(state: CalculatorState, callbacks: CalculatorCallbacks) = Button(
    onClick = callbacks.onDose, enabled = state.canGive, shape = MaterialTheme.shapes.large,
    modifier = Modifier.padding(horizontal = HomeGrid.margin).padding(top = 16.dp, bottom = 8.dp).fillMaxWidth().height(56.dp)
) {
    val grams = state.laterCarbs?.let { "${state.carbsNow} + ${it.grams} g" } ?: "${state.carbsNow} g".takeIf { state.carbsNow > 0 }
    val dose = units(state.dose).takeIf { (state.dose ?: 0.0) > 0 }
    Text(listOfNotNull(dose, grams).joinToString("  ·  "), style = leadStyle.copy(fontWeight = FontWeight.Medium))
}
