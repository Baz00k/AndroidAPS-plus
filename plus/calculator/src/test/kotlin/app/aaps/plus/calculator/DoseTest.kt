package app.aaps.plus.calculator

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.CarbsType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.queue.SmbPause
import app.aaps.core.interfaces.rx.events.EventShowDialog
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.ui.CoreUiStrings
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.time.Duration.Companion.minutes

/** One tap, one dose, and every refusal is told. */
internal class DoseTest : CalculatorTestBase() {

    private fun openWithMeal() {
        open()
        sut.onAddCarbs(60)
        settle()
        assertThat(state.dose).isWithin(0.001).of(6.0)
    }

    @Test
    fun `taps before the master answers and during the confirmation prepare no second dose`() {
        openWithMeal()
        val answer = CompletableDeferred<ActionProgress>()
        executor.onPrepare = { answer.await() }

        tap()
        tap()
        settle()
        assertThat(state.preparing).isTrue()
        tap()
        answer.complete(ActionProgress.Prepared(1, emptyList()))
        settle()
        tap()
        settle()

        assertThat(executor.asked).hasSize(1)
        assertThat(confirmations).hasSize(1)
        assertThat(executor.committed).isEmpty()
    }

    @Test
    fun `OK gives the prepared dose once, closes the calculator and ends its button`() {
        openWithMeal()
        tap()
        settle()

        answer { confirmations.single().onOk() }
        answer { confirmations.single().onOk() }
        settle()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
        tap()
        settle()

        assertThat(executor.asked).hasSize(1)
        assertThat(executor.committed).containsExactly(1L)
        assertThat(executor.discarded).isEmpty()
    }

    @Test
    fun `the confirmation waits until a double tap is over`() {
        openWithMeal()

        tap()
        pass(DoseFlow.DOUBLE_TAP_MS - 1)
        assertThat(dialogs).isEmpty()
        pass(1)

        assertThat(confirmations).hasSize(1)
    }

    @Test
    fun `cancel drops the prepared dose and keeps the entries, and the next tap prepares a new one`() {
        openWithMeal()
        tap()
        settle()
        // Upstream's dialog host calls the same when nobody has answered until closeAt.
        assertThat(confirmations.single().closeAt.elapsedNow()).isAtLeast(-SmbPause.MAX_DURATION)
        answer { confirmations.single().onCancel() }
        settle()

        assertThat(executor.discarded).containsExactly(1L)
        assertThat(state.carbs).isEqualTo(60)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)

