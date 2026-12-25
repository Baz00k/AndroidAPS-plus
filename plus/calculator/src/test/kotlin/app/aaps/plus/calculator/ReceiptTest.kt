package app.aaps.plus.calculator

import app.aaps.core.data.model.CarbsType
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.pump.defs.PumpDescription
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

/** ISF 50 mg/dL, IC 10 g, target 90 to 110, steps of 0.05 U, at most 10 U. */
internal class ReceiptTest : CalculatorTestBase() {

    private fun amount(part: ReceiptPart) = state.receipt!!.lines.firstOrNull { it.part == part }?.amount
    private fun units(part: ReceiptPart) = (amount(part) as ReceiptAmount.Counted).printed

    /** Down the column as a reader would add it. */
    private fun check(what: String) {
        val receipt = assertWithMessage(what).that(state.receipt).isNotNull().let { state.receipt!! }
        var sum = 0
        var parts = 0
        for (line in receipt.lines) {
            val value = (line.amount as? ReceiptAmount.Counted)?.printed ?: continue
            when {
                line.part == ReceiptPart.DOSE -> assertWithMessage("$what: dose").that(value).isEqualTo(sum.coerceAtLeast(0))
                line.part.isTotal             -> assertWithMessage("$what: ${line.part}").that(value).isEqualTo(sum)
                line.part == ReceiptPart.ROUNDING -> {
                    // Half a step, and half a hundredth for every printed figure.
                    assertWithMessage("$what: rounding hides nothing").that(abs(value).toDouble()).isAtMost(2.5 + parts * 0.5 + 0.5)
                    sum += value
                }
                line.part == ReceiptPart.LIMIT    -> {
                    assertWithMessage("$what: limit").that(value).isLessThan(0)
                    assertWithMessage("$what: limit").that(sum + value).isEqualTo(1000)
                    sum += value
                }
                else                          -> {
                    sum += value
                    parts++
                }
            }
        }
        assertWithMessage("$what: button").that(units(ReceiptPart.DOSE) / 100.0).isWithin(0.0051).of(state.dose!!)
        val drawn = mapOf(
            ReceiptPart.GLUCOSE to state.glucoseLine, ReceiptPart.TREND to state.trend, ReceiptPart.CARBS_ON_BOARD to state.carbsOnBoard,
            ReceiptPart.INSULIN_ON_BOARD to state.insulinOnBoard, ReceiptPart.TARGET to state.target?.line
        )
        for ((part, line) in drawn) when {
            line == null       -> assertWithMessage("$what: $part").that(amount(part)).isNull()
            line.units == null -> assertWithMessage("$what: $part").that(amount(part)).isEqualTo(ReceiptAmount.Unknown)
            !line.on           -> assertWithMessage("$what: $part").that(amount(part)).isEqualTo(ReceiptAmount.Off)
            else               -> assertWithMessage("$what: $part").that(units(part) / 100.0).isWithin(0.0051).of(line.units)
        }
    }

    @Test
    fun `the column adds up to the dose on the button in every state`() {
        var states = 0
        reading(187.0)
        trend(3.7)
        temporaryTarget(143.0)
        onBoard(bolus = 1.37, carbs = 13.0)
        open()
        val glucoses = listOf<() -> Unit>({ reading(187.0) }, { reading(61.0) }, { reading(187.0, ageMinutes = 20) })
        val switches = listOf<Map<CountSwitch, Boolean>>(
            emptyMap(), mapOf(CountSwitch.GLUCOSE to false), mapOf(CountSwitch.TARGET to false), mapOf(CountSwitch.INSULIN_ON_BOARD to false),
            mapOf(CountSwitch.TREND to false, CountSwitch.CARBS_ON_BOARD to false)
        )
        val iob = listOf(1.37, 9.83)
        for (glucose in glucoses) for (onBoard in iob) for (target in listOf(143.0, null)) {
            glucose()
            onBoard(bolus = onBoard, carbs = 13.0)
            temporaryTarget(target)
            pass(6_000)
            for (off in switches) {
                for ((which, on) in off) sut.onSwitch(which, on)
                for (carbs in listOf(0, 37, 98)) for (percentage in listOf(100, 80, 150)) for (correction in listOf("0", "+1.23", "${MINUS}2.5")) {
                    sut.onType(TypedField.CARBS, "$carbs")
                    sut.onPercentage(percentage)
                    sut.onType(TypedField.CORRECTION, correction)
                    pass(1)
                    check("glucose ${state.glucose}, on board $onBoard, target $target, $off, $carbs g, $percentage %, correction $correction")
                    states++
                }
                sut.onType(TypedField.DOSE, "3")
                for (carbs in listOf(0, 37)) for (percentage in listOf(100, 80)) {
                    sut.onType(TypedField.CARBS, "$carbs")
                    sut.onPercentage(percentage)
                    pass(1)
                    if (state.dose != null) check("total 3, glucose ${state.glucose}, on board $onBoard, target $target, $off, $carbs g, $percentage %")
                }
                sut.onBackToSuggested()
                for (which in off.keys.reversed()) sut.onSwitch(which, true)
            }
        }
        assertThat(states).isAtLeast(1500)
    }

