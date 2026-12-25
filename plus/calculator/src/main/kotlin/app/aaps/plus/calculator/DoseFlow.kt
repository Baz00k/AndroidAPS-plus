package app.aaps.plus.calculator

import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.core.interfaces.bolus.WizardExecutor
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.queue.SmbPause
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventShowDialog
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.clientcontrol.failText
import app.aaps.core.ui.compose.icons.IcCalculator
import app.aaps.ui.compose.wizardDialog.showWizardBolusConfirmation
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * The way of one calculator's doses from the tap to the executor. Every step moves [phase] on atomically from the very phase it
 * belongs to, so a second tap, a late answer or an old confirmation finds another phase and does nothing.
 */
@Inject
class DoseFlow(
    private val executor: WizardExecutor,
    private val automation: Automation,
    private val rxBus: RxBus,
    private val rh: TextResolver,
    private val texts: ResourceHelper,
    private val appScope: CoroutineScope
) {

    sealed interface Phase {

        /** Only now a tap counts. */
        data object Open : Phase
        class Preparing : Phase
        class Confirming(val id: Long) : Phase
        class ConfirmingRecord(val lines: List<ConfirmationLine>) : Phase

        /** The user said OK. The calculator closes, and nothing can be given from it any more. */
        data object Confirmed : Phase
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Open)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** Takes the button for one tap. Null while another one has it. */
    fun begin(): Phase.Preparing? = Phase.Preparing().takeIf { _phase.compareAndSet(Phase.Open, it) }

    fun release(tap: Phase.Preparing) {
        _phase.compareAndSet(tap, Phase.Open)
    }

    fun prepare(tap: Phase.Preparing, inputs: MasterActionExecutor.WizardInputs) {
        val label = rh.gs(CoreUiStrings.clientcontrol_action_deliver_bolus)
        val closeAt = TimeSource.Monotonic.markNow() + SmbPause.MAX_DURATION
        appScope.launch {
            val doubleTap = launch { delay(DOUBLE_TAP_MS) }
            val answer = try {
                executor.prepare(WizardExecutor.WizardSource.Manual(inputs), label)
            } catch (_: Exception) {
                // A time-out inside is a cancellation too, but not ours.
                ensureActive()
                null
            }
            doubleTap.join()
            if (answer is ActionProgress.Prepared) confirm(tap, answer, label, closeAt)
            else {
                release(tap)
                answer?.refusal()?.let(::tell) ?: tellFailure()
            }
        }
    }

    private fun confirm(tap: Phase.Preparing, prepared: ActionProgress.Prepared, label: String, closeAt: TimeSource.Monotonic.ValueTimeMark) {
        val confirming = Phase.Confirming(prepared.id)
        if (!_phase.compareAndSet(tap, confirming)) return executor.discard(prepared.id)
        showWizardBolusConfirmation(
            rxBus, rh, rh.gs(CoreUiStrings.boluswizard), IcCalculator, prepared.advisorApplies, prepared.lines, prepared.advisorLines,
            closeAt = closeAt,
            onCancel = {
                _phase.compareAndSet(confirming, Phase.Open)
                executor.discard(prepared.id)
            }
        ) { asAdvisor ->
            if (_phase.compareAndSet(confirming, Phase.Confirmed)) appScope.launch { commit(prepared, asAdvisor, label) }
            else tell(rh.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus))
        }
    }

    private suspend fun commit(prepared: ActionProgress.Prepared, asAdvisor: Boolean, label: String) {
        val result = try {
            executor.commit(prepared.id, asAdvisor, Sources.WizardDialog, label)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // The dose may have reached the queue already.
            return tell(texts.gs(R.string.calculator_unclear))
        }
        if (result == ActionProgress.Applied) {
            val detail = prepared.wizardDetail
            if ((detail?.totalInsulin ?: 0.0) > 0.0) automation.removeAutomationEventBolusReminder()
            // "Correct now, eat later" has just set a reminder to eat.
            if (!asAdvisor && (detail?.carbs ?: 0) > 0) automation.removeAutomationEventEatReminder()
        } else result.refusal()?.let(::tell)
    }

    fun confirmRecord(tap: Phase.Preparing, lines: List<ConfirmationLine>) {
        _phase.compareAndSet(tap, Phase.ConfirmingRecord(lines))
    }

    /** True once, for the caller to record. */
    fun recordConfirmed(asked: Phase.ConfirmingRecord): Boolean = _phase.compareAndSet(asked, Phase.Confirmed)

    fun recordCancelled(asked: Phase.ConfirmingRecord) {
        _phase.compareAndSet(asked, Phase.Open)
    }

    /**
     * The screen was left, turned or stopped. Upstream's dialog host drops an open confirmation then without a word, so nobody
     * else would free the button and the prepared dose.
     */
    fun abandon() {
        val phase = _phase.value
        if (phase == Phase.Confirmed || !_phase.compareAndSet(phase, Phase.Open)) return
        if (phase is Phase.Confirming) executor.discard(phase.id)
    }

    fun tell(message: String) = rxBus.send(EventShowDialog.Ok(title = rh.gs(CoreUiStrings.boluswizard), message = message))

    /** Only for before the commit: nothing was given. */
    fun tellFailure() = tell(rh.gs(CoreUiStrings.clientcontrol_fail_internal))

    private fun ActionProgress.refusal(): String? = when (this) {
        is ActionProgress.Rejected    -> detail ?: rh.gs(reason.failText())
        is ActionProgress.Unconfirmed -> texts.gs(R.string.calculator_unclear)
        else                          -> null
    }

    companion object {

        /**
         * With the keyboard open, OK of the confirmation appears under the finger that tapped the button. The confirmation waits
         * until the second tap of a double tap is over, or that one would give the dose unread.
         */
        const val DOUBLE_TAP_MS = 700L
    }
}
