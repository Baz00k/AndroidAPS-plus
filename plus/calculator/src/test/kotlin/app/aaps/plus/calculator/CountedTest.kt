package app.aaps.plus.calculator

import app.aaps.core.data.model.CarbsType
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.keys.IntKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.plus.home.GlucoseRange
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

/** What counts, what is shown of it, and what is sent. ISF 50 mg/dL, IC 10 g, target 90 to 110, at most 10 U and 100 g. */
internal class CountedTest : CalculatorTestBase() {

    /** What a tap sends now. The dose must be more than 0. */
    private fun sent(): MasterActionExecutor.WizardInputs {
        tap()
        settle()
        answer { confirmations.last().onCancel!!() }
        settle()
        return executor.asked.last()
    }

    @Test
    fun `sends what upstream's own screen would send`() {
        temporaryTarget(100.0)
        reading(210.0)
        onBoard(bolus = 1.0, carbs = 12.0)
        open(mapOf("carbs" to "40", "notes" to "Soup"))
        sut.onType(TypedField.CORRECTION, "+0.5")
        sut.onSwitch(CountSwitch.TREND, false)
        upstream.updateDirectCorrection(0.5)
        upstream.updatePercentage(80)
        settle()

        val sent = sent()
        upstream.deliverManualWizard()
        pass(0)
        assertThat(executor.asked.last()).isEqualTo(sent)

        upstream.updateCarbTime(20)
        upstream.updateCarbsType(CarbsType.PIZZA)
        upstream.selectProfile(1)
        settle()
        val changed = sent()
        upstream.deliverManualWizard()
        pass(0)
        assertThat(executor.asked.last()).isEqualTo(changed)
        assertThat(executor.asked.last().eCarbsGrams).isEqualTo(14)
        assertThat(executor.asked.last().profileName).isNotNull()
    }

    @Test
    fun `the lines add up to the dose`() {
        temporaryTarget(140.0)
        reading(200.0)
        trend(5.0)
        onBoard(bolus = 1.2, carbs = 12.0)
        open()
        sut.onAddCarbs(45)
        settle()

        // Against the usual target (200 - 110) / 50, and 30 mg/dL less with the temporary one. Trend 3 x 5 / 50, 12 g and 45 g by 10.
        assertThat(state.glucoseLine.units!!).isWithin(0.001).of(1.8)
        assertThat(state.target!!.line.units!!).isWithin(0.001).of(-0.6)
        assertThat(state.trend.units!!).isWithin(0.001).of(0.3)
        assertThat(state.carbsOnBoard.units!!).isWithin(0.001).of(1.2)
        assertThat(state.insulinOnBoard.units!!).isWithin(0.001).of(-1.2)
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
    }

    @Test
    fun `a reading stops counting when it turns 9 minutes old on the open screen, and a new one counts again`() {
        temporaryTarget(100.0)
        reading(200.0, ageMinutes = 0)
        open()
        assertThat(state.dose!!).isWithin(0.001).of(2.0)

        laterBy(minutes = 8)
        pass(6_000)
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Current("200", 8, GlucoseRange.HIGH))
        assertThat(state.dose!!).isWithin(0.001).of(2.0)

