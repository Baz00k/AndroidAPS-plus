package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.ItemRow
import app.aaps.plus.home.ItemText
import app.aaps.plus.home.SheetFrame
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetItem
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle

@Composable
private fun Step(icon: ImageVector, spoken: String, onClick: () -> Unit) = Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceBright, contentColor = MaterialTheme.colorScheme.primary) {
    Icon(icon, contentDescription = spoken, modifier = Modifier.padding(12.dp).size(24.dp))
}

@Composable
private fun Stepper(value: String, detail: String?, less: String, more: String, onLess: () -> Unit, onMore: () -> Unit, onType: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = HomeGrid.tilePadding, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Step(Icons.Filled.Remove, less, onLess)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // Tapped, it is typed.
            Surface(onClick = onType, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceBright, modifier = Modifier.fillMaxWidth()) {
                Text(value, style = figureStyle, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 10.dp))
            }
            if (detail != null) Text(detail, modifier = Modifier.padding(top = 4.dp), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Step(Icons.Filled.Add, more, onMore)
    }

@Composable
internal fun TimeEditor(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val clock = state.clock(state.carbTime)
    Stepper(
        value = timeWords(state.carbTime),
        detail = if (state.carbTime > 0) "Insulin now, eat at $clock" else if (state.carbTime < 0) "Eaten at $clock" else "Insulin and carbs now",
        less = "5 min earlier", more = "5 min later",
        onLess = { callbacks.onCarbTime(state.carbTime - 5) }, onMore = { callbacks.onCarbTime(state.carbTime + 5) }, onType = { callbacks.onOpen(CalculatorEditor.CARB_TIME) }
    )
    Spacer(Modifier.height(4.dp))
    Chips { for (minutes in listOf(0, 10, 15, 20, 30, 45)) Chip(if (minutes == 0) "Now" else "$minutes", minutes == state.carbTime) { callbacks.onCarbTime(minutes) } }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) {
        Text("Remind me to eat", style = nameStyle, modifier = Modifier.weight(1f))
        Switch(state.reminder, callbacks.onReminder)
    }
}

@Composable
internal fun MealEditor(state: CalculatorState, callbacks: CalculatorCallbacks) {
    for (type in CarbsType.entries) Surface(onClick = { callbacks.onMeal(type) }, color = Color.Transparent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = type == state.meal, onClick = { callbacks.onMeal(type) })
            Column(Modifier.weight(1f).padding(end = HomeGrid.tilePadding, top = 5.dp, bottom = 5.dp)) {
                Text(type.example, style = nameStyle)
                Detail(if (type == CarbsType.BREAD) "All carbs now" else (state.carbTime + type.eCarbsDelayMinutes).let { start -> "${type.carbsNow(state.carbs)} g now, ${type.eCarbs(state.carbs)} g from ${state.clock(start)} to ${state.clock(start + type.eCarbsDurationHours * 60)}" })
            }
        }
    }
}

@Composable
internal fun PercentageEditor(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val seen = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { seen.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(seen)) {
    Stepper("${state.percentage} %", null, "5 % less", "5 % more", { callbacks.onPercentage(state.percentage - 5) }, { callbacks.onPercentage(state.percentage + 5) }, { callbacks.onOpen(CalculatorEditor.PERCENTAGE) })
    Chips { for (percent in listOf(50, 70, 80, 90, 100, 120)) Chip("$percent", percent == state.percentage) { callbacks.onPercentage(percent) } }
    Spacer(Modifier.height(8.dp))
    }
}

/** What stands in place of the carbs while something else is typed. */
@Composable
internal fun OpenEntry(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val typing = state.typing ?: return
    val scheme = MaterialTheme.colorScheme
    val glucoseUnit = stringResource(state.unit.label)
    @Composable
    fun Field(name: String, unit: String, note: String, strong: String? = null) = Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 10.dp)) {
        Text(name, style = nameStyle, modifier = Modifier.padding(bottom = 4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberField(typing.text.replace('-', '−'), unit, typing = true, error = typing.error != null, onClick = {}, modifier = Modifier.weight(1f))
            Column(Modifier.weight(1f)) {
                Text(note, style = labelStyle, color = scheme.onSurfaceVariant)
                if (strong != null) Text(strong, style = labelStyle.copy(fontWeight = FontWeight.Medium))
            }
        }
    }
    Paper {
        when (typing.field) {
            TypedField.CORRECTION -> {
                Field("Correction by hand", "U", "Suggested ${units(state.suggested)}")
                Chips { for (change in listOf(-1.0, -0.5, 0.5, 1.0)) Chip("${signedPlain(change)} U") { callbacks.onCorrection(signedPlain(state.correction + change)) } }
                Spacer(Modifier.height(6.dp))
            }
            TypedField.DOSE       -> Field("Dose", "U", "Suggested ${units(state.suggested)}", "Correction ${signedUnits(state.correction)}")
            TypedField.GLUCOSE    -> {
                val sensor = state.glucose as? CalculatorGlucose.Sensor
                Field("Glucose", glucoseUnit, if (sensor == null) "Typed by you" else "Sensor: ${sensor.value}")
                Row(Modifier.padding(horizontal = HomeGrid.tilePadding).padding(bottom = 6.dp)) { Chip("Use the sensor again") { callbacks.onGlucose("") } }
            }
            else                  -> Unit
        }
    }
}

@Composable
internal fun EditorSheet(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val close = { callbacks.onOpen(null) }
    when (state.editor) {
        CalculatorEditor.PROFILE -> SheetFrame("Profile for this dose", close) {
            SheetGroup {
                for (profile in state.profiles) SheetItem(onClick = { callbacks.onProfile(profile) }) {
                    ItemRow {
                        ItemText(profile, if (profile == state.activeProfile) "Active now" else null, Modifier.weight(1f))
                        RadioButton(selected = profile == state.profile, onClick = null)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("${state.profile ?: "No profile"}: 1 U for ${state.ic ?: "--"} g carbs, 1 U lowers glucose by ${state.isf ?: "--"} ${stringResource(state.unit.label)}.\nYour choice is for this dose only. The active profile stays.", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
        }
        CalculatorEditor.NOTES   -> SheetFrame("Notes", close) {
            OutlinedTextField(state.notes, callbacks.onNotes, textStyle = nameStyle, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
            Button(onClick = close, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 56.dp), shape = MaterialTheme.shapes.large) { Text("Done", style = MaterialTheme.typography.titleMedium) }
        }
        else                     -> Unit
    }
}
