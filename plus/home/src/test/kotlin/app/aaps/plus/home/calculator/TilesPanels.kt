package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.SheetFrame
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetItem
import app.aaps.plus.home.ItemRow
import app.aaps.plus.home.ItemText
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import kotlin.math.floor

@Composable
internal fun ColumnScope.EditorPanel(state: CalculatorState, editor: CalculatorEditor, callbacks: CalculatorCallbacks) = when (editor) {
    CalculatorEditor.CORRECTION -> CorrectionPanel(state, callbacks)
    CalculatorEditor.CARB_TIME  -> CarbTimePanel(state, callbacks)
    CalculatorEditor.MEAL       -> MealPanel(state, callbacks)
    CalculatorEditor.GLUCOSE    -> GlucosePanel(state, callbacks)
    CalculatorEditor.PERCENTAGE -> PercentagePanel(state, callbacks)
    CalculatorEditor.PROFILE    -> ProfilePanel(state, callbacks)
    CalculatorEditor.NOTES      -> NotesPanel(state)
}

/** The dose without the correction by hand. */
internal val CalculatorState.suggested: Double?
    get() = sum?.let { floor((it - correction).coerceAtLeast(0.0) / pumpStep + 0.5) * pumpStep }

@Composable
private fun Hint(text: String) = Text(text, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ColumnScope.CorrectionPanel(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val typing = state.typing?.takeIf { it.field == TypedField.CORRECTION }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(HomeGrid.gap)) {
        NumberField("Add or take", typing?.text?.replace('-', '−') ?: if (state.correction == 0.0) "0" else signedUnits(state.correction).removeSuffix(" U"), "U", typing != null, Modifier.weight(1f))
        NumberField("Or set the dose", units(state.total).removeSuffix(" U"), "U", false, Modifier.weight(1f))
    }
    Choices(listOf("−0.5 U", "−0.05 U", "+0.05 U", "+0.5 U"), null) { callbacks.onCorrection("") }
    if (state.correction == 0.0) Hint("Suggested ${units(state.suggested)}, nothing changed")
    else PanelButton("Back to the suggested ${units(state.suggested)}", Modifier.fillMaxWidth()) { callbacks.onCorrection("0") }
}

@Composable
private fun ColumnScope.CarbTimePanel(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val times = listOf(0, 10, 15, 20, 30)
    Choices(times.map { if (it == 0) "Now" else "$it min" }, times.indexOf(state.carbTime)) { callbacks.onCarbTime(times[it]) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        PanelButton("5 min earlier", Modifier.weight(1f)) { callbacks.onCarbTime(state.carbTime - 5) }
        PanelButton("5 min later", Modifier.weight(1f)) { callbacks.onCarbTime(state.carbTime + 5) }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Remind me to eat", style = nameStyle, modifier = Modifier.weight(1f))
        Switch(state.reminder, { callbacks.onReminder(it) })
    }
    Hint("The insulin is given now, whatever you choose here.")
}

@Composable
private fun ColumnScope.PercentagePanel(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val shares = listOf(50, 70, 80, 90, 100, 120)
    Choices(shares.map { "$it %" }, shares.indexOf(state.percentage)) { callbacks.onPercentage(shares[it]) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        NumberField("10 to 200", "${state.percentage}", "%", state.typing?.field == TypedField.PERCENTAGE, Modifier.weight(2f))
        PanelButton("− 5 %", Modifier.weight(1f)) { callbacks.onPercentage(state.percentage - 5) }
        PanelButton("+ 5 %", Modifier.weight(1f)) { callbacks.onPercentage(state.percentage + 5) }
    }
    Hint("Of everything but insulin on board and the correction by hand.")
}

