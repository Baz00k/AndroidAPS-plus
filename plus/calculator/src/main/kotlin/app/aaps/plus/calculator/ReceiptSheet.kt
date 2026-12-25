package app.aaps.plus.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetItem
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import androidx.compose.ui.semantics.isTraversalGroup
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import kotlin.math.pow

@Composable
internal fun ReceiptSheet(state: CalculatorState, receipt: Receipt, close: () -> Unit) = CalculatorSheet(stringResource(R.string.calculator_sum), close) {
    val glucoseUnit = stringResource(state.unit.label)
    val grams = stringResource(R.string.calculator_unit_carbs)
    val sum: @Composable (List<ReceiptLine>) -> Unit = { lines ->
        SheetItem { Column(Modifier.padding(vertical = 8.dp)) { for (line in lines) SumLine(line, state.decimals, state.glucose, glucoseUnit) } }
    }
    val facts: @Composable () -> Unit = {
        SheetItem {
            Column(Modifier.padding(vertical = 8.dp)) {
                FactLine(stringResource(if (receipt.targetIsTemporary) R.string.calculator_sum_temporary_target else R.string.calculator_sum_target), "${receipt.target} $glucoseUnit")
                FactLine(stringResource(R.string.calculator_sum_covers), "${receipt.covers} $grams")
                FactLine(stringResource(R.string.calculator_sum_lowers), "${receipt.lowers} $glucoseUnit")
                receipt.carbsLater?.let { FactLine(stringResource(R.string.calculator_sum_later), "${it.grams} $grams ${it.span()}") }
            }
        }
    }
    if (isSideways && !isBigText) Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        val (first, second) = receipt.lines.partition { it.part <= ReceiptPart.SUBTOTAL }
        Column(Modifier.weight(1f).semantics { isTraversalGroup = true }) { SheetGroup { sum(first) } }
        Column(Modifier.weight(1f).semantics { isTraversalGroup = true }) {
            SheetGroup {
                sum(second)
                facts()
            }
        }
    } else SheetGroup {
        sum(receipt.lines)
        facts()
    }
}

@Composable
private fun SumLine(line: ReceiptLine, decimals: Int, glucose: CalculatorGlucose, glucoseUnit: String) {
    val old = (glucose as? CalculatorGlucose.Old)?.takeIf { line.part == ReceiptPart.GLUCOSE }
    val ink = if (line.part.isTotal) nameStyle.copy(fontWeight = FontWeight.Medium) else nameStyle
    Line(name = {
        Text(line.part.name(line.detail), style = ink, modifier = Modifier.alignByBaseline())
        if (old != null) Text(old.value, style = labelStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.alignByBaseline())
        val detail = if (line.part == ReceiptPart.GLUCOSE) glucose.detail(glucoseUnit) else line.part.detail(line.detail, glucoseUnit)
        if (detail.isNotEmpty()) Text(detail, style = labelStyle, color = quietInk, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
    }) {
        when (val amount = line.amount) {
            is ReceiptAmount.Counted -> {
                val units = amount.printed / 10.0.pow(decimals)
                Text(if (line.part.isTotal && units >= 0) unitsText(units, decimals) else signedUnitsText(units, decimals), style = ink, modifier = Modifier.alignByBaseline())
                Text(" " + stringResource(R.string.calculator_unit_insulin), style = labelStyle.copy(fontWeight = ink.fontWeight), color = if (line.part.isTotal) MaterialTheme.colorScheme.onSurface else quietInk, modifier = Modifier.alignByBaseline())
            }

            ReceiptAmount.Off        -> Text(stringResource(R.string.calculator_sum_off), style = nameStyle, color = quietInk, modifier = Modifier.alignByBaseline())
            ReceiptAmount.Unknown    -> Text(stringResource(if (old != null) R.string.calculator_sum_off else R.string.calculator_unknown), style = nameStyle, color = quietInk, modifier = Modifier.alignByBaseline())
        }
    }
}

@Composable
private fun FactLine(name: String, value: String) = Line({ Text(name, style = nameStyle, modifier = Modifier.alignByBaseline()) }) { Text(value, style = nameStyle, modifier = Modifier.alignByBaseline()) }

@Composable
private fun Line(name: @Composable RowScope.() -> Unit, value: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.heightIn(min = 36.dp).padding(horizontal = HomeGrid.tilePadding, vertical = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically
) {
    Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), content = name)
    Row(content = value)
}

@Composable
private fun ReceiptPart.name(detail: String): String = when (this) {
    ReceiptPart.CARBS             -> stringResource(R.string.calculator_carbs)
    ReceiptPart.GLUCOSE           -> stringResource(R.string.calculator_glucose)
    ReceiptPart.TARGET            -> stringResource(R.string.calculator_target, detail)
    ReceiptPart.TREND             -> stringResource(R.string.calculator_trend)
    ReceiptPart.CARBS_ON_BOARD    -> stringResource(R.string.calculator_carbs_on_board)
    ReceiptPart.SUBTOTAL          -> stringResource(R.string.calculator_sum_subtotal)
    ReceiptPart.PERCENTAGE        -> "$detail\u00a0${stringResource(R.string.calculator_unit_percent)}"
    ReceiptPart.INSULIN_ON_BOARD  -> stringResource(R.string.calculator_insulin_on_board)
    ReceiptPart.CORRECTION        -> stringResource(R.string.calculator_correction)
    ReceiptPart.ROUNDING          -> stringResource(R.string.calculator_sum_rounding)
    ReceiptPart.SUGGESTED         -> stringResource(R.string.calculator_sum_suggested)
    ReceiptPart.LIMIT             -> stringResource(R.string.calculator_sum_limit)
    ReceiptPart.BELOW_ZERO        -> stringResource(R.string.calculator_sum_below_zero)
    ReceiptPart.DOSE              -> stringResource(R.string.calculator_sum_dose)
}

@Composable
private fun ReceiptPart.detail(detail: String, glucoseUnit: String): String = when (this) {
    ReceiptPart.CARBS, ReceiptPart.CARBS_ON_BOARD -> if (detail.isEmpty()) "" else "$detail\u00a0${stringResource(R.string.calculator_unit_carbs)}"
    ReceiptPart.TREND                             -> if (detail.isEmpty()) "" else stringResource(R.string.calculator_sum_trend, detail, glucoseUnit)
    ReceiptPart.ROUNDING                          -> stringResource(R.string.calculator_sum_to, detail)
    ReceiptPart.LIMIT                             -> "$detail\u00a0${stringResource(R.string.calculator_unit_insulin)}"
    ReceiptPart.BELOW_ZERO                        -> if (detail.isEmpty()) "" else stringResource(R.string.calculator_sum_missing, detail)
    else                                          -> ""
}

@Composable
private fun CalculatorGlucose.detail(unit: String): String = when (this) {
    CalculatorGlucose.None       -> ""
    is CalculatorGlucose.Current -> "$value\u00a0$unit · " + stringResource(R.string.calculator_minutes_ago, ageMinutes).replace(' ', '\u00a0')
    is CalculatorGlucose.Old     -> ageText(ageMinutes)
    is CalculatorGlucose.Typed   -> "$value\u00a0$unit"
}
