package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.ItemIcon
import app.aaps.plus.home.ItemRow
import app.aaps.plus.home.ItemText
import app.aaps.plus.home.SheetFrame
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetItem
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import kotlin.math.roundToInt

/** The four tiles open sheets. What stands in a field is typed where it is. */
@Composable
internal fun MergedEditor(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val close = { callbacks.onOpen(null) }
    when (state.editor) {
        CalculatorEditor.PERCENTAGE -> SheetFrame("Percentage", close) {
            Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
                Stepper(Value("${state.percentage}", "%"), Standing.SET, "Percentage, ${state.percentage} %", Modifier.fillMaxWidth(), style = figureStyle, canLess = state.percentage > 10, canMore = state.percentage < 200) { callbacks.onPercentage(state.percentage + 5 * it) }
                Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
                    for (percent in listOf(50, 80, 100, 120, 150)) HelpButton("$percent", Modifier.weight(1f), spoken = "$percent %") { callbacks.onPercentage(percent) }
                }
            }
        }
        CalculatorEditor.MEAL       -> SheetFrame("Meal type", close) {
            SheetGroup { for (meal in CarbsType.entries) Choice(meal.icon, meal.word, split(meal, state.carbs), meal == state.meal) { callbacks.onMeal(meal) } }
        }
        CalculatorEditor.PROFILE    -> SheetFrame("Profile", close) {
            SheetGroup { for (profile in state.profiles) Choice(Icons.Outlined.Person, profile, "Active".takeIf { profile == state.activeProfile }, profile == state.profile) { callbacks.onProfile(profile) } }
        }
        CalculatorEditor.NOTES      -> SheetFrame("Note", close) {
            OutlinedTextField(
                rememberTextFieldState(state.notes), Modifier.fillMaxWidth(), textStyle = nameStyle, shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest, focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest, unfocusedBorderColor = quietEdge)
            )
        }
        else                        -> Unit
    }
}

/** What becomes of the carbs, or of 100 g while none are entered. */
private fun split(meal: CarbsType, entered: Int): String? {
    val grams = if (entered > 0) entered else 100
    val later = meal.eCarbs(grams).takeIf { it > 0 } ?: return null
    val unit = if (entered > 0) "g" else "%"
    val from = meal.eCarbsDelayMinutes / 60
    return "${meal.carbsNow(grams)}\u00a0$unit now, $later\u00a0$unit in\u00a0$from\u00a0to\u00a0${from + meal.eCarbsDurationHours}\u00a0h"
}

@Composable
private fun Choice(icon: ImageVector, name: String, detail: String?, chosen: Boolean, onClick: () -> Unit) = SheetItem(onClick = onClick) {
    ItemRow {
        ItemIcon(icon)
        ItemText(name, detail, Modifier.weight(1f))
        RadioButton(chosen, onClick = null)
    }
}

private class ReceiptLine(val name: String, val detail: String = "", val units: String, val total: Boolean = false, val struck: String = "")

/** The column adds up as it is printed: what is lost by printing two decimals is in the line of the rounding. */
@Composable
internal fun Receipt(state: CalculatorState) = SheetFrame("Sum", {}) {
    val unit = stringResource(state.unit.label)
    SheetGroup {
        SheetItem { Lines(receiptLines(state, unit)) }
        SheetItem {
            Lines(buildList {
                add(ReceiptLine(if (state.target.source is TargetSource.Temporary) "Temporary target" else "Target", units = "${state.target.value ?: "--"} $unit"))
                add(ReceiptLine("1 U covers", units = "${state.ic ?: "--"} g"))
                add(ReceiptLine("1 U lowers", units = "${state.isf ?: "--"} $unit"))
                state.laterCarbs?.let { add(ReceiptLine("Carbs later", units = "${it.grams} g in ${it.delayMinutes / 60} to ${it.delayMinutes / 60 + it.hours} h")) }
            })
        }
    }
}

/** Sideways in two columns, read down and then on to the right, so that the dose is in sight. They part after a subtotal. */
@Composable
private fun Lines(lines: List<ReceiptLine>) {
    val parted = isSideways && !isBigText
    val first = if (!parted) lines.size else lines.indexOfFirst { it.total }.takeIf { it in 1 until lines.lastIndex }?.plus(1) ?: ((lines.size + 1) / 2)
    Row(Modifier.padding(vertical = if (parted) 4.dp else 8.dp)) {
        Column(Modifier.weight(1f)) { lines.take(first).forEach { Line(it) } }
        if (parted) Column(Modifier.weight(1f)) { lines.drop(first).forEach { Line(it) } }
    }
}

