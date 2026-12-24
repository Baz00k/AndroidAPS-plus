package app.aaps.plus.home.calculator

import app.aaps.core.data.configuration.Constants
import app.aaps.plus.home.calculator.CalculatorSwitch.CARBS_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.GLUCOSE
import app.aaps.plus.home.calculator.CalculatorSwitch.INSULIN_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.TEMPORARY_TARGET
import app.aaps.plus.home.calculator.CalculatorSwitch.TREND
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

class ShotCalculationTest {

    /** Section 2 of the research on the calculator's code, example 1. */
    @Test
    fun `a meal in mgdl`() {
        val input = CalculationInput(
            glucose = 180.0, targetLow = 90.0, targetHigh = 110.0, isf = 50.0, ic = 10.0, change = 5.0, carbs = 45, carbsOnBoard = 12.0,
            bolusIob = 1.2, basalIob = -0.3, percentage = 80, correction = 0.5
        )
        val result = calculate(input, CalculatorSwitch.entries.toSet(), mmol = false)
        assertThat(result.insulinFromBG).isWithin(EXACT).of(1.4)
        assertThat(result.insulinFromTrend).isWithin(EXACT).of(0.3)
        assertThat(result.insulinFromCarbs).isWithin(EXACT).of(4.5)
        assertThat(result.insulinFromCOB).isWithin(EXACT).of(1.2)
        assertThat(result.calculatedTotalInsulin).isWithin(EXACT).of(5.5)
    }

    /** Example 2 there. */
    @Test
    fun `missing carbs in mmol`() {
        val input = CalculationInput(
            glucose = mmol(4.2), targetLow = mmol(5.0), targetHigh = mmol(6.0), isf = mmol(2.5), ic = 8.0, carbs = 10, bolusIob = 2.0, basalIob = 0.5
        )
        val result = calculate(input, setOf(GLUCOSE, INSULIN_ON_BOARD), mmol = true)
        assertThat(result.insulinFromBG).isWithin(EXACT).of(-0.32)
        assertThat(result.calculatedTotalInsulin).isEqualTo(0.0)
        assertThat(result.carbsEquivalent).isWithin(EXACT).of(12.56)
    }

    /** Worked out by hand from the numbers each state shows. */
    @Test
    fun `the doses of the states`() {
        val doses = mapOf(
            "opened" to 0.50, "meal" to 6.50, "correction" to 2.25, "correction-typing" to 3.50, "prebolus" to 5.95, "low" to 0.0, "missing-carbs" to 0.0, "old" to 3.30,
            "no-glucose" to 1.80, "typed-glucose" to 2.70, "temp-target" to 4.35, "switched-off" to 4.80, "changed" to 3.65, "limited" to 10.0
        )
        for ((name, dose) in doses) for (mmol in listOf(false, true)) assertWithMessage("$name, mmol $mmol").that(state(name, mmol).dose).isWithin(EXACT).of(dose)
        assertThat(state("limited").total).isWithin(EXACT).of(11.85)
        assertThat(state("low").missingCarbs).isEqualTo(9)
        assertThat(state("missing-carbs").missingCarbs).isEqualTo(37)
        assertThat(state("temp-target").switch(TEMPORARY_TARGET).units).isWithin(EXACT).of(-0.6)
    }

    @Test
    fun `the parts a state shows give the sum it shows`() {
        for (name in calculatorStates.keys) for (mmol in listOf(false, true)) {
            val state = state(name, mmol)
            if (state.noResult != null) continue
            fun part(switch: CalculatorSwitch) = state.switch(switch).takeIf { it.isOn }?.units ?: 0.0
            val subtotal = part(GLUCOSE) + part(TREND) + part(CARBS_ON_BOARD) + state.carbsPart!!
            assertWithMessage(name).that(state.subtotal).isWithin(EXACT).of(subtotal)
            val sum = subtotal * state.percentage / 100 + part(INSULIN_ON_BOARD) + state.correction
            assertWithMessage(name).that(state.sum).isWithin(EXACT).of(sum)
            assertWithMessage(name).that(state.total).isWithin(state.pumpStep / 2 + EXACT).of(sum.coerceAtLeast(0.0))
        }
    }

    private fun state(name: String, mmol: Boolean = false) = calculatorStates.getValue(name)(mmol)

    private fun mmol(value: Double) = value / Constants.MGDL_TO_MMOLL

    private companion object {

        const val EXACT = 0.001
    }
}