        tap()
        settle()
        answer { confirmations.last().onOk() }
        settle()
        assertThat(executor.committed).containsExactly(2L)
    }

    @Test
    fun `a refused preparation is told, and the button works again`() {
        openWithMeal()
        executor.onPrepare = { ActionProgress.Rejected(FailureReason.ExecutionFailed, "Pump disconnected") }
        tap()
        settle()

        assertThat(messages).containsExactly(notGiven("Pump disconnected"))
        assertThat(confirmations).isEmpty()
        tap()
        assertThat(executor.asked).hasSize(2)
    }

    @Test
    fun `a preparation that fails unexpectedly does not lock the button`() {
        openWithMeal()
        executor.onPrepare = { error("database closed") }
        tap()
        settle()

        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_internal)))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `a preparation that times out does not lock the button`() {
        openWithMeal()
        executor.onPrepare = { throw CancellationException("timed out") }
        tap()
        settle()

        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_internal)))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `a refusal after the confirmation is told, and reminders stay`() {
        openWithMeal()
        executor.onPrepare = { ActionProgress.Prepared(it, wizardDetail = detail(insulin = 6.0, carbs = 60)) }
        refuseAtCommit()
        tap()
        settle()
        answer { confirmations.single().onOk() }
        settle()

        assertThat(messages).containsExactly(notGiven("Pump disconnected"))
        verify(automation, never()).removeAutomationEventBolusReminder()
        verify(automation, never()).removeAutomationEventEatReminder()
    }

    /** Between the last look and the queue. */
    private fun refuseAtCommit() {
        executor.beforeCommitAnswers = { pumpRefuses("Pump disconnected") }
        executor.onCommit = ActionProgress.Rejected(FailureReason.ExecutionFailed, "Pump disconnected")
    }

    @Test
    fun `later carbs are refused with the insulin, and without insulin nobody knows`() {
        for (insulin in listOf(6.0, 0.0)) {
            pumpRefuses(null)
            executor.asked.clear()
            openWithMeal()
            sut.onMeal(CarbsType.PIZZA)
            if (insulin == 0.0) sut.onType(TypedField.DOSE, "0")
            settle()
            assertThat(state.carbsLater).isNotNull()
            executor.onPrepare = { id -> ActionProgress.Prepared(id, wizardDetail = master(executor.asked.last())) }
            refuseAtCommit()
            tap()
            settle()
            answer { confirmations.last().onOk() }
            settle()

            assertThat(messages).containsExactly(if (insulin > 0) notGiven("Pump disconnected") else UNCLEAR)
        }
    }

    @Test
    fun `a commit that breaks off is told as unclear, never as not given`() = commitFailsWith(IllegalStateException("database closed"))

    @Test
    fun `a commit that times out is told as unclear`() = commitFailsWith(CancellationException("timed out"))

    private fun commitFailsWith(failure: Exception) {
        openWithMeal()
        executor.beforeCommitAnswers = { throw failure }
        tap()
        settle()
        answer { confirmations.single().onOk() }
        settle()

        assertThat(messages).containsExactly(UNCLEAR)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
        verify(automation, never()).removeAutomationEventBolusReminder()
    }

    @Test
    fun `a commit without a certain answer is told as unclear`() {
        for (unclear in listOf(ActionProgress.Unconfirmed(FailureReason.NoReply), ActionProgress.Sending)) {
            messagesOfOkFor(unclear)
        }
    }

    private fun messagesOfOkFor(result: ActionProgress) {
        dialogs.clear()
        openWithMeal()
        executor.onCommit = result
        tap()
        settle()
        answer { confirmations.last().onOk() }
        settle()

        assertThat(messages.toSet()).containsExactly(UNCLEAR)
    }

    @Test
    fun `a tap that finds the records unreadable is told, gives nothing and frees the button`() {
        openWithMeal()
        whenever(iobCobCalculator.ads).thenThrow(IllegalStateException("database closed"))
        tap()

        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_internal)))
        assertThat(executor.asked).isEmpty()
        doReturn(ads).whenever(iobCobCalculator).ads
        settle()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a dose the master no longer has is told as well`() {
        openWithMeal()
        executor.onCommit = ActionProgress.Rejected(FailureReason.NoPendingBolus)
        tap()
        settle()
        answer { confirmations.single().onOk() }
        settle()

        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus)))
    }

    @Test
    fun `a given dose ends the reminders for what it contains`() {
        openWithMeal()
        executor.onPrepare = { ActionProgress.Prepared(it, wizardDetail = detail(insulin = 6.0, carbs = 60)) }
        tap()
        settle()
        answer { confirmations.single().onOk() }
        settle()

        verify(automation).removeAutomationEventBolusReminder()
        verify(automation).removeAutomationEventEatReminder()
    }

    @Test
    fun `correct now and eat later gives the master's correction and keeps the reminder to eat`() {
        openWithMeal()
        executor.onPrepare = {
            ActionProgress.Prepared(it, listOf(line("all")), advisorApplies = true, advisorLines = listOf(line("correction")), wizardDetail = detail(insulin = 6.0, carbs = 60))
        }
        tap()
        settle()
        answer { advisorQuestions.single().onYes() }
        settle()
        assertThat(confirmations.single().confirmationLines).containsExactly(line("correction"))
        answer { confirmations.single().onOk() }
        settle()

        assertThat(executor.committed).containsExactly(1L)
        verify(automation).removeAutomationEventBolusReminder()
        verify(automation, never()).removeAutomationEventEatReminder()
    }

    private fun askAdvisor() {
        openWithMeal()
        executor.onPrepare = { ActionProgress.Prepared(it, listOf(line("all")), advisorApplies = true, advisorLines = listOf(line("correction")), wizardDetail = detail(insulin = 6.0, carbs = 60)) }
        tap()
        settle()
        assertThat(advisorQuestions).hasSize(1)
    }

    @Test
    fun `after the advisor's question the confirmation waits until a double tap is over`() {
        for (yes in listOf(true, false)) {
            dialogs.clear()
            askAdvisor()
            answer { advisorQuestions.single().run { if (yes) onYes() else onNo() } }
            pass(DoseFlow.DOUBLE_TAP_MS - 1)
            assertThat(confirmations).isEmpty()
            assertThat(state.isLocked).isTrue()
            pass(1)

            assertThat(confirmations.single().confirmationLines).containsExactly(line(if (yes) "correction" else "all"))
            assertThat(state.isLocked).isFalse()
        }
    }

    @Test
    fun `what comes between the advisor's answer and the confirmation drops the dose aloud`() {
        val between = listOf<() -> Unit>({ sut.onHidden(); sut.onShown() }, { sut.giveUp() }, { sut.onAddCarbs(5) })
        for (what in between) {
            dialogs.clear()
            executor.asked.clear()
            executor.discarded.clear()
            askAdvisor()
            answer { advisorQuestions.single().onYes() }
            pass(300)
            what()
            settle()

            assertThat(confirmations).isEmpty()
            assertThat(executor.discarded).containsExactly(1L)
            assertThat(state.notices).contains(Notice.Dropped(record = false))
            assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        }
        assertThat(executor.committed).isEmpty()
    }

    @Test
    fun `an advisor's question answered too late gives nothing and says so`() {
        askAdvisor()
        pass(SmbPause.MAX_DURATION.inWholeMilliseconds)
        answer { advisorQuestions.single().onYes() }
        settle()

        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).containsExactly(1L)
        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus)))
        assertThat(state.notices).contains(Notice.Dropped(record = false))
    }

    @Test
    fun `a confirmation that ran out says so, and an own cancel says nothing`() {
        openWithMeal()
        tap()
        settle()
        answer { confirmations.single().onCancel() }
        assertThat(state.notices).isEmpty()

        tap()
        pass(SmbPause.MAX_DURATION.inWholeMilliseconds)
        answer { confirmations.last().onCancel() }
        assertThat(state.notices).containsExactly(Notice.Dropped(record = false))
        assertThat(executor.discarded).containsExactly(1L, 2L)
    }

    @Test
    fun `a question to record that ran out says so, and an own cancel says nothing`() {
        askToRecord()
        sut.onRecordCancelled(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        pass(0)
        assertThat(state.notices).doesNotContain(Notice.Dropped(record = true))

        tap()
        settle()
        val asked = sut.phase.value as DoseFlow.Phase.ConfirmingRecord
        pass(SmbPause.MAX_DURATION.inWholeMilliseconds)
        sut.onRecordCancelled(asked)
        pass(0)
        assertThat(state.notices).contains(Notice.Dropped(record = true))
    }

    private fun askToGive() {
        openWithMeal()
        tap()
        settle()
        assertThat(confirmations).hasSize(1)
    }

    private fun assertRefused(why: String) {
        assertThat(executor.committed).isEmpty()
        assertThat(executor.discarded).containsExactly(1L)
        assertThat(messages).containsExactly(notGiven(why))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        assertThat(state.carbs).isEqualTo(60)
    }

    @Test
    fun `a bolus from elsewhere before the OK drops the dose, and the new one is shown lit`() {
        askToGive()
        onBoard(bolus = 2.0, carbs = 0.0)
        answer { confirmations.single().onOk() }
        // Or the second tap of a double tap would close it unread.
        pass(DoseFlow.DOUBLE_TAP_MS - 1)
        assertThat(messages).isEmpty()
        pass(1)

        assertRefused(LESS)
        assertThat(state.dose).isWithin(0.001).of(4.0)
        assertThat(state.highlighted).isTrue()
        pass(CalculatorViewModel.SETTLE_MS)
        assertThat(state.highlighted).isFalse()
        sut.onRead()
        pass(0)
        assertThat(messages).isEmpty()
        assertThat(state.highlighted).isTrue()
    }

    @Test
    fun `less by a step of the pump is refused, and by a rounding it is given`() {
        askToGive()
        onBoard(bolus = 0.02, carbs = 0.0)
        answer { confirmations.single().onOk() }
        settle()
        assertThat(executor.committed).containsExactly(1L)

        dialogs.clear()
        executor.asked.clear()
        executor.committed.clear()
        onBoard(bolus = 0.0, carbs = 0.0)
        askToGive()
        onBoard(bolus = 0.05, carbs = 0.0)
        answer { confirmations.single().onOk() }
        settle()
        assertRefused(LESS)
    }

    @Test
    fun `when it would be more by now the confirmed dose is given`() {
        onBoard(bolus = 2.0, carbs = 0.0)
        open()
        sut.onAddCarbs(60)
        settle()
        tap()
        settle()
        onBoard(bolus = 0.0, carbs = 0.0)
        answer { confirmations.single().onOk() }
        settle()

        assertThat(executor.committed).containsExactly(1L)
        assertThat(messages).isEmpty()
    }

    @Test
    fun `under a typed total a smaller suggestion drops the dose, also from below 0`() {
        for (before in listOf(0.0, 8.0)) {
            dialogs.clear()
            executor.asked.clear()
            executor.discarded.clear()
            onBoard(bolus = before, carbs = 0.0)
            open()
            sut.onAddCarbs(60)
            sut.onTypeTotal()
            sut.onType(TypedField.DOSE, "3")
            settle()
            tap()
            settle()
            onBoard(bolus = before + 2.0, carbs = 0.0)
            answer { confirmations.single().onOk() }
            settle()

            assertRefused(LESS_SUGGESTED)
            assertThat(state.dose).isWithin(0.001).of(3.0)
        }
    }

    @Test
    fun `at the OK nothing is given when the dose cannot be worked out or delivered any more`() {
        val changes = listOf<Pair<String, () -> Unit>>(
            "Pump disconnected" to { pumpRefuses("Pump disconnected") },
            AUTOMATIC to { smb.value = true },
            NO_DOSE to { runBlocking { whenever(profileFunction.getProfile()).thenReturn(null) } },
            baseText.gs(CoreUiStrings.clientcontrol_fail_internal) to { whileReading = { error("database closed") } }
        )
        for ((why, change) in changes) {
            dialogs.clear()
            executor.asked.clear()
            executor.discarded.clear()
            askToGive()
            change()
            pass(0)
            answer { confirmations.single().onOk() }
            settle()
            assertRefused(why)

            pumpRefuses(null)
            smb.value = false
            runBlocking { whenever(profileFunction.getProfile()).thenReturn(profile) }
            whileReading = {}
        }
    }

    @Test
    fun `a pump that is not ready any more at the OK gets no dose`() {
        askToGive()
        val away = object : PumpWithConcentration by testPumpPlugin {
            override fun isInitialized() = false
        }
        whenever(activePlugin.activePump).thenReturn(away)
        answer { confirmations.single().onOk() }
        settle()

        assertRefused(NOT_READY)
        assertThat(state.recordOnly).isTrue()
    }

    @Test
    fun `beside a total what is missing below 0 is part of what the user saw`() {
        for (refreshed in listOf(false, true)) {
            executor.asked.clear()
            onBoard(bolus = 7.0, carbs = 0.0)
            open()
            sut.onAddCarbs(60)
            sut.onTypeTotal()
            sut.onType(TypedField.DOSE, "3")
            settle()
            assertThat(state.suggested).isWithin(0.001).of(0.0)
            onBoard(bolus = 9.0, carbs = 0.0)
            if (refreshed) {
                boluses.tryEmit(emptyList())
                pass(0)
                assertThat(state.suggestedHighlighted).isTrue()
            }
            tap()
            settle()

            assertThat(executor.asked).isEmpty()
            assertThat(state.notices).contains(Notice.CarbsNeeded(30, alone = false))
            tap()
            assertThat(executor.asked).hasSize(1)
        }
    }

    private fun limits(units: Double, grams: Int) {
        whenever(constraintsChecker.applyCarbsConstraints(any())).thenAnswer { ConstraintObject(minOf(grams, it.getArgument<Constraint<Int>>(0).value()), aapsLogger) }
        whenever(constraintsChecker.applyBolusConstraints(any())).thenAnswer { ConstraintObject(minOf(units, it.getArgument<Constraint<Double>>(0).value()), aapsLogger) }
        whenever(constraintsChecker.getMaxBolusAllowed()).thenReturn(ConstraintObject(units, aapsLogger))
        whenever(constraintsChecker.getMaxCarbsAllowed()).thenReturn(ConstraintObject(grams, aapsLogger))
    }

    @Test
    fun `fewer carbs than confirmed are not recorded`() {
        onBoard(bolus = 6.0, carbs = 0.0)
        open()
        sut.onAddCarbs(60)
        settle()
        assertThat(state.dose).isWithin(0.001).of(0.0)
        tap()
        settle()
        limits(units = 10.0, grams = 48)
        answer { confirmations.single().onOk() }
        settle()
        assertRefused(NO_DOSE)
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("48", LimitUnit.GRAMS)))
        sut.onStep(TypedField.CARBS, -1)
        settle()
        assertThat(state.carbs).isEqualTo(48)
    }

    @Test
    fun `a limit that is lowered while the calculator is open counts everywhere`() {
        openWithMeal()
        limits(units = 4.0, grams = 100)
        pass(6_000)
        assertThat(state.dose).isWithin(0.001).of(4.0)
        assertThat(state.receipt!!.lines.single { it.part == ReceiptPart.LIMIT }.detail).isEqualTo("4.00")
        sut.onType(TypedField.CORRECTION, "5")
        settle()
        assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(Limit("4.00", LimitUnit.INSULIN)))
    }

    @Test
    fun `a limit for insulin that is raised while the calculator is open counts everywhere, one for carbs does not yet`() {
        limits(units = 5.0, grams = 60)
        open()
        sut.onAddCarbs(60)
        sut.onType(TypedField.CORRECTION, "2")
        settle()
        assertThat(state.dose).isWithin(0.001).of(5.0)
        limits(units = 7.0, grams = 100)
        pass(6_000)
        assertThat(state.dose).isWithin(0.001).of(7.0)
        assertThat(state.receipt!!.lines.single { it.part == ReceiptPart.LIMIT }.detail).isEqualTo("7.00")
        assertThat(state.maxCarbs).isEqualTo(60)

        sut.onTypeTotal()
        sut.onType(TypedField.DOSE, "7")
        sut.onLeave(TypedField.DOSE)
        settle()
        sut.onStep(TypedField.DOSE, -1)
        settle()
        assertThat(state.dose).isWithin(0.001).of(6.95)
    }

    @Test
    fun `a typed correction is read again when the limit for insulin changes`() {
        limits(units = 5.0, grams = 60)
        open()
        sut.onType(TypedField.CORRECTION, "6")
        sut.onLeave(TypedField.CORRECTION)
        settle()
        assertThat(sut.typed(TypedField.CORRECTION).isRefused).isTrue()
        assertThat(state.canGive).isFalse()

        limits(units = 7.0, grams = 60)
        pass(6_000)
        assertThat(sut.typed(TypedField.CORRECTION).isRefused).isFalse()
        assertThat(state.correction).isWithin(1e-9).of(6.0)
        assertThat(state.canGive).isTrue()

        limits(units = 5.5, grams = 60)
        pass(6_000)
        assertThat(sut.typed(TypedField.CORRECTION).isRefused).isTrue()
        assertThat(state.canGive).isFalse()
    }

    @Test
    fun `from a total beside the step the next dose in that direction comes`() {
        openWithMeal()
        for ((typed, less, more) in listOf(Triple("5.12", 5.10, 5.15), Triple("5.1", 5.05, 5.15), Triple("0.02", 0.0, 0.05))) for ((steps, next) in listOf(-1 to less, 1 to more)) {
            sut.onTypeTotal()
            sut.onType(TypedField.DOSE, typed)
            settle()
            sut.onStep(TypedField.DOSE, steps)
            settle()
            assertThat(state.total).isWithin(1e-9).of(next)
            sut.onBackToSuggested()
        }
    }

    @Test
    fun `with a step of half a unit too, for the dose and the correction`() {
        testPumpPlugin.pumpDescription = PumpDescription().also { it.bolusStep = 0.5 }
        openWithMeal()
        for (field in listOf(TypedField.DOSE, TypedField.CORRECTION)) for ((typed, less, more) in listOf(Triple("3.3", 3.0, 3.5), Triple("5.1", 5.0, 5.5), Triple("5", 4.5, 5.5))) for ((steps, next) in listOf(-1 to less, 1 to more)) {
            sut.onType(field, typed)
            sut.onLeave(field)
            settle()
            sut.onStep(field, steps)
            settle()
            assertThat(if (field == TypedField.DOSE) state.total else state.correction).isWithin(1e-9).of(next)
            sut.onBackToSuggested()
        }
    }

    @Test
    fun `a dose on the step always goes on by exactly one step`() {
        openWithMeal()
        for (times in 1..199) {
            sut.onType(TypedField.DOSE, "0")
            sut.onLeave(TypedField.DOSE)
            settle()
            sut.onStep(TypedField.DOSE, times)
            settle()
            sut.onStep(TypedField.DOSE, 1)
            settle()
            assertThat(state.total).isWithin(1e-9).of((times + 1) * 0.05)
        }
    }

    @Test
    fun `plus ends at what the pump can give of the limit`() {
        limits(units = 5.026, grams = 100)
        open()
        sut.onAddCarbs(20)
        settle()
        sut.onTypeTotal()
        sut.onType(TypedField.DOSE, "5")
        settle()
        sut.onLeave(TypedField.DOSE)
        sut.onStep(TypedField.DOSE, 1)
        settle()
        assertThat(state.total).isWithin(1e-9).of(5.0)
        assertThat(state.canGive).isTrue()
        assertThat(state.mostUnits).isWithin(1e-9).of(5.0)

        sut.onBackToSuggested()
        sut.onType(TypedField.CORRECTION, "5")
        sut.onLeave(TypedField.CORRECTION)
        settle()
        for (steps in listOf(1, -300)) {
            sut.onStep(TypedField.CORRECTION, steps)
            settle()
            assertThat(state.correction).isWithin(1e-9).of(if (steps > 0) 5.0 else -5.0)
        }
    }

    @Test
    fun `without a step of the pump plus and minus leave a dose as it is`() {
        openWithMeal()
        sut.onType(TypedField.CORRECTION, "1")
        sut.onLeave(TypedField.CORRECTION)
        testPumpPlugin.pumpDescription = PumpDescription().also { it.bolusStep = 0.0 }
        pass(6_000)
        sut.onStep(TypedField.CORRECTION, 1)
        pass(0)
        assertThat(state.correction).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `a cancel in the same moment after the answer to the advisor drops nothing`() {
        askAdvisor()
        advisorQuestions.single().run {
            answer {
                onYes()
                onCancel()
            }
        }
        settle()
        answer { confirmations.single().onOk() }
        settle()
        assertThat(executor.committed).hasSize(1)
        assertThat(executor.discarded).isEmpty()
        assertThat(messages).isEmpty()
    }

    @Test
    fun `whatever comes between the OK and the commit, there is one dose or one refusal`() {
        val between = listOf<() -> Unit>({ answer { confirmations.single().onOk() } }, { answer { confirmations.single().onCancel() } }, { sut.onHidden(); sut.onShown() }, { sut.giveUp() }, { tap() }, { close() })
        for (drops in listOf(false, true)) for (what in between) {
            dialogs.clear()
            executor.asked.clear()
            executor.discarded.clear()
            executor.committed.clear()
            onBoard(bolus = 0.0, carbs = 0.0)
            askToGive()
            val slow = CompletableDeferred<Unit>()
            whileReading = { slow.await() }
            answer { confirmations.single().onOk() }
            assertThat(state.isLocked).isTrue()
            if (drops) onBoard(bolus = 2.0, carbs = 0.0)
            what()
            pass(0)
            assertThat(sut.phase.value).isInstanceOf(DoseFlow.Phase.Giving::class.java)
            assertThat(executor.committed).isEmpty()
            slow.complete(Unit)
            whileReading = {}
            settle()
            answer { confirmations.single().onOk() }
            settle()

            assertThat(executor.committed).hasSize(if (drops) 0 else 1)
            assertThat(messages).hasSize(if (drops) 1 else 0)
            if (sut.viewModelScope.isActive) sut.onRead()
            assertThat(sut.told.value).isEmpty()
        }
    }

    /** As when it is left for good. What it has to tell then goes to the screen that comes. */
    private fun close() = ViewModelStore().run {
        put("calculator", sut)
        clear()
    }

    @Test
    fun `a look at the OK that does not end gives nothing`() {
        askToGive()
        whileReading = { awaitCancellation() }
        answer { confirmations.single().onOk() }
        pass(9_000)
        assertThat(messages).isEmpty()
        whileReading = {}
        pass(2_000)

        assertRefused(baseText.gs(CoreUiStrings.clientcontrol_fail_internal))
    }

    @Test
    fun `an OK whose look outlasts the prepared dose gives nothing`() {
        askToGive()
        pass(SmbPause.MAX_DURATION.inWholeMilliseconds - 3_000)
        whileReading = { awaitCancellation() }
        answer { confirmations.single().onOk() }
        pass(3_000)
        whileReading = {}
        settle()

        assertRefused(baseText.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus))
    }

    @Test
    fun `a failure of the pump or the queue at once is unclear, never nothing`() {
        for (why in listOf(baseText.gs(CoreUiStrings.treatmentdeliveryerror) + "\nOccluded", baseText.gs(CoreUiStrings.bolus_cancelled_no_insulin, "Import"), "A text nobody thought of", null))
            messagesOfOkFor(ActionProgress.Rejected(FailureReason.ExecutionFailed, why))
        messagesOfOkFor(ActionProgress.Rejected(FailureReason.NotReachable))
    }

    @Test
    fun `turning the phone during the confirmation drops the dose and frees the button`() {
        openWithMeal()
        tap()
        settle()

        sut.onHidden()
        sut.onShown()
        settle()
        assertThat(executor.discarded).containsExactly(1L)
        answer { confirmations.single().onOk() }
        settle()
        assertThat(executor.committed).isEmpty()
        assertThat(messages).containsExactly(notGiven(baseText.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus)))

        tap()
        settle()
        assertThat(executor.asked).hasSize(2)
    }

    @Test
    fun `turning the phone before the master answers shows no confirmation`() {
        openWithMeal()
        val answer = CompletableDeferred<ActionProgress>()
        executor.onPrepare = { answer.await() }
        tap()

        sut.onHidden()
        sut.onShown()
        answer.complete(ActionProgress.Prepared(7, emptyList()))
        settle()

        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).containsExactly(7L)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `the button waits after the phone was turned`() {
        openWithMeal()
        sut.onHidden()
        sut.onShown()

        tap()
        pass(CalculatorViewModel.SETTLE_MS)
        assertThat(executor.asked).isEmpty()
        tap()

        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a dose that changes by itself is highlighted and not given by a tap meant for the old one`() {
        openWithMeal()
        onBoard(bolus = 2.0, carbs = 0.0)
        boluses.tryEmit(emptyList())
        pass(0)

        assertThat(state.dose).isWithin(0.001).of(4.0)
        assertThat(state.highlighted).isTrue()
        tap()
        assertThat(executor.asked).isEmpty()

        pass(CalculatorViewModel.SETTLE_MS)
        assertThat(state.highlighted).isFalse()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a dose the user changes can be given at once`() {
        openWithMeal()
        sut.onAddCarbs(10)
        pass(0)
        assertThat(state.highlighted).isFalse()
        tap()

        assertThat(executor.asked.single().carbs).isEqualTo(70)
    }

    @Test
    fun `without a pump the dose is only recorded, once, and never sent`() {
        openWithMeal()
        pumpRefuses("Pump disconnected")
        pass(6_000)
        assertThat(state.recordOnly).isTrue()

        tap()
        tap()
        settle()
        val asked = sut.phase.value as DoseFlow.Phase.ConfirmingRecord
        assertThat(asked.lines.map { it.role }).containsExactly(ConfirmationRole.BOLUS, ConfirmationRole.CARBS, ConfirmationRole.WARNING)
        sut.onRecordConfirmed(asked)
        sut.onRecordConfirmed(asked)
        settle()

        assertThat(executor.asked).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
        runBlocking {
            verify(persistenceLayer, times(1)).insertOrUpdateBolus(any(), any(), any(), anyOrNull())
            verify(persistenceLayer, times(1)).insertOrUpdateCarbs(any(), any(), any(), anyOrNull())
        }
    }

    @Test
    fun `a cancelled record is not kept, and the entries stay`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        tap()
        settle()
        sut.onRecordCancelled(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        settle()

        assertThat(state.carbs).isEqualTo(60)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        runBlocking { verify(persistenceLayer, never()).insertOrUpdateBolus(any(), any(), any(), anyOrNull()) }
    }

    @Test
    fun `another dose than the confirmed one is not recorded`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        tap()
        settle()
        onBoard(bolus = 2.0, carbs = 0.0)
        refusedAtOk()
    }

    @Test
    fun `nothing is recorded when the pump is back at the OK`() {
        askToRecord()
        pumpRefuses(null)
        refusedAtOk()
    }

    @Test
    fun `nothing is recorded when the profile is gone at the OK`() {
        askToRecord()
        runBlocking { whenever(profileFunction.getProfile()).thenReturn(null) }
        refusedAtOk()
    }

    private fun askToRecord(): DoseFlow.Phase.ConfirmingRecord {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        tap()
        settle()
        return sut.phase.value as DoseFlow.Phase.ConfirmingRecord
    }

    /** Before the next look, so only the OK itself can notice. */
    private fun refusedAtOk() {
        sut.onRecordConfirmed(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        pass(0)
        assertThat(state.isLocked).isTrue()
        // Or the second tap of a double tap would close it unread.
        pass(DoseFlow.DOUBLE_TAP_MS - 1)
        assertThat(messages).isEmpty()
        pass(1)

        assertThat(messages).containsExactly(notGiven(CHANGED))
        assertThat(state.isLocked).isFalse()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        runBlocking { verify(persistenceLayer, never()).insertOrUpdateBolus(any(), any(), any(), anyOrNull()) }
    }

    @Test
    fun `the question to record closes like the other one`() {
        assertThat(askToRecord().closeAt.elapsedNow()).isIn(Range.closed(-SmbPause.MAX_DURATION, -SmbPause.MAX_DURATION + 1.minutes))
    }

    private fun assertNotRecorded(why: String) {
        assertThat(messages).containsExactly(notGiven(why))
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        runBlocking { verify(persistenceLayer, never()).insertOrUpdateBolus(any(), any(), any(), anyOrNull()) }
    }

    @Test
    fun `a look at the OK to record that does not end is told, and the button works again`() {
        val asked = askToRecord()
        whileReading = { awaitCancellation() }
        sut.onRecordConfirmed(asked)
        pass(9_000)
        assertThat(messages).isEmpty()
        whileReading = {}
        pass(2_000)
        assertNotRecorded(baseText.gs(CoreUiStrings.clientcontrol_fail_internal))
    }

    @Test
    fun `an OK to record that comes too late records nothing`() {
        val asked = askToRecord()
        pass(SmbPause.MAX_DURATION.inWholeMilliseconds)
        sut.onRecordConfirmed(asked)
        settle()
        assertNotRecorded(baseText.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus))
    }

    private fun closing(): Pair<() -> Int, CalculatorCallbacks> {
        val screen = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        screen.lifecycle.currentState = Lifecycle.State.RESUMED
        var closed = 0
        return { closed } to sut.callbacks(screen.lifecycle) { closed++ }
    }

    @Test
    fun `the way out waits for what the user said OK to`() {
        for (record in listOf(false, true)) {
            dialogs.clear()
            pumpRefuses(null)
            val asked = if (record) askToRecord() else null
            if (!record) askToGive()
            val (closed, callbacks) = closing()
            val slow = CompletableDeferred<Unit>()
            whileReading = { slow.await() }
            if (asked != null) sut.onRecordConfirmed(asked) else answer { confirmations.single().onOk() }
            callbacks.onClose()
            assertThat(closed()).isEqualTo(0)
            onBoard(bolus = 2.0, carbs = 0.0)
            slow.complete(Unit)
            whileReading = {}
            settle()
            assertThat(messages).hasSize(1)
            assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
            callbacks.onClose()
            assertThat(closed()).isEqualTo(1)
            onBoard(bolus = 0.0, carbs = 0.0)
        }
    }

    @Test
    fun `all but the executor runs on the main thread`() {
        val read = mutableListOf<Boolean>()
        whileReading = { read += isBesideMain }
        whileCalculating = { read += isBesideMain }
        askAdvisor()
        answer { advisorQuestions.single().onNo() }
        settle()
        val ofExecutor = mutableListOf<Boolean>()
        executor.beforeCommitAnswers = { ofExecutor += isBesideMain }
        answer { confirmations.single().onOk() }
        settle()
        assertThat(ofExecutor).containsExactly(true)

        dialogs.clear()
        val asked = askToRecord()
        sut.onRecordConfirmed(asked)
        settle()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
        assertThat(read).isNotEmpty()
        assertThat(read).doesNotContain(true)
    }

    @Test
    fun `the way out works beside every question and takes it along, and none goes to the bus`() {
        for (advisor in listOf(false, true)) {
            dialogs.clear()
            executor.asked.clear()
            executor.discarded.clear()
            if (advisor) askAdvisor() else askToGive()
            val (closed, callbacks) = closing()
            callbacks.onClose()
            settle()

            assertThat(closed()).isEqualTo(1)
            assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
            assertThat(executor.discarded).containsExactly(1L)
            assertThat(dialogs.filterIsInstance<EventShowDialog>()).isEmpty()
        }
    }

    @Test
    fun `a record that breaks off is told`() {
        val asked = askToRecord()
        runBlocking { whenever(persistenceLayer.insertOrUpdateBolus(any(), any(), any(), anyOrNull())).thenThrow(IllegalStateException("database closed")) }
        sut.onRecordConfirmed(asked)
        settle()

        assertThat(messages).containsExactly(RECORD_UNCLEAR)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Confirmed)
    }

    @Test
    fun `an OK to record counts also when the phone is turned at once`() {
        val asked = askToRecord()
        val slow = CompletableDeferred<Unit>()
        whileReading = { slow.await() }
        sut.onRecordConfirmed(asked)
        sut.onHidden()
        assertThat(sut.phase.value).isInstanceOf(DoseFlow.Phase.Giving::class.java)
        sut.onRecordConfirmed(asked)
        slow.complete(Unit)
        settle()

        runBlocking { verify(persistenceLayer, times(1)).insertOrUpdateBolus(any(), any(), any(), anyOrNull()) }
    }

    @Test
    fun `a pump that comes back is given the dose, although it was away at opening`() {
        pumpRefuses("Pump disconnected")
        openWithMeal()
        pumpRefuses(null)
        pass(6_000)

        assertThat(state.recordOnly).isFalse()
        tap()
        assertThat(executor.asked).hasSize(1)
    }

    @Test
    fun `a pump that went away since the last look is seen at the tap`() {
        openWithMeal()
        pumpRefuses("Pump disconnected")

        tap()
        settle()

        assertThat(executor.asked).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        assertThat(state.recordOnly).isTrue()
    }

    private fun line(text: String) = ConfirmationLine(ConfirmationRole.NORMAL, text)

    private fun detail(insulin: Double, carbs: Int) = EventData.WizardDetail(
        totalInsulin = insulin, unclampedInsulin = insulin, carbs = carbs, insulinFromBG = 0.0, insulinFromTrend = 0.0, insulinFromCOB = 0.0, insulinFromCarbs = insulin,
        insulinFromBolusIOB = 0.0, insulinFromBasalIOB = 0.0, includeBolusIOB = true, includeBasalIOB = true, percentageCorrection = 100, cob = 0.0, tempTargetLabel = null,
        ic = 10.0, sens = 50.0
    )

    @Test
    fun `the way out gives up the dose when it is pressed, and nothing is asked for on the way`() {
        openWithMeal()
        val screen = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        screen.lifecycle.currentState = Lifecycle.State.RESUMED
        var closed = 0
        val callbacks = sut.callbacks(screen.lifecycle) { closed++ }
        callbacks.onDose(state)
        pass(DoseFlow.DOUBLE_TAP_MS - 40)
        callbacks.onClose()
        assertThat(closed).isEqualTo(1)
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)

        // The screen still goes out.
        screen.lifecycle.currentState = Lifecycle.State.STARTED
        callbacks.onDose(state)
        settle()
        assertThat(confirmations).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `a tap right after the keyboard has moved the button does nothing, and one before it counts`() {
        openWithMeal()
        sut.onLaidOut()
        tap()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
        settle()
        tap()
        sut.onLaidOut()
        settle()
        assertThat(confirmations).hasSize(1)
    }
}