@Composable
private fun ChoiceRow(name: String, detail: String?, chosen: Boolean, onClick: () -> Unit) = Surface(
    onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface
) {
    Row(Modifier.heightIn(min = 52.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(chosen, onClick)
        if (isBigText) ItemText(name, detail) else {
            Text(name, style = nameStyle, modifier = Modifier.weight(1f))
            if (detail != null) Text(detail, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ColumnScope.MealPanel(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (meal in CarbsType.entries) {
        val grams = state.carbs
        val later = meal.eCarbs(grams)
        ChoiceRow(meal.words, if (later == 0) "all carbs now" else "${meal.carbsNow(grams)} g now, $later g over ${meal.eCarbsDurationHours} h", meal == state.meal) { callbacks.onMeal(meal) }
    }
}

@Composable
private fun ColumnScope.ProfilePanel(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for (profile in state.profiles) ChoiceRow(profile, "active".takeIf { profile == state.activeProfile }, profile == state.profile) { callbacks.onProfile(profile) }
}

@Composable
internal fun ColumnScope.GlucosePanel(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val sensor = state.glucose as? CalculatorGlucose.Sensor
    val typed = state.typing?.takeIf { it.field == TypedField.GLUCOSE }
    NumberField("Type a value", typed?.text ?: (state.glucose as? CalculatorGlucose.Typed)?.value ?: sensor?.takeUnless { it.old }?.value ?: "--", stringResource(state.unit.label), typed != null, Modifier.fillMaxWidth())
    if (state.glucose is CalculatorGlucose.Typed) PanelButton("Use the sensor again", Modifier.fillMaxWidth()) { callbacks.onGlucose("") }
    Hint(if (sensor != null && !sensor.old) "Follows the sensor until you type." else "A typed value is used without a trend.")
}

@Composable
private fun NotesPanel(state: CalculatorState) = Surface(
    Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surface, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
) { Box(Modifier.heightIn(min = 64.dp).padding(12.dp)) { Text(state.notes.ifEmpty { "Write a note" }, style = nameStyle, color = if (state.notes.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface) } }

/** All parts under each other, for who wants to check them. */
@Composable
internal fun SumSheet(state: CalculatorState) = SheetFrame("The sum", onDismiss = {}) {
    val unit = stringResource(state.unit.label)
    val sensor = state.glucose as? CalculatorGlucose.Sensor
    val value = sensor?.value ?: (state.glucose as? CalculatorGlucose.Typed)?.value
    @Composable fun Line(name: String, detail: String?, units: String, strong: Boolean = false) = SheetItem {
        ItemRow(minHeight = 48.dp) {
            if (isBigText || detail == null) ItemText(name, detail, Modifier.weight(1f))
            else Row(Modifier.weight(1f)) {
                Text(name, style = nameStyle, modifier = Modifier.alignByBaseline())
                Text("  $detail", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.alignByBaseline())
            }
            Text(units, style = if (strong) figureStyle.copy(fontWeight = FontWeight.Medium) else nameStyle)
        }
    }

    @Composable fun Part(switch: CalculatorSwitch, detail: String?) {
        val its = state.switch(switch)
        if ((its.position as? SwitchPosition.Unavailable)?.reason == SwitchReason.NO_TEMPORARY_TARGET) return
        Line(switch.label, detail, if (its.isOn) signedUnits(state.part(switch)) else if (its.units == null) "--" else "Off")
    }
    Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        SheetGroup {
            Line("Carbs", "${state.carbsNow} g · ${state.ic ?: "--"} g per U", signedUnits(state.carbsPart))
            Part(CalculatorSwitch.GLUCOSE, "${value ?: "--"} · ${state.isf ?: "--"} per U")
            Part(CalculatorSwitch.TEMPORARY_TARGET, state.target.value)
            Part(CalculatorSwitch.TREND, sensor?.change?.let { "$it in 5 min" })
            Part(CalculatorSwitch.CARBS_ON_BOARD, state.carbsOnBoard?.let { "%.0f g".format(it) })
            if (state.percentage != 100) Line("${state.percentage} %", "of ${units(state.subtotal)}", units(state.afterPercentage))
            Part(CalculatorSwitch.INSULIN_ON_BOARD, null)
            if (state.correction != 0.0) Line("Correction by hand", null, signedUnits(state.correction))
        }
        SheetGroup {
            Line("Together", null, units(state.sum))
            Line("Dose", if (state.limitedBy != null) "cut to your limit" else "in steps of ${state.pumpStep} U", units(state.dose), strong = true)
        }
    }
}
