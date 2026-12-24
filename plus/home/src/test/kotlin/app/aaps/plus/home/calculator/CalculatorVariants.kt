package app.aaps.plus.home.calculator

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.ComposeTestRule

/** The names are those of `--variants`. */
internal val calculatorVariants: Map<String, CalculatorVariant> = mapOf(
    "current" to CalculatorVariant(skips = setOf("preparing"), touch = { typeAsUser(it) }) { state, _ -> CurrentCalculator(state) },
    "chips" to CalculatorVariant { state, callbacks -> Chips(state, callbacks) },
    "chips-apart" to CalculatorVariant { state, callbacks -> androidx.compose.runtime.CompositionLocalProvider(LocalTrial provides "apart") { Chips(state, callbacks) } },
    "chips-low" to CalculatorVariant { state, callbacks -> androidx.compose.runtime.CompositionLocalProvider(LocalTrial provides "low") { Chips(state, callbacks) } },
    "merged" to CalculatorVariant { state, callbacks -> Merged(state, callbacks) },
    "merged-steps" to CalculatorVariant { state, callbacks -> androidx.compose.runtime.CompositionLocalProvider(LocalStepsWithoutGlucose provides true) { Merged(state, callbacks) } },
    "merged-receipt" to CalculatorVariant { state, callbacks -> Merged(state, callbacks, receipt = true) },
    "merged-percentage" to mergedOpen(CalculatorEditor.PERCENTAGE),
    "merged-meal" to mergedOpen(CalculatorEditor.MEAL),
    "merged-profile" to mergedOpen(CalculatorEditor.PROFILE),
    "merged-note" to mergedOpen(CalculatorEditor.NOTES)
)

private fun mergedOpen(editor: CalculatorEditor) = CalculatorVariant { state, callbacks -> Merged(state.copy(editor = editor), callbacks) }

/**
 * [draw] draws the whole screen under the system bars, with its own page color and insets. `WindowInsets.ime` has the height of the keyboard
 * that is drawn over it. [touch] taps or types after the first drawing, for what a state cannot say. [skips] are states it cannot show.
 */
internal class CalculatorVariant(
    val skips: Set<String> = emptySet(),
    val touch: ComposeTestRule.(CalculatorState) -> Unit = {},
    val draw: @Composable (state: CalculatorState, callbacks: CalculatorCallbacks) -> Unit
)
