package app.aaps.plus.home.calculator

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeTestRule

/** The names are those of `--variants`. */
internal val calculatorVariants: Map<String, CalculatorVariant> = mapOf(
    "current" to CalculatorVariant(skips = setOf("preparing"), touch = { typeAsUser(it) }) { state, _ -> CurrentCalculator(state) },
    "stepper" to CalculatorVariant { state, callbacks -> StepperCalculator(state, callbacks) },
    "stepper-plain" to CalculatorVariant { state, callbacks -> CompositionLocalProvider(LocalFilledFields provides false) { StepperCalculator(state, callbacks) } }
)

/**
 * [draw] draws the whole screen under the system bars, with its own page color and insets. `WindowInsets.ime` has the height of the keyboard
 * that is drawn over it. [touch] taps or types after the first drawing, for what a state cannot say. [skips] are states it cannot show.
 */
internal class CalculatorVariant(
    val skips: Set<String> = emptySet(),
    val touch: ComposeTestRule.(CalculatorState) -> Unit = {},
    val draw: @Composable (state: CalculatorState, callbacks: CalculatorCallbacks) -> Unit
)
