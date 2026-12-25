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
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.utils.Round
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
import kotlin.time.TimeMark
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
        class Preparing internal constructor(internal val record: Boolean) : Phase
        class Confirming(val id: Long) : Phase
        class ConfirmingRecord internal constructor(val lines: List<ConfirmationLine>, val offer: Offer, internal val preview: Preview) : Phase {

            /** As long as the other confirmation. */
            val closeAt: TimeMark = TimeSource.Monotonic.markNow() + SmbPause.MAX_DURATION
        }

        /** The user said OK to the record. It is written or refused aloud, also when the screen is left. */
        class Recording : Phase

        /** The user said OK. The calculator closes, and nothing can be given from it any more. */
        data object Confirmed : Phase
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Open)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** Takes the button for one tap, for a dose or only its [record]. Null while another one has it. */
    fun begin(record: Boolean): Phase.Preparing? = Phase.Preparing(record).takeIf { _phase.compareAndSet(Phase.Open, it) }

    fun holds(tap: Phase.Preparing): Boolean = _phase.value == tap

    /** False when the tap was given up before, so there is nothing to tell any more. */
    fun release(tap: Phase.Preparing): Boolean = _phase.compareAndSet(tap, Phase.Open)

    /** An entry was changed after the tap, so the dose on its way is no longer the one on the screen. */
    fun dropPreparing() {
        (_phase.value as? Phase.Preparing)?.let(::release)
    }

    /**
     * [dose] is what the button said. When the master makes something else of [inputs], that is dropped and [onOtherDose] is called.
     * The same answer to the same tap again is shown: the confirmation has the true amounts, and nothing would ever be given else.
     */
    fun prepare(tap: Phase.Preparing, inputs: MasterActionExecutor.WizardInputs, dose: Double, onOtherDose: suspend () -> Unit) {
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
            val other = (answer as? ActionProgress.Prepared)?.wizardDetail?.takeIf { it.differsFrom(inputs, dose) }?.let { Difference(inputs, dose, it.given, it.carbs, it.carbTimeMinutes, it.eCarbsGrams, it.eCarbsDelayMinutes, it.eCarbsDurationHours) }
            val before = lastOther
            // What a given up tap found was never shown.
            if (holds(tap)) lastOther = other
            when {
                answer !is ActionProgress.Prepared  -> if (release(tap)) (answer as? ActionProgress.Rejected)?.let { tell(it.text()) } ?: tellFailure()

                other != null && other != before    -> {
                    executor.discard(answer.id)
                    if (holds(tap)) onOtherDose()
                    release(tap)
                }

                else                                -> confirm(tap, answer, label, closeAt)
            }
        }
    }

    private data class Difference(
        val inputs: MasterActionExecutor.WizardInputs,
        val asked: Double,
        val given: Double,
        val carbs: Int,
        val carbTime: Int,
        val eCarbs: Int,
        val eCarbsDelay: Int,
        val eCarbsDuration: Int
    )

    @Volatile private var lastOther: Difference? = null

    /** What the master will give. Below 0 it gives nothing. */
    private val EventData.WizardDetail.given: Double get() = unclampedInsulin.coerceAtLeast(0.0)

    private fun EventData.WizardDetail.differsFrom(inputs: MasterActionExecutor.WizardInputs, dose: Double): Boolean =
        Round.isMoreThanRounding(dose, given, bolusStep.takeIf { it > 0 } ?: LEAST_STEP) || carbs != inputs.carbs || eCarbsGrams != inputs.eCarbsGrams ||
            eCarbsDelayMinutes != inputs.eCarbsDelayMinutes || eCarbsDurationHours != inputs.eCarbsDurationHours || carbTimeMinutes != inputs.carbTime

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
        } else tell(if (result is ActionProgress.Rejected) result.text() else texts.gs(R.string.calculator_unclear))
    }

    internal fun confirmRecord(tap: Phase.Preparing, lines: List<ConfirmationLine>, offer: Offer, preview: Preview) {
        _phase.compareAndSet(tap, Phase.ConfirmingRecord(lines, offer, preview))
    }

    /** [check] reads everything again and hands back what writes the record, or null when that is no longer what was [asked]. */
    fun record(asked: Phase.ConfirmingRecord, check: suspend () -> (suspend () -> Unit)?) {
        val recording = Phase.Recording()
        if (!_phase.compareAndSet(asked, recording)) return
        appScope.launch {
            val write = try {
                check()
            } catch (_: Exception) {
                ensureActive()
                _phase.value = Phase.Open
                return@launch tellFailure()
            }
            if (write == null) {
                _phase.value = Phase.Open
                return@launch tell(texts.gs(R.string.calculator_changed_meanwhile))
            }
            _phase.value = Phase.Confirmed
            try {
                write()
            } catch (_: Exception) {
                ensureActive()
                tell(texts.gs(R.string.calculator_record_unclear))
            }
        }
    }

    fun recordCancelled(asked: Phase.ConfirmingRecord) {
        _phase.compareAndSet(asked, Phase.Open)
    }

    /**
     * The screen was left, turned or stopped. Upstream's dialog host drops an open confirmation then without a word, so nobody
     * else would free the button and the prepared dose. The answer is what to tell the user.
     */
    fun abandon(): Notice.Dropped? {
        lastOther = null
        val phase = _phase.value
        if (phase == Phase.Confirmed || phase is Phase.Recording || !_phase.compareAndSet(phase, Phase.Open)) return null
        if (phase is Phase.Confirming) executor.discard(phase.id)
        return if (phase == Phase.Open) null else Notice.Dropped(record = phase is Phase.ConfirmingRecord || phase is Phase.Preparing && phase.record)
    }

    fun tell(message: String) = rxBus.send(EventShowDialog.Ok(title = rh.gs(CoreUiStrings.boluswizard), message = message))

    /** Only for before the commit: nothing was given. */
    fun tellFailure() = tell(rh.gs(CoreUiStrings.clientcontrol_fail_internal))

    private fun ActionProgress.Rejected.text(): String = detail ?: rh.gs(reason.failText())

    companion object {

        /**
         * With the keyboard open, OK of the confirmation appears under the finger that tapped the button. The confirmation waits
         * until the second tap of a double tap is over, or that one would give the dose unread.
         */
        const val DOUBLE_TAP_MS = 700L

        /** In units, for a master that does not tell its own. */
        private const val LEAST_STEP = 0.001
    }
}
