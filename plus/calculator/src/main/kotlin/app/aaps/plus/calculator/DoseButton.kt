package app.aaps.plus.calculator

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.R as CoreUiR
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.steady

/** Says what will be given, or why nothing can be. While a dose is prepared it looks the same, but a tap does nothing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DoseButton(state: CalculatorState, onDose: () -> Unit, modifier: Modifier, height: Dp = 56.dp) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val record = state.recordOnly
    val word = when (val reason = state.noResult) {
        null                   -> null
        NoResult.NoProfile     -> stringResource(R.string.calculator_no_profile)
        is NoResult.OutOfReach -> reason.limit.text()
    }
    val spoken = word ?: spokenDose(state)
    val unitStyle = nameStyle.copy(fontWeight = FontWeight.Medium, fontSize = largeText(16, 0.5f))
    Button(
        onClick = {
            focus.clearFocus()
            onDose()
        },
        enabled = state.canGive,
        shape = MaterialTheme.shapes.large,
        border = if (record && state.canGive) BorderStroke(1.dp, scheme.outline) else null,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (record) scheme.surface else scheme.primary, contentColor = if (record) scheme.onSurface else scheme.onPrimary,
            disabledContainerColor = scheme.surfaceContainerHighest, disabledContentColor = scheme.onSurfaceVariant
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = height)
    ) {
        Box(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
            if (word != null) Text(word, style = unitStyle)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val recordOnly = stringResource(R.string.calculator_record_only)
                if (record && isBigText) Text(recordOnly, style = unitStyle)
                // What does not fit beside "Record only" stands under it.
                FlowRow(horizontalArrangement = Arrangement.Center) {
                    if (record && !isBigText) Text(recordOnly, style = unitStyle, maxLines = 1, softWrap = false, modifier = Modifier.padding(end = 8.dp).alignByBaseline())
                    FlowRow(Modifier.alignByBaseline(), Arrangement.Center) { Amounts(state) }
                }
            }
            if (state.preparing) CircularProgressIndicator(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp, trackColor = Color.Transparent)
        }
    }
}

@Composable
private fun RowScope.Amounts(state: CalculatorState) {
    val doseStyle = MaterialTheme.typography.headlineSmall.steady.copy(fontWeight = FontWeight.Medium, fontSize = largeText(24, 0.3f))
    val unitStyle = nameStyle.copy(fontWeight = FontWeight.Medium, fontSize = largeText(16, 0.5f))
    val insulin = stringResource(R.string.calculator_unit_insulin)
    val grams = stringResource(R.string.calculator_unit_carbs)
    val dose = state.dose ?: 0.0
    val amounts = buildList {
        if (dose > 0) add(unitsText(dose, state.decimals) to insulin)
        if (state.carbsNow > 0) add("${state.carbsNow}" to grams)
        if (isEmpty()) add(unitsText(0.0, state.decimals) to insulin)
    }
    amounts.forEachIndexed { index, (number, unit) ->
        if (index > 0) Text("·", style = doseStyle, modifier = Modifier.padding(horizontal = if (isBigText) 6.dp else 12.dp).alignByBaseline())
        val lit by animateColorAsState(if (state.highlighted && unit == insulin) LocalContentColor.current.copy(alpha = 0.25f) else Color.Transparent)
        Row(Modifier.alignByBaseline().drawBehind {
            val edge = 6.dp.toPx()
            drawRoundRect(lit, Offset(-edge, 0f), Size(size.width + 2 * edge, size.height), CornerRadius(size.height / 2))
        }) {
            Text(number, style = doseStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
            Text(" $unit", style = unitStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        }
    }
}

@Composable
internal fun spokenDose(state: CalculatorState): String {
    val dose = state.dose ?: 0.0
    val units = unitsText(dose, state.decimals)
    val text = when {
        state.recordOnly && dose > 0 && state.carbsNow > 0 -> pluralStringResource(R.plurals.calculator_a11y_record_both, state.carbsNow, units, state.carbsNow)
        state.recordOnly && dose > 0                    -> stringResource(R.string.calculator_a11y_record, units)
        dose > 0 && state.carbsNow > 0                     -> pluralStringResource(R.plurals.calculator_a11y_give_both, state.carbsNow, units, state.carbsNow)
        dose > 0                                        -> stringResource(R.string.calculator_a11y_give, units)
        state.carbsNow > 0                                 -> pluralStringResource(R.plurals.calculator_a11y_carbs, state.carbsNow, state.carbsNow)
        else                                            -> stringResource(R.string.calculator_a11y_nothing)
    }
    return if (state.preparing) "${stringResource(R.string.calculator_a11y_preparing)}, $text" else text
}

@Composable
internal fun Limit.text(): String = when (kind) {
    Limit.Kind.AT_MOST   -> stringResource(R.string.calculator_at_most, value, stringResource(unit.label))
    Limit.Kind.AT_LEAST  -> stringResource(R.string.calculator_at_least, value, stringResource(unit.label))
    Limit.Kind.NEAREST   -> stringResource(R.string.calculator_nearest, value, stringResource(unit.label))
    Limit.Kind.WHOLE     -> when (unit) {
        LimitUnit.GRAMS   -> stringResource(R.string.calculator_whole_grams)
        LimitUnit.MINUTES -> stringResource(R.string.calculator_whole_minutes)
        else              -> stringResource(R.string.calculator_whole, stringResource(unit.label))
    }

    Limit.Kind.DECIMALS  -> pluralStringResource(R.plurals.calculator_decimals, value.toInt(), value.toInt())
    Limit.Kind.NO_NUMBER -> stringResource(R.string.calculator_no_number)
    Limit.Kind.UNFINISHED -> stringResource(R.string.calculator_unfinished)
}

private val LimitUnit.label: Int
    get() = when (this) {
        LimitUnit.GRAMS   -> R.string.calculator_unit_carbs
        LimitUnit.INSULIN -> R.string.calculator_unit_insulin
        LimitUnit.MGDL    -> CoreUiR.string.mgdl
        LimitUnit.MINUTES -> R.string.calculator_unit_minutes
        LimitUnit.PERCENT -> R.string.calculator_unit_percent
        LimitUnit.MMOL    -> CoreUiR.string.mmol
    }