        laterBy(minutes = 1)
        pass(6_000)
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Old("200", 9))
        assertThat(state.glucoseLine.available).isFalse()
        assertThat(state.dose!!).isEqualTo(0.0)

        reading(200.0)
        pass(6_000)
        assertThat(state.glucoseLine.on).isTrue()
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
        assertThat(sent().useTt).isTrue()
    }

    @Test
    fun `a reading the clock was set back behind does not count, nor does its trend`() {
        trend(10.0)
        reading(210.0, ageMinutes = -5)
        open()
        assertThat(state.glucose).isInstanceOf(CalculatorGlucose.Current::class.java)

        laterBy(minutes = -1)
        pass(6_000)
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Old("210", ageMinutes = null))
        assertThat(state.glucoseLine).isEqualTo(CountedLine.Unknown)
        assertThat(state.trend).isEqualTo(CountedLine.Unknown)
        assertThat(state.dose!!).isEqualTo(0.0)
        sut.onAddCarbs(60)
        settle()
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
        tap()
        assertThat(executor.asked.single().useBg).isFalse()
        assertThat(executor.asked.single().useTrend).isFalse()

        reading(110.0)
        pass(6_000)
        assertThat(state.trend.on).isTrue()
    }

    @Test
    fun `a reading that turned old since the last look is not sent`() {
        reading(200.0, ageMinutes = 8)
        open()
        sut.onAddCarbs(20)
        settle()

        laterBy(minutes = 1)
        tap()
        assertThat(executor.asked).isEmpty()
        settle()
        tap()

        assertThat(executor.asked.single().useBg).isFalse()
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
    }

    @Test
    fun `a typed glucose counts instead of an old one, also when it is the same number, and a new reading does not replace it`() {
        reading(210.0, ageMinutes = 8)
        open()
        laterBy(minutes = 5)
        pass(6_000)

        sut.onType(TypedField.GLUCOSE, "210")
        sut.onLeave(TypedField.GLUCOSE)
        settle()
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Typed("210", GlucoseRange.HIGH, hasCurrentReading = false))
        assertThat(state.glucoseLine).isEqualTo(CountedLine(units = 2.0, on = true))

        reading(90.0)
        rxBus.send(EventAutosensCalculationFinished(false))
        settle()
        tap()
        assertThat(executor.asked.single().bg).isEqualTo(210.0)
        assertThat(executor.asked.single().useBg).isTrue()
    }

    @Test
    fun `a cleared glucose follows the readings again`() {
        open()
        sut.onType(TypedField.GLUCOSE, "210")
        settle()
        sut.onType(TypedField.GLUCOSE, "")
        sut.onLeave(TypedField.GLUCOSE)
        reading(160.0)
        settle()
        pass(6_000)

        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Current("160", 1, GlucoseRange.IN_RANGE))
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
        assertThat(sent().bg).isEqualTo(160.0)
    }

    @Test
    fun `glucose off and on gives the temporary target back`() {
        temporaryTarget(140.0)
        reading(200.0)
        open()
        val before = state.dose!!
        sut.onSwitch(CountSwitch.GLUCOSE, false)
        settle()
        assertThat(state.target!!.line.on).isFalse()
        assertThat(state.dose).isEqualTo(0.0)

        sut.onSwitch(CountSwitch.GLUCOSE, true)
        settle()
        assertThat(state.target!!.line.on).isTrue()
        assertThat(state.dose!!).isEqualTo(before)
    }

    @Test
    fun `a target the user switched off stays off`() {
        temporaryTarget(140.0)
        reading(200.0)
        open()
        sut.onSwitch(CountSwitch.TARGET, false)
        sut.onSwitch(CountSwitch.GLUCOSE, false)
        sut.onSwitch(CountSwitch.GLUCOSE, true)
        settle()

        assertThat(state.target!!.line.on).isFalse()
        assertThat(state.dose!!).isWithin(0.001).of(1.8)
    }

    @Test
    fun `insulin off is said, keeps its units, and on gives carbs on board back`() {
        onBoard(bolus = 2.0, carbs = 20.0)
        open()
        sut.onAddCarbs(30)
        settle()
        assertThat(state.dose!!).isWithin(0.001).of(3.0)

        sut.onSwitch(CountSwitch.INSULIN_ON_BOARD, false)
        settle()
        assertThat(state.notices).containsExactly(Notice.InsulinNotCounted)
        assertThat(state.insulinOnBoard).isEqualTo(CountedLine(units = -2.0, on = false))
        assertThat(state.carbsOnBoard).isEqualTo(CountedLine(units = 2.0, on = false))

        sut.onSwitch(CountSwitch.INSULIN_ON_BOARD, true)
        settle()
        assertThat(state.carbsOnBoard.on).isTrue()
        assertThat(state.dose!!).isWithin(0.001).of(3.0)
    }

    @Test
    fun `carbs on board and a trend that are not known are not 0 and are sent as not counted`() {
        onBoard(bolus = 0.0, carbs = null)
        trend(null)
        open()
        sut.onAddCarbs(10)
        settle()

        assertThat(state.carbsOnBoard).isEqualTo(CountedLine.Unknown)
        assertThat(state.trend).isEqualTo(CountedLine.Unknown)
        tap()
        assertThat(executor.asked.single().useCob).isFalse()
        assertThat(executor.asked.single().useTrend).isFalse()
    }

    @Test
    fun `a target that starts while the calculator is open counts at once`() {
        reading(200.0)
        open()
        temporaryTarget(150.0)
        targets.tryEmit(emptyList())
        settle()

        assertThat(state.target!!.value).isEqualTo("150")
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
    }

    @Test
    fun `the suggestion is the one before the limit cut it`() {
        whenever(constraintsChecker.applyBolusConstraints(any())).thenAnswer { ConstraintObject(minOf(0.1, it.getArgument<Constraint<Double>>(0).value()), aapsLogger) }
        open()
        sut.onAddCarbs(25)
        sut.onType(TypedField.CORRECTION, "+0.1")
        settle()

        assertThat(state.dose).isWithin(0.001).of(0.1)
        assertThat(state.notices).containsExactly(Notice.CutFrom(2.6), Notice.Suggested(2.5)).inOrder()
    }

    @Test
    fun `no warning gives way to another one`() {
        reading(210.0)
        open()
        sut.onAddCarbs(90)
        sut.onSwitch(CountSwitch.INSULIN_ON_BOARD, false)
        settle()
        assertThat(state.notices).containsExactly(Notice.InsulinNotCounted, Notice.CutFrom(11.0)).inOrder()

        smb.value = true
        settle()
        assertThat(state.notices).containsExactly(Notice.AutomaticBolus, Notice.InsulinNotCounted, Notice.CutFrom(11.0)).inOrder()

        pumpRefuses("Pump disconnected")
        pass(6_000)
        val away = arrayOf(Notice.NotDelivered, Notice.WhyNotDelivered(RecordOnly("Pump disconnected")), Notice.InsulinNotCounted)
        assertThat(state.notices).containsExactly(*away, Notice.CutFrom(11.0)).inOrder()

        sut.onType(TypedField.CORRECTION, "\u22121")
        settle()
        assertThat(state.notices).containsExactly(*away, Notice.Suggested(11.0)).inOrder()
        sut.onType(TypedField.CORRECTION, "+1")
        settle()
        assertThat(state.notices).containsExactly(*away, Notice.CutFrom(12.0)).inOrder()

        reading(60.0)
        sut.onType(TypedField.CORRECTION, "")
        sut.onType(TypedField.CARBS, "3")
        pass(6_000)
        assertThat(state.notices).containsExactly(*away, Notice.CarbsNeeded(3, alone = false)).inOrder()
    }

    @Test
    fun `a dose over the limit shows what will be given`() {
        reading(210.0)
        open()
        sut.onAddCarbs(90)
        settle()

        assertThat(state.dose).isEqualTo(10.0)
        assertThat(state.notices).containsExactly(Notice.CutFrom(11.0))
    }

    @Test
    fun `carbs over the limit give no dose, also after the field was left`() {
        open()
        sut.onType(TypedField.CARBS, "120")
        sut.onLeave(TypedField.CARBS)
        settle()

        assertThat(state.dose).isNull()
        assertThat(state.canGive).isFalse()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("100", LimitUnit.GRAMS)))
        assertThat(state.typing.getValue(TypedField.CARBS).text).isEqualTo("120")

        sut.onType(TypedField.CARBS, "100")
        sut.onLeave(TypedField.CARBS)
        settle()
        assertThat(state.dose).isEqualTo(10.0)
    }

    @Test
    fun `a food with more carbs than the limit gives no dose`() {
        open(mapOf("carbs" to "130"))

        assertThat(state.canGive).isFalse()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("100", LimitUnit.GRAMS)))
    }

    @Test
    fun `a correction over the limit gives no dose, on either side`() {
        open()
        for ((text, limit) in listOf("+10.5" to Limit("10.00", LimitUnit.INSULIN), "+10.555" to Limit("10.00", LimitUnit.INSULIN), "\u221245" to Limit("\u221210.00", LimitUnit.INSULIN, Limit.Kind.AT_LEAST))) {
            sut.onType(TypedField.CORRECTION, text)
            settle()
            assertThat(state.canGive).isFalse()
            assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(limit))
        }
        sut.onType(TypedField.CORRECTION, "+10")
        settle()
        assertThat(state.dose).isEqualTo(10.0)
    }

    @Test
    fun `missing carbs are said beside entered ones`() {
        reading(60.0)
        onBoard(bolus = 2.0, carbs = 0.0)
        open()
        // (60 - 90) / 50 - 2.0 = -2.6 U, which 26 g would need.
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(26, alone = true))
        assertThat(state.canGive).isFalse()

        sut.onAddCarbs(15)
        settle()
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(11, alone = false))
        assertThat(state.dose).isEqualTo(0.0)
        assertThat(state.canGive).isTrue()
    }

    @Test
    fun `a mark is compared before rounding, as home shows it`() {
        units(GlucoseUnit.MMOL)
        // 72 mg/dL is 3.9965 mmol/L.
        reading(72.0)
        open()
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Current("4.0", 1, GlucoseRange.LOW))
    }

    @Test
    fun `from a total over the limit the suggested dose is still one tap away`() {
        open()
        sut.onAddCarbs(60)
        sut.onTypeTotal()
        sut.onType(TypedField.DOSE, "30")
        settle()
        assertThat(state.canGive).isFalse()
        assertThat(state.dose).isNull()
        assertThat(state.suggested!!).isWithin(0.001).of(6.0)

        sut.onBackToSuggested()
        settle()
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
        assertThat(state.correction).isEqualTo(0.0)
    }

    @Test
    fun `a total that is only looked at changes nothing`() {
        onBoard(bolus = 3.0, carbs = 0.0)
        open()
        sut.onTypeTotal()
        settle()
        sut.onLeave(TypedField.DOSE)
        settle()

        assertThat(state.correction).isEqualTo(0.0)
    }

    @Test
    fun `a total typed while carbs are missing is the dose`() {
        onBoard(bolus = 3.0, carbs = 0.0)
        open()
        sut.onTypeTotal()
        sut.onType(TypedField.DOSE, "2")
        settle()

        assertThat(state.dose!!).isWithin(0.001).of(2.0)
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(30, alone = true), Notice.Suggested(0.0)).inOrder()
        tap()
        assertThat(executor.asked.single().directCorrection).isWithin(0.001).of(5.0)
    }

    @Test
    fun `an automatic bolus holds back insulin, but not carbs alone and not a record`() {
        open()
        sut.onAddCarbs(20)
        smb.value = true
        settle()
        assertThat(state.canGive).isFalse()
        assertThat(state.notices).containsExactly(Notice.AutomaticBolus)

        pumpRefuses("Pump suspended")
        pass(6_000)
        assertThat(state.canGive).isTrue()
        assertThat(state.notices).containsExactly(Notice.NotDelivered, Notice.WhyNotDelivered(RecordOnly("Pump suspended"))).inOrder()

        pumpRefuses(null)
        onBoard(bolus = 5.0, carbs = 0.0)
        pass(61_000)
        laterBy(minutes = 1)
        pass(6_000)
        assertThat(state.dose).isEqualTo(0.0)
        assertThat(state.canGive).isTrue()
    }

    @Test
    fun `without a profile nothing is known and nothing can be given`() {
        open()
        sut.onAddCarbs(20)
        settle()
        runBlocking { whenever(profileFunction.getProfile()).thenReturn(null) }
        pass(6_000)

        assertThat(state.noResult).isEqualTo(NoResult.NoProfile)
        assertThat(state.dose).isNull()
        assertThat(state.canGive).isFalse()
        assertThat(state.insulinOnBoard).isEqualTo(CountedLine.Unknown)
        assertThat(state.glucoseLine).isEqualTo(CountedLine.Unknown)
    }

    @Test
    fun `the percentage of the settings counts and is shown, and goes back to 100 without a recent reading`() {
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(80)
        open()
        sut.onAddCarbs(50)
        settle()
        assertThat(state.percentage).isEqualTo(80)
        assertThat(state.dose!!).isWithin(0.001).of(4.0)

        reading(110.0, ageMinutes = 20)
        open()
        assertThat(state.percentage).isEqualTo(100)
    }

    @Test
    fun `glucose in mmol per litre is typed, shown and sent in that unit`() {
        units(GlucoseUnit.MMOL)
        reading(null)
        open()
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.None)
        assertThat(state.glucoseLine.available).isFalse()

        sut.onType(TypedField.GLUCOSE, "3,9")
        sut.onLeave(TypedField.GLUCOSE)
        settle()
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Typed("3.9", GlucoseRange.LOW, hasCurrentReading = false))
        assertThat(state.dose).isEqualTo(0.0)
        sut.onAddCarbs(40)
        settle()
        assertThat(sent().bg).isEqualTo(3.9)

        sut.onStep(TypedField.GLUCOSE, 1)
        settle()
        assertThat(sent().bg).isEqualTo(4.0)

        sut.onType(TypedField.GLUCOSE, "31")
        settle()
        assertThat(state.canGive).isFalse()
    }
}
