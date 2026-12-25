package app.aaps.plus.calculator

import app.aaps.core.data.time.T
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.keys.IntKey
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.GlucoseRange
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever

/** The button, the fields, what is checked and what is sent say the same. ISF 50 mg/dL, IC 10 g, target 90 to 110, steps of 0.05 U, at most 10 U. */
internal class AgreementTest : CalculatorTestBase() {

    private fun openWithMeal() {
        open()
        sut.onAddCarbs(60)
        settle()
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
    }

    private fun typeTotal(text: String) {
        sut.onTypeTotal()
        sut.onType(TypedField.DOSE, text)
        settle()
    }

    private fun total() = state.typing.getValue(TypedField.DOSE)

    /** A tap that comes after a change, but before the screen has seen it: nothing is sent, the new state is shown, then it works. */
    private fun changesBeforeTheTap(dose: Double, change: () -> Unit) {
        change()
        tap()
        assertThat(executor.asked).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        assertThat(state.highlighted).isTrue()
        assertThat(state.dose!!).isWithin(0.001).of(dose)
        tap()
        assertThat(executor.asked).isEmpty()

        settle()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a reading that came since the last look is shown before it is given for`() {
        reading(100.0)
        openWithMeal()
        changesBeforeTheTap(dose = 8.8) { reading(250.0) }
    }

    @Test
    fun `carbs on board that became known are shown before they count`() {
        onBoard(bolus = 0.0, carbs = null)
        openWithMeal()
        changesBeforeTheTap(dose = 9.0) { onBoard(bolus = 0.0, carbs = 30.0) }
    }

    @Test
    fun `another line that counts is shown first also when the dose stays the same`() {
        onBoard(bolus = 0.0, carbs = null)
        openWithMeal()
        changesBeforeTheTap(dose = 6.0) { onBoard(bolus = 0.0, carbs = 0.0) }
        assertThat(state.carbsOnBoard.on).isTrue()
    }

    @Test
    fun `a target that ended is shown before the dose without it is given`() {
        temporaryTarget(150.0)
        reading(200.0)
        open()
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
        changesBeforeTheTap(dose = 1.8) { temporaryTarget(null) }
    }

    @Test
    fun `a tap waits for the calculation and never gives the dose of the entries before`() {
        openWithMeal()
        val slow = CompletableDeferred<Unit>()
        whileCalculating = { slow.await() }
        sut.onType(TypedField.CARBS, "20")
        pass(0)
        assertThat(state.carbs).isEqualTo(20)
        // The button still says both amounts of one dose, not 6 U for 20 g.
        assertThat(state.dose to state.carbsNow).isEqualTo(6.0 to 60)

        tap()
        assertThat(executor.asked).isEmpty()
        slow.complete(Unit)
        pass(0)
        assertThat(executor.asked).isEmpty()
        assertThat(state.dose to state.carbsNow).isEqualTo(2.0 to 20)
        assertThat(state.highlighted).isTrue()

        settle()
        tap()
        assertThat(executor.asked.single().carbs).isEqualTo(20)
    }

    @Test
    fun `what comes while a tap is calculated counts for that tap`() {
        reading(200.0)
        open()
        val slow = CompletableDeferred<Unit>()
        whileCalculating = { slow.await() }
        tap()
        temporaryTarget(150.0)
        targets.tryEmit(emptyList())
        pass(0)
        slow.complete(Unit)
        pass(0)

        assertThat(executor.asked).isEmpty()
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
    }

    @Test
    fun `a record waits for the calculation too`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        val slow = CompletableDeferred<Unit>()
        whileCalculating = { slow.await() }
        sut.onType(TypedField.CARBS, "20")
        pass(0)
        tap()
        slow.complete(Unit)
        settle()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)

        tap()
        settle()
        val lines = (sut.phase.value as DoseFlow.Phase.ConfirmingRecord).lines.joinToString { it.text }
        assertThat(lines).contains("20")
        assertThat(lines).doesNotContain("6")
    }

    @Test
    fun `an entry changed after the tap takes the dose back`() {
        openWithMeal()
        val answer = CompletableDeferred<ActionProgress>()
        executor.onPrepare = { answer.await() }
        tap()
        sut.onAddCarbs(10)
        answer.complete(ActionProgress.Prepared(1))
        settle()

        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).containsExactly(1L)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `another dose from the master is dropped and shown first, but the same again is confirmed with its true amounts`() {
        openWithMeal()
        val asMaster = executor.onPrepare
        executor.onPrepare = { id -> (asMaster(id) as ActionProgress.Prepared).let { it.copy(wizardDetail = it.wizardDetail!!.copy(unclampedInsulin = 6.05)) } }
        tap()
        settle()
        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).containsExactly(1L)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)

        settle()
        tap()
        settle()
        assertThat(confirmations).hasSize(1)
        assertThat(executor.discarded).containsExactly(1L)
    }

    @Test
    fun `a dose that changes only while the master prepares it is not confirmed unseen`() {
        openWithMeal()
        val asMaster = executor.onPrepare
        executor.onPrepare = { onBoard(bolus = 2.0, carbs = 0.0); asMaster(it) }
        tap()
        pass(DoseFlow.DOUBLE_TAP_MS)
        assertThat(confirmations).isEmpty()
        assertThat(state.dose!!).isWithin(0.001).of(4.0)
        assertThat(state.highlighted).isTrue()

        settle()
        tap()
        settle()
        assertThat(confirmations).hasSize(1)
    }

    @Test
    fun `nothing can be given before upstream's settings are read, and then the age of the reading counts`() {
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(80)
        reading(200.0, ageMinutes = 8)
        val slow = CompletableDeferred<Unit>()
        atOpening = { slow.await() }
        start()
        pass(0)
        assertThat(sut.state.value).isNull()

        // Upstream takes it for current for ever, as it looks once.
        laterBy(minutes = 1)
        whenever(ads.actualBg()).thenAnswer { ads.lastBg() }
        pass(6_000)
        slow.complete(Unit)
        pass(0)
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Old("200", 9))
        assertThat(state.dose).isEqualTo(0.0)
    }

    @Test
    fun `a reading right after an entry is still a change by itself`() {
        openWithMeal()
        sut.onAddCarbs(10)
        pass(100)
        assertThat(state.highlighted).isFalse()
        reading(210.0)
        rxBus.send(EventAutosensCalculationFinished(true))
        pass(0)

        assertThat(state.dose!!).isWithin(0.001).of(9.0)
        assertThat(state.highlighted).isTrue()
        tap()
        assertThat(executor.asked).isEmpty()
    }

    @Test
    fun `a bolus recorded while the clock's look is still running counts at once`() {
        openWithMeal()
        val slow = CompletableDeferred<Unit>()
        whileReading = { slow.await() }
        pass(5_000)
        onBoard(bolus = 2.0, carbs = 0.0)
        boluses.tryEmit(emptyList())
        pass(5_000)
        whileReading = {}
        slow.complete(Unit)
        pass(0)
        assertThat(state.dose!!).isWithin(0.001).of(4.0)
    }

    @Test
    fun `a tap given up while everything is read again prepares nothing and says nothing`() {
        openWithMeal()
        executor.onPrepare = { ActionProgress.Rejected(FailureReason.ExecutionFailed, "Pump disconnected") }
        val slow = CompletableDeferred<Unit>()
        whileReading = { slow.await() }
        tap()
        sut.onHidden()
        slow.complete(Unit)
        settle()

        assertThat(executor.asked).isEmpty()
        assertThat(messages).isEmpty()
    }

    @Test
    fun `a refusal that comes after the screen was left is not told`() {
        openWithMeal()
        val answer = CompletableDeferred<ActionProgress>()
        executor.onPrepare = { answer.await() }
        tap()
        sut.onHidden()
        answer.complete(ActionProgress.Rejected(FailureReason.ExecutionFailed, "Pump disconnected"))
        settle()

        assertThat(messages).isEmpty()
    }

    @Test
    fun `a calculation that fails at the tap is told and frees the button`() {
        openWithMeal()
        whileCalculating = { error("database closed") }
        tap()

        assertThat(messages).containsExactly(baseText.gs(CoreUiStrings.clientcontrol_fail_internal))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `whatever is entered, the preview is upstream's`() {
        temporaryTarget(140.0)
        trend(7.0)
        onBoard(bolus = 1.3, carbs = 17.0)
        for (glucose in listOf(45.0, 333.0)) for (percentage in listOf(50, 130)) for (carbs in listOf(0, 37)) for (correction in listOf(-1.5, 2.35)) {
            for (off in CountSwitch.entries + null) {
                reading(glucose)
                open()
                upstream.updatePercentage(percentage)
                sut.onAddCarbs(carbs)
                upstream.updateDirectCorrection(correction)
                sut.onType(TypedField.CORRECTION, signedUnitsText(correction))
                if (off != null) sut.onSwitch(off, false)
                if (off == CountSwitch.GLUCOSE) upstream.toggleBg(false)
                if (off == CountSwitch.TARGET) upstream.toggleTT(false)
                pass(0)
                val theirs = upstream.uiState.value
                val case = "$glucose mg/dL, $percentage %, $carbs g, $correction U, without $off"
                assertWithMessage(case).that(state.dose).isEqualTo(theirs.insulinAfterConstraints)
                assertWithMessage(case).that(state.carbsNow).isEqualTo(theirs.effectiveCarbs)
                stop()
                prepareCalculator()
                temporaryTarget(140.0)
                trend(7.0)
                onBoard(bolus = 1.3, carbs = 17.0)
            }
        }
    }

    @Test
    fun `the button gives the typed total or nothing`() {
        // Unrounded 0.4467 U with the trend, 7 g and 1.3 U on board.
        trend(7.78)
        reading(171.0)
        onBoard(bolus = 1.36, carbs = 1.2)
        open()
        sut.onAddCarbs(37)
        sut.onTypeTotal()
        for (step in 0..220) {
            val typed = step * 0.05
            sut.onType(TypedField.DOSE, plainText(typed))
            pass(0)
            if (typed <= 10.0) assertWithMessage("$typed").that(state.dose!!).isWithin(1e-9).of(typed)
            else assertWithMessage("$typed").that(total().limit).isEqualTo(Limit("10.00", LimitUnit.INSULIN))
        }
        assertThat(state.dose).isNull()

        sut.onType(TypedField.DOSE, "3.03")
        pass(0)
        assertThat(state.canGive).isFalse()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("3.05", LimitUnit.INSULIN, Limit.Kind.NEAREST)))
    }

    @Test
    fun `a total stays the total when a little insulin on board is gone by the time the master calculates`() {
        // 4.026 U would be rounded to 4.05, and 4.024 U to 4.00: by a rounded suggestion the total would slip by a step.
        onBoard(bolus = 1.974, carbs = 0.0)
        openWithMealOf(60)
        typeTotal("3")
        val asMaster = executor.onPrepare
        executor.onPrepare = { onBoard(bolus = 1.976, carbs = 0.0); asMaster(it) }
        tap()
        settle()
        assertThat((executor.asked.single().directCorrection)).isWithin(1e-9).of(3.0 - (6.0 - 1.974))
        assertThat(confirmations).hasSize(1)
    }

    private fun openWithMealOf(grams: Int) {
        open()
        sut.onAddCarbs(grams)
        settle()
    }

    @Test
    fun `carbs added under a total and tapped at once still give the total`() {
        openWithMeal()
        typeTotal("2")
        sut.onAddCarbs(20)
        sut.onDose(state)
        pass(0)
        // The button did not show the 80 g yet.
        assertThat(executor.asked).isEmpty()
        settle()
        tap()

        assertThat(executor.asked.single().carbs).isEqualTo(80)
        assertThat(executor.asked.single().directCorrection).isWithin(0.001).of(-6.0)
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
    }

    @Test
    fun `from a correction over its limit the total starts at the suggested dose`() {
        openWithMeal()
        sut.onType(TypedField.CORRECTION, "+15")
        settle()
        assertThat(state.canGive).isFalse()
        sut.onTypeTotal()
        settle()

        assertThat(total().text).isEqualTo("6.00")
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
        tap()
        assertThat(executor.asked.single().directCorrection).isEqualTo(0.0)
    }

    @Test
    fun `a total below what the correction can take off gives nothing`() {
        reading(410.0)
        open()
        sut.onAddCarbs(90)
        // 6 + 9 = 15 U, and at most 10 U can be taken off.
        typeTotal("3")

        assertThat(state.canGive).isFalse()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("5.00", LimitUnit.INSULIN, Limit.Kind.AT_LEAST)))
        sut.onLeave(TypedField.DOSE)
        settle()
        assertThat(total().text).isEqualTo("3")
        assertThat(state.canGive).isFalse()

        sut.onType(TypedField.DOSE, "5")
        settle()
        assertThat(state.dose!!).isWithin(0.001).of(5.0)
    }

    @Test
    fun `an emptied total is the suggested dose, as its placeholder says`() {
        openWithMeal()
        typeTotal("9")
        assertThat(state.dose!!).isWithin(0.001).of(9.0)
        sut.onType(TypedField.DOSE, "")
        settle()
        assertThat(state.suggested!!).isWithin(0.001).of(6.0)
        assertThat(state.dose!!).isWithin(0.001).of(6.0)

        sut.onLeave(TypedField.DOSE)
        settle()
        assertThat(state.typing).isEmpty()
        assertThat(state.correction).isEqualTo(0.0)
        assertThat(state.dose!!).isWithin(0.001).of(6.0)
    }

    @Test
    fun `what a total can reach is worked out again when the suggestion changes`() {
        open()
        typeTotal("8")
        assertThat(state.dose!!).isWithin(0.001).of(8.0)

        onBoard(bolus = 4.0, carbs = 0.0)
        boluses.tryEmit(emptyList())
        settle()
        assertThat(total()).isEqualTo(Typing("8", Limit("6.00", LimitUnit.INSULIN)))
        assertThat(state.canGive).isFalse()

        sut.onAddCarbs(20)
        settle()
        assertThat(total().limit).isNull()
        assertThat(state.dose!!).isWithin(0.001).of(8.0)
    }

    @Test
    fun `a total that is not edited yet follows the dose`() {
        openWithMeal()
        sut.onTypeTotal()
        settle()
        assertThat(total().text).isEqualTo("6.00")
        sut.onAddCarbs(20)
        settle()
        assertThat(total().text).isEqualTo("8.00")
        assertThat(state.dose!!).isWithin(0.001).of(8.0)
        assertThat(state.correction).isEqualTo(0.0)
    }

    @Test
    fun `the suggested dose is unknown and not 0 while there are too many carbs`() {
        open()
        sut.onType(TypedField.CARBS, "120")
        sut.onTypeTotal()
        settle()
        assertThat(state.suggested).isNull()
        assertThat(total().text).isEmpty()
        assertThat(state.canGive).isFalse()
    }

    @Test
    fun `0 is no glucose and gives nothing instead of the reading`() {
        reading(250.0)
        open()
        for (text in listOf("0", ".")) {
            sut.onType(TypedField.GLUCOSE, text)
            settle()
            assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("1", LimitUnit.MGDL, Limit.Kind.AT_LEAST)))
            assertThat(state.canGive).isFalse()
        }

        sut.onType(TypedField.GLUCOSE, "")
        settle()
        assertThat(state.glucose).isEqualTo(CalculatorGlucose.Current("250", 1, GlucoseRange.HIGH))
        assertThat(state.dose!!).isWithin(0.001).of(2.8)
    }

    @Test
    fun `an emptied glucose without a current reading does not count`() {
        reading(250.0, ageMinutes = T.mins(9).mins())
        open()
        sut.onType(TypedField.GLUCOSE, "210")
        settle()
        assertThat(state.glucoseLine.on).isTrue()
        sut.onType(TypedField.GLUCOSE, "")
        settle()
        assertThat(state.glucoseLine).isEqualTo(CountedLine.Unknown)
        assertThat(state.dose).isEqualTo(0.0)
    }
}