private fun receiptLines(state: CalculatorState, unit: String): List<ReceiptLine> = buildList {
    fun cents(value: Double) = (value * 100).roundToInt()
    var printed = 0
    fun part(name: String, detail: String, value: Double) {
        printed += cents(value)
        add(ReceiptLine(name, detail, signedUnits(value)))
    }
    fun counted(which: CalculatorSwitch, name: String, detail: String, struck: String = "", less: Double = 0.0) {
        val switch = state.switch(which)
        if (switch.isOn) part(name, detail, (switch.units ?: 0.0) - less) else add(ReceiptLine(name, detail, if (switch.position == SwitchPosition.Off || struck.isNotEmpty()) "Off" else "--", struck = struck))
    }
    part("Carbs", "${state.carbsNow} g", state.carbsPart ?: 0.0)
    val target = state.switch(CalculatorSwitch.TEMPORARY_TARGET).takeIf { it.isOn }?.units ?: 0.0
    when (val glucose = state.glucose) {
        is CalculatorGlucose.Sensor -> counted(CalculatorSwitch.GLUCOSE, "Glucose", (if (glucose.old) "" else "${glucose.value}\u00a0$unit · ") + "${glucose.ageMinutes}\u00a0min\u00a0ago", if (glucose.old) glucose.value else "", target)
        is CalculatorGlucose.Typed  -> counted(CalculatorSwitch.GLUCOSE, "Glucose", "${glucose.value} $unit", less = target)
        CalculatorGlucose.None      -> add(ReceiptLine("Glucose", units = "--"))
    }
    if (state.target.source is TargetSource.Temporary) counted(CalculatorSwitch.TEMPORARY_TARGET, "Target ${state.target.value}", "")
    counted(CalculatorSwitch.TREND, "Trend", (state.glucose as? CalculatorGlucose.Sensor)?.change?.let { "$it in 5 min" }.orEmpty())
    counted(CalculatorSwitch.CARBS_ON_BOARD, "Carbs on board", state.carbsOnBoard?.let { "${it.roundToInt()} g" }.orEmpty())
    if (state.percentage != 100) {
        val subtotal = printed
        add(ReceiptLine("Subtotal", units = units(subtotal / 100.0), total = true))
        part("${state.percentage} %", "", cents(state.afterPercentage ?: 0.0) / 100.0 - subtotal / 100.0)
    }
    counted(CalculatorSwitch.INSULIN_ON_BOARD, "Insulin on board", "")
    val suggested = state.suggested
    val corrected = state.correction != 0.0
    if (corrected && suggested == null) part("Correction", "", state.correction)
    val rounded = suggested ?: state.total?.takeIf { it > 0 }
    if (rounded != null) {
        val uncut = if (corrected) (((state.sum ?: 0.0) - state.correction) / state.pumpStep).roundToInt() * state.pumpStep else state.total ?: rounded
        if (cents(uncut) != printed) part("Rounding", "to ${state.pumpStep} U", uncut - printed / 100.0)
    }
    if (corrected && suggested != null) {
        add(ReceiptLine("Suggested", units = units(printed / 100.0), total = true))
        part("Correction", "", state.correction)
    }
    val dose = state.dose ?: 0.0
    if (state.limitedBy != null) part("Limit", "${state.maxBolus.toInt()} U", dose - printed / 100.0)
    if (printed < 0) add(ReceiptLine("Below 0", state.missingCarbs?.let { "$it g carbs" }.orEmpty(), units(printed / 100.0), total = true))
    add(ReceiptLine("Dose", units = units(dose), total = true))
}

@Composable
private fun Line(line: ReceiptLine) {
    val name = if (line.total) nameStyle.copy(fontWeight = FontWeight.Medium) else nameStyle
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = HomeGrid.tilePadding, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f)) {
            Text(line.name, style = name, modifier = Modifier.alignByBaseline())
            if (line.struck.isNotEmpty()) Text(line.struck, style = labelStyle.copy(textDecoration = TextDecoration.LineThrough), color = quietInk, modifier = Modifier.padding(start = 8.dp).alignByBaseline())
            if (line.detail.isNotEmpty()) Text(line.detail, style = labelStyle, color = quietInk, modifier = Modifier.padding(start = 8.dp).alignByBaseline())
        }
        val end = line.units.lastIndexOf(' ')
        if (line.units.endsWith(" U")) Row { ValueText(Value(line.units.take(end), "U"), if (line.total) Standing.SET else Standing.READ) }
        else Text(line.units, style = nameStyle, color = if (line.units == "Off" || line.units == "--") quietInk else Color.Unspecified, modifier = Modifier.clearAndSetSemantics { })
    }
}
