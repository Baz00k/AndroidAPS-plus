package app.aaps.plus.calculator

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BCR
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.IntKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.GlucoseRange
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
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

        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_internal)))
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
        assertThat(total()).isEqualTo(Typing("3.00", Limit("5.00", LimitUnit.INSULIN, Limit.Kind.AT_LEAST)))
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
        for (text in listOf("0", "00")) {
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

    @Test
    fun `a total stays the dose after its field was left, whatever changes then`() {
        openWithMeal()
        typeTotal("4")
        sut.onLeave(TypedField.DOSE)
        settle()
        assertThat(state.typing).isEmpty()
        assertThat(state.total).isEqualTo(4.0)
        assertThat(state.notices).containsExactly(Notice.Suggested(6.0))

        sut.onAddCarbs(20)
        settle()
        assertThat(state.notices).containsExactly(Notice.Suggested(8.0))
        reading(210.0)
        onBoard(bolus = 1.0, carbs = 0.0)
        pass(6_000)
        assertThat(state.notices).containsExactly(Notice.Suggested(9.0))
        assertThat(state.dose!!).isWithin(1e-9).of(4.0)
        tap()
        assertThat(executor.asked.single().directCorrection).isWithin(1e-9).of(4.0 - 9.0)

        sut.onBackToSuggested()
        settle()
        assertThat(state.total).isNull()
        assertThat(state.dose!!).isWithin(1e-9).of(9.0)
        assertThat(state.notices).isEmpty()
    }

    @Test
    fun `a total of 0 never makes up for the insulin on board`() {
        onBoard(bolus = 4.0, carbs = 0.0)
        open()
        typeTotal("0")
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(40, alone = true), Notice.Suggested(0.0)).inOrder()
        sut.onLeave(TypedField.DOSE)
        sut.onAddCarbs(30)
        settle()
        assertThat(state.dose).isEqualTo(0.0)
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(10, alone = false), Notice.Suggested(0.0)).inOrder()
        tap()
        assertThat(executor.asked.single().directCorrection).isEqualTo(0.0)

        sut.onAddCarbs(50)
        settle()
        tap()
        assertThat(executor.asked.last().directCorrection).isWithin(1e-9).of(-4.0)
        assertThat(state.dose).isEqualTo(0.0)
    }

    @Test
    fun `one step up and down again from 0 is a total of 0 too`() {
        onBoard(bolus = 4.0, carbs = 0.0)
        open()
        sut.onTypeTotal()
        settle()
        sut.onStep(TypedField.DOSE, 1)
        settle()
        assertThat(state.dose).isEqualTo(0.05)
        sut.onStep(TypedField.DOSE, -1)
        sut.onAddCarbs(20)
        settle()
        tap()
        assertThat(executor.asked.single().directCorrection).isEqualTo(0.0)
    }

    @Test
    fun `a correction does not hide missing carbs`() {
        onBoard(bolus = 4.0, carbs = 0.0)
        open()
        sut.onType(TypedField.CORRECTION, "+5")
        settle()
        assertThat(state.dose!!).isWithin(1e-9).of(1.0)
        assertThat(state.notices).containsExactly(Notice.CarbsNeeded(40, alone = true), Notice.Suggested(0.0)).inOrder()
    }

    private fun pumpStep(step: Double) {
        testPumpPlugin.pumpDescription = PumpDescription().also { it.bolusStep = step }
        whenever(constraintsChecker.applyBolusConstraints(any())).thenAnswer {
            ConstraintObject(Round.floorTo(minOf(10.0, it.getArgument<Constraint<Double>>(0).value()), step), aapsLogger)
        }
    }

    @Test
    fun `with small steps a total is taken when it is on the step, and every number shows it`() {
        for ((step, decimals) in listOf(0.05 to 2, 0.025 to 3, 0.005 to 3, 0.0125 to 4)) {
            pumpStep(step)
            open()
            sut.onAddCarbs(10)
            sut.onTypeTotal()
            for (cents in 1..200) {
                val typed = cents / 100.0
                sut.onType(TypedField.DOSE, unitsText(typed))
                pass(0)
                val limit = (state.noResult as? NoResult.OutOfReach)?.limit
                if (Round.isSame(Round.roundTo(typed, step), typed)) assertWithMessage("$typed of $step").that(state.dose!!).isWithin(1e-9).of(typed)
                else {
                    assertWithMessage("$typed of $step").that(state.canGive).isFalse()
                    assertThat(limit!!.kind).isEqualTo(Limit.Kind.NEAREST)
                    assertThat(numberOf(limit.value)!!).isWithin(1e-9).of(Round.roundTo(typed, step))
                }
            }
            assertThat(state.decimals).isEqualTo(decimals)
            sut.viewModelScope.cancel()
            upstream.viewModelScope.cancel()
        }
    }

    @Test
    fun `less and more go by the smallest step`() {
        pumpStep(0.005)
        openWithMealOf(10)
        sut.onTypeTotal()
        settle()
        repeat(5) {
            sut.onStep(TypedField.DOSE, 1)
            pass(0)
        }
        assertThat(state.dose!!).isWithin(1e-9).of(1.025)
        assertThat(state.total!!).isWithin(1e-9).of(1.025)
        sut.onStep(TypedField.DOSE, -1)
        pass(0)
        assertThat(state.dose!!).isWithin(1e-9).of(1.02)
    }

    @Test
    fun `a number that is no whole one stays in sight and gives nothing`() {
        for (text in listOf("4.5", ".5", "\u22124", "4 5", "4\u22125")) {
            openWithMealOf(0)
            sut.onType(TypedField.CARBS, text)
            sut.onLeave(TypedField.CARBS)
            settle()
            assertThat(state.typing.getValue(TypedField.CARBS).text).isEqualTo(text)
            assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("", LimitUnit.GRAMS, Limit.Kind.WHOLE)))
            assertThat(state.canGive).isFalse()

            sut.onType(TypedField.CARBS, "")
            sut.onType(TypedField.GLUCOSE, text)
            settle()
            assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("", LimitUnit.MGDL, Limit.Kind.WHOLE)))
            assertThat(state.canGive).isFalse()
            sut.viewModelScope.cancel()
            upstream.viewModelScope.cancel()
        }
    }

    @Test
    fun `steps go on from the number that was refused`() {
        openWithMeal()
        sut.onType(TypedField.CORRECTION, "\u221215")
        settle()
        sut.onStep(TypedField.CORRECTION, 1)
        settle()
        assertThat(state.correction).isEqualTo(-10.0)

        typeTotal("30")
        sut.onStep(TypedField.DOSE, -1)
        settle()
        assertThat(state.total).isEqualTo(10.0)
    }

    @Test
    fun `an entry during the clock's look is no change by itself`() {
        openWithMeal()
        val slow = CompletableDeferred<Unit>()
        whileCalculating = { slow.await() }
        pass(5_000)
        whileCalculating = {}
        sut.onAddCarbs(10)
        slow.complete(Unit)
        pass(0)
        assertThat(state.dose!!).isWithin(0.001).of(7.0)
        assertThat(state.highlighted).isFalse()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `records that change no fact do not hold a tap back`() {
        openWithMeal()
        whileCalculating = {
            boluses.tryEmit(emptyList())
            delay(10)
        }
        tap()
        pass(1_000)
        assertThat(executor.asked).hasSize(1)
        whileCalculating = {}
    }

    @Test
    fun `a sensitivity that changes with the hour is seen although no fact did`() {
        reading(210.0)
        open()
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(100.0)
        changesBeforeTheTap(dose = 1.0) {}

        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(50.0)
        rxBus.send(EventAutosensCalculationFinished(true))
        pass(0)
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
        assertThat(state.highlighted).isTrue()
    }

    @Test
    fun `a calculation that ends late does not bring back what was before`() {
        reading(210.0)
        open()
        val slow = CompletableDeferred<Unit>()
        var first = true
        whileCalculating = {
            if (first) {
                first = false
                slow.await()
                // It goes by what it read when it began.
                whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(50.0)
            }
        }
        pass(5_000)
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(100.0)
        tap()
        val shown = state.dose
        slow.complete(Unit)
        pass(0)
        assertThat(shown!!).isWithin(0.001).of(1.0)
        assertThat(state.dose).isEqualTo(shown)
    }

    /** Also until the button takes a tap again after another dose was shown. */
    private fun tapAndWait() {
        tap()
        pass(2_000)
    }

    private fun masterAnswers(vararg answers: (EventData.WizardDetail) -> EventData.WizardDetail) {
        val asMaster = executor.onPrepare
        executor.onPrepare = { id -> (asMaster(id) as ActionProgress.Prepared).let { it.copy(wizardDetail = answers[minOf(id.toInt(), answers.size) - 1](it.wizardDetail!!)) } }
    }

    @Test
    fun `what a tap found that was given up is new to the next one`() {
        openWithMeal()
        val slow = CompletableDeferred<Unit>()
        masterAnswers({ it.copy(unclampedInsulin = 9.0) })
        val answers = executor.onPrepare
        executor.onPrepare = { slow.await(); answers(it) }
        tap()
        sut.onHidden()
        slow.complete(Unit)
        settle()
        sut.onShown()
        settle()
        tapAndWait()
        assertThat(confirmations).isEmpty()

        // Seen, but from a screen that is gone.
        sut.onHidden()
        sut.onShown()
        settle()
        tapAndWait()
        assertThat(confirmations).isEmpty()
        tapAndWait()
        assertThat(confirmations).hasSize(1)
    }

    @Test
    fun `other carbs from the master than the last time are another difference`() {
        openWithMeal()
        masterAnswers({ it.copy(carbs = 50) }, { it.copy(carbs = 30) }, { it.copy(carbs = 30, eCarbsGrams = 20) }, { it.copy(carbs = 30, eCarbsGrams = 20) })
        repeat(3) {
            tapAndWait()
            assertThat(confirmations).isEmpty()
        }
        tapAndWait()
        assertThat(confirmations).hasSize(1)
    }

    private fun bolusFromElsewhere(units: Double) {
        onBoard(bolus = units, carbs = 0.0)
        boluses.tryEmit(emptyList())
        pass(0)
    }

    @Test
    fun `under a total a suggestion that moves by itself is highlighted and holds a tap back`() {
        openWithMeal()
        typeTotal("4")
        bolusFromElsewhere(2.0)
        assertThat(state.dose!!).isWithin(1e-9).of(4.0)
        assertThat(state.suggested!!).isWithin(1e-9).of(4.0)
        assertThat(state.suggestedHighlighted).isTrue()
        assertThat(state.highlighted).isFalse()
        tap()
        assertThat(executor.asked).isEmpty()

        settle()
        assertThat(state.suggestedHighlighted).isFalse()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a suggestion that moved just before the tap is shown first, one that moved less than a step is not`() {
        openWithMeal()
        typeTotal("4")
        onBoard(bolus = 0.05, carbs = 0.0)
        tap()
        assertThat(executor.asked).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        assertThat(state.suggestedHighlighted).isTrue()
        assertThat(state.highlighted).isFalse()

        settle()
        onBoard(bolus = 0.07, carbs = 0.0)
        tap()
        assertThat(state.suggestedHighlighted).isFalse()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a suggestion the user moves is neither highlighted nor waits`() {
        openWithMeal()
        typeTotal("4")
        for (entry in listOf<() -> Unit>({ sut.onAddCarbs(10) }, { sut.onType(TypedField.GLUCOSE, "210") }, { sut.onPercentage(80) }, { sut.onSwitch(CountSwitch.GLUCOSE, false) })) {
            val before = state.suggested
            entry()
            pass(0)
            assertThat(state.suggested).isNotEqualTo(before)
            assertThat(state.suggestedHighlighted).isFalse()
            assertThat(state.highlighted).isFalse()
        }
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a record under a total is written although the suggestion moved while it was asked, with the calculation that was confirmed`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        typeTotal("4")
        tap()
        pass(DoseFlow.DOUBLE_TAP_MS)
        bolusFromElsewhere(1.0)
        sut.onRecordConfirmed(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        settle()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
        assertThat(messages).isEmpty()
        val record = argumentCaptor<BCR>()
        runBlocking { verify(persistenceLayer).insertOrUpdateBolusCalculatorResult(record.capture()) }
        assertThat(record.firstValue.bolusIOB).isWithin(1e-9).of(0.0)
        assertThat(record.firstValue.otherCorrection).isWithin(1e-9).of(-2.0)
    }

    @Test
    fun `a record under a total is refused when another entry changed while it was asked`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        typeTotal("4")
        tap()
        pass(DoseFlow.DOUBLE_TAP_MS)
        upstream.updateNotes("Soup")
        sut.onRecordConfirmed(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        settle()
        assertThat(messages).containsExactly(notGiven(CHANGED))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `a total that was left keeps its digits when the pump's step has fewer`() {
        pumpStep(0.005)
        openWithMealOf(10)
        typeTotal("1.005")
        sut.onLeave(TypedField.DOSE)
        settle()
        assertThat(state.dose!!).isWithin(1e-9).of(1.005)
        pumpStep(0.05)
        pass(6_000)
        assertThat(state.canGive).isFalse()
        assertThat(total()).isEqualTo(Typing("1.005", Limit("2", LimitUnit.INSULIN, Limit.Kind.DECIMALS)))
    }

    @Test
    fun `what is no number gives nothing and never becomes 0 when its field is left`() {
        openWithMeal()
        for (text in listOf("$MINUS", "$MINUS.", "${MINUS}0", ".", "+", "+.")) {
            typeTotal(text)
            assertThat(state.canGive).isFalse()
            sut.onLeave(TypedField.DOSE)
            settle()
            assertThat(state.canGive).isFalse()
            assertThat(state.total).isNull()
            assertThat(total().isWrong).isTrue()
        }
    }

    @Test
    fun `a sign alone gives nothing, but is wrong only after its field was left`() {
        openWithMeal()
        for (field in listOf(TypedField.CORRECTION, TypedField.CARB_TIME)) {
            sut.onType(field, "$MINUS")
            settle()
            assertThat(state.canGive).isFalse()
            assertThat(state.typing.getValue(field).isWrong).isFalse()
            sut.onLeave(field)
            settle()
            assertThat(state.canGive).isFalse()
            assertThat(state.typing.getValue(field).isWrong).isTrue()
            sut.onType(field, "")
            settle()
            assertThat(state.canGive).isTrue()
        }
    }

    @Test
    fun `decimals the field would not show are not sent`() {
        units(GlucoseUnit.MMOL)
        openWithMeal()
        sut.onType(TypedField.GLUCOSE, "5.55")
        sut.onLeave(TypedField.GLUCOSE)
        settle()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("1", LimitUnit.MMOL, Limit.Kind.DECIMALS)))
        sut.onType(TypedField.GLUCOSE, "")
        sut.onType(TypedField.CORRECTION, "+1.2345")
        settle()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("2", LimitUnit.INSULIN, Limit.Kind.DECIMALS)))
    }

    @Test
    fun `a pump step that comes late counts for what is shown, typed and stepped`() {
        openWithMealOf(10)
        pumpStep(0.025)
        reading(111.25)
        pass(6_000)
        assertThat(state.dose).isEqualTo(1.025)
        assertThat(state.decimals).isEqualTo(3)
        typeTotal("1.02")
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("1.025", LimitUnit.INSULIN, Limit.Kind.NEAREST)))
        typeTotal("1.025")
        assertThat(state.dose).isEqualTo(1.025)
        sut.onStep(TypedField.DOSE, 1)
        settle()
        assertThat(state.dose!!).isWithin(1e-9).of(1.05)

        typeTotal("1.025")
        pumpStep(0.05)
        pass(6_000)
        assertThat(state.canGive).isFalse()
        assertThat(total().limit).isEqualTo(Limit("2", LimitUnit.INSULIN, Limit.Kind.DECIMALS))
    }

    @Test
    fun `a correction keeps no decimals its field no longer shows`() {
        pumpStep(0.005)
        openWithMealOf(10)
        sut.onType(TypedField.CORRECTION, "+0.505")
        sut.onLeave(TypedField.CORRECTION)
        settle()
        pumpStep(0.05)
        pass(6_000)
        assertThat(numberOf(signedUnitsText(state.correction, state.decimals))).isEqualTo(state.correction)
        tap()
        assertThat(executor.asked.single().directCorrection).isEqualTo(state.correction)
    }

    @Test
    fun `one step of the finest pump is a difference to the master too`() {
        pumpStep(0.0005)
        openWithMealOf(10)
        masterAnswers({ it.copy(unclampedInsulin = 1.0005, bolusStep = 0.0005) })
        tapAndWait()
        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).hasSize(1)
    }

    @Test
    fun `a tap goes by the newest calculation, not by its own when that one was overtaken`() {
        reading(210.0)
        open()
        assertThat(state.dose!!).isWithin(0.001).of(2.0)
        val slow = CompletableDeferred<Unit>()
        var first = true
        whileCalculating = {
            if (first) {
                first = false
                slow.await()
                // It goes by what it read when it began.
                whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(50.0)
            }
        }
        tap()
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(100.0)
        rxBus.send(EventAutosensCalculationFinished(true))
        pass(0)
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
        slow.complete(Unit)
        pass(0)
        assertThat(executor.asked).isEmpty()
        assertThat(state.dose!!).isWithin(0.001).of(1.0)
    }
}
