package app.aaps.plus.home.calculator

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.ComposeTestRule
import app.aaps.plus.home.GlucoseUnitLabel

/** The names are those of `--variants`. */
internal val calculatorVariants: Map<String, CalculatorVariant> = mapOf(
    "current" to CalculatorVariant(skips = setOf("preparing"), touch = { typeAsUser(it) }) { state, _ -> CurrentCalculator(state) },
    "tiles" to CalculatorVariant { state, callbacks -> Tiles(state, callbacks) },
    "tiles-time" to tilesOpen(CalculatorEditor.CARB_TIME),
    "tiles-correction" to tilesOpen(CalculatorEditor.CORRECTION),
    "tiles-glucose" to tilesOpen(CalculatorEditor.GLUCOSE),
    "tiles-percentage" to tilesOpen(CalculatorEditor.PERCENTAGE),
    "tiles-meal" to tilesOpen(CalculatorEditor.MEAL),
    "tiles-profile" to tilesOpen(CalculatorEditor.PROFILE),
    "tiles-notes" to tilesOpen(CalculatorEditor.NOTES),
    "tiles-sum" to CalculatorVariant { state, callbacks -> Tiles(state, callbacks, sumOpen = true) },
    // 4.60 U suggested, 4.00 U chosen.
    "tiles-by-hand" to CalculatorVariant { state, callbacks -> Tiles(calculator(state.unit == GlucoseUnitLabel.MMOL, Entry(carbs = 41, correction = -0.6)), callbacks) }
)

private fun tilesOpen(editor: CalculatorEditor) = CalculatorVariant { state, callbacks -> Tiles(state.copy(editor = editor), callbacks) }

/**
 * [draw] draws the whole screen under the system bars, with its own page color and insets. `WindowInsets.ime` has the height of the keyboard
 * that is drawn over it. [touch] taps or types after the first drawing, for what a state cannot say. [skips] are states it cannot show.
 */
internal class CalculatorVariant(
    val skips: Set<String> = emptySet(),
    val touch: ComposeTestRule.(CalculatorState) -> Unit = {},
    val draw: @Composable (state: CalculatorState, callbacks: CalculatorCallbacks) -> Unit
)