    @Test
    fun `a cut, corrected and reduced pizza dose line by line`() {
        reading(210.0)
        onBoard(bolus = 1.0, carbs = 12.0)
        open()
        sut.onType(TypedField.CARBS, "100")
        sut.onMeal(CarbsType.PIZZA)
        sut.onPercentage(120)
        sut.onType(TypedField.CORRECTION, "+0.5")
        settle()

        // 80 g now, 2 U for glucose, 1.2 U for carbs on board: 11.2, and a fifth more, less 1 U on board.
        assertThat(state.receipt!!.lines.filter { it.amount is ReceiptAmount.Counted }.map { it.part to (it.amount as ReceiptAmount.Counted).printed }).containsExactly(
            ReceiptPart.CARBS to 800, ReceiptPart.GLUCOSE to 200, ReceiptPart.TREND to 0, ReceiptPart.CARBS_ON_BOARD to 120, ReceiptPart.SUBTOTAL to 1120, ReceiptPart.PERCENTAGE to 224,
            ReceiptPart.INSULIN_ON_BOARD to -100, ReceiptPart.ROUNDING to 1, ReceiptPart.SUGGESTED to 1245, ReceiptPart.CORRECTION to 50, ReceiptPart.LIMIT to -295, ReceiptPart.DOSE to 1000
        ).inOrder()
        assertThat(state.receipt!!.carbsLater).isEqualTo(CarbsLater(35, from = 60, to = 240))
    }

    @Test
    fun `below 0 says what is missing and gives nothing`() {
        onBoard(bolus = 3.0, carbs = 0.0)
        open()
        val last = state.receipt!!.lines.takeLast(2)
        assertThat(last.map { it.part }).containsExactly(ReceiptPart.BELOW_ZERO, ReceiptPart.DOSE).inOrder()
        assertThat(last.first()).isEqualTo(ReceiptLine(ReceiptPart.BELOW_ZERO, ReceiptAmount.Counted(-300), "30"))
        assertThat(units(ReceiptPart.DOSE)).isEqualTo(0)
    }

    @Test
    fun `target and ratios are those used`() {
        temporaryTarget(140.0)
        open()
        assertThat(state.receipt!!.target).isEqualTo("140")
        assertThat(state.receipt!!.targetIsTemporary).isTrue()
        assertThat(state.receipt!!.covers).isEqualTo("10")
        assertThat(state.receipt!!.lowers).isEqualTo("50")
        sut.onSwitch(CountSwitch.TARGET, false)
        settle()
        assertThat(state.receipt!!.target).isEqualTo("90\u2013110")
        assertThat(state.receipt!!.targetIsTemporary).isFalse()
    }

    @Test
    fun `in mmol per litre too`() {
        units(GlucoseUnit.MMOL)
        whenever(profile.units).thenReturn(GlucoseUnit.MMOL)
        reading(187.0)
        trend(-7.0)
        open()
        sut.onAddCarbs(37)
        settle()
        check("mmol/L")
        assertThat(state.receipt!!.lowers).isEqualTo("2.78")
        assertThat(state.receipt!!.target).isEqualTo("5.0\u20136.1")
        assertThat(state.receipt!!.lines.single { it.part == ReceiptPart.TREND }.detail).isEqualTo("${MINUS}0.4")
    }

    @Test
    fun `without a usable dose there is no sum`() {
        open()
        sut.onType(TypedField.CARBS, "101")
        settle()
        assertThat(state.receipt).isNull()
    }

    @Test
    fun `a total is what the correction makes of the suggested dose`() {
        onBoard(bolus = 1.974, carbs = 0.0)
        open()
        sut.onAddCarbs(60)
        sut.onType(TypedField.DOSE, "3")
        settle()
        assertThat(state.receipt!!.lines.dropWhile { it.part != ReceiptPart.INSULIN_ON_BOARD }.map { it.part to (it.amount as ReceiptAmount.Counted).printed }).containsExactly(
            ReceiptPart.INSULIN_ON_BOARD to -197, ReceiptPart.ROUNDING to 2, ReceiptPart.SUGGESTED to 405, ReceiptPart.CORRECTION to -105, ReceiptPart.DOSE to 300
        ).inOrder()
    }

    @Test
    fun `with a small step it adds up to the third decimal`() {
        testPumpPlugin.pumpDescription = PumpDescription().also { it.bolusStep = 0.025 }
        onBoard(bolus = 1.37, carbs = 13.0)
        open()
        sut.onAddCarbs(45)
        sut.onType(TypedField.CORRECTION, "+0.225")
        settle()
        val lines = state.receipt!!.lines.filter { it.amount is ReceiptAmount.Counted }.associate { it.part to (it.amount as ReceiptAmount.Counted).printed }
        assertThat(lines.filterKeys { !it.isTotal }.values.sum()).isEqualTo(lines[ReceiptPart.DOSE])
        assertThat(lines[ReceiptPart.DOSE]!! / 1000.0).isWithin(1e-9).of(state.dose!!)
        assertThat(lines[ReceiptPart.CORRECTION]).isEqualTo(225)
    }

    @Test
    fun `a line is rounded as on the screen`() {
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(40.0)
        reading(115.0)
        onBoard(bolus = 0.375, carbs = 0.0)
        open()
        // Exactly +0.125 and −0.375.
        assertThat(signedUnitsText(state.glucoseLine.units!!)).isEqualTo("+0.12")
        assertThat(units(ReceiptPart.GLUCOSE)).isEqualTo(12)
        assertThat(signedUnitsText(state.insulinOnBoard.units!!)).isEqualTo("${MINUS}0.38")
        assertThat(units(ReceiptPart.INSULIN_ON_BOARD)).isEqualTo(-38)
        check("halves")
    }
}
