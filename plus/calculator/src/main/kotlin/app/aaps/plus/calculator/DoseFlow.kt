package app.aaps.plus.calculator

import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.core.interfaces.bolus.WizardExecutor
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.queue.SmbPause
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventShowDialog
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.objects.runningMode.PumpCommandGate
import app.aaps.core.objects.runningMode.RunningModeGuard
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.clientcontrol.failText
import app.aaps.core.ui.compose.icons.IcCalculator
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The way of one calculator's doses from the tap to the executor. Every step moves [phase] on atomically from the very phase it
 * belongs to, so a second tap, a late answer or an old confirmation finds another phase and does nothing.
 *
 * All of it runs on the main thread, as the screen does: between a step and its dialog nobody can leave. Only the executor and
 * what writes a record run elsewhere, in [appScope], which the closed screen does not end.
 */
@Inject
class DoseFlow(
    private val executor: WizardExecutor,
    private val runningModeGuard: RunningModeGuard,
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

        /** One of upstream's dialogs stands over the screen. */
        class Confirming(internal val id: Long) : Phase

        /** The bolus advisor has its answer, and the confirmation is about to come. Nothing stands over the screen. */
        class Answered(internal val id: Long) : Phase
        class ConfirmingRecord internal constructor(val lines: List<ConfirmationLine>, val closeAt: TimeMark, internal val asker: Asker, internal val write: suspend () -> Unit) : Phase

        /** The user said OK. The dose or record is looked at again, then given or written, or refused aloud, also when the screen is left. */
        class Giving : Phase

        /** Given or recorded, or nobody knows. The calculator closes, and nothing can be given from it any more. */
        data object Confirmed : Phase
    }

    /** What the dose was tapped on. */
    internal interface Asker {

        suspend fun onOtherDose()

        /** Reads everything again and says why the dose no longer holds, or null. */
        suspend fun refusal(): String?
        fun onRefused()
        fun onRanOut()
    }

    internal var clock: TimeSource = TimeSource.Monotonic

    private val _told = MutableStateFlow<List<String>>(emptyList())

    /** The screen shows them one by one. Upstream's bus loses what is sent while the phone is turned, locked or on its home screen. */
    val told: StateFlow<List<String>> = _told.asStateFlow()
    private var isGone = false

    private val _phase = MutableStateFlow<Phase>(Phase.Open)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** Takes the button for one tap, for a dose or only its [record]. Null while another one has it. */
    fun begin(record: Boolean): Phase.Preparing? = Phase.Preparing(record).takeIf { _phase.compareAndSet(Phase.Open, it) }

    fun holds(tap: Phase.Preparing): Boolean = _phase.value == tap

    /** False when the tap was given up before, so there is nothing to tell any more. */
    fun release(tap: Phase.Preparing): Boolean = _phase.compareAndSet(tap, Phase.Open)

    /** An entry was changed after the tap, so the dose on its way is no longer the one on the screen. The answer is what to tell the user. */
    fun dropPreparing(): Notice.Dropped? = when (val phase = _phase.value) {
        is Phase.Preparing -> null.also { release(phase) }
        is Phase.Answered  -> abandon()
        else               -> null
    }

    /**
     * [dose] is what the button said. When the master makes something else of [inputs], that is dropped and [asker] is told.
     * The same answer to the same tap again is shown: the confirmation has the true amounts, and nothing would ever be given else.
     */
    internal fun prepare(tap: Phase.Preparing, inputs: MasterActionExecutor.WizardInputs, dose: Double, asker: Asker) {
        val label = rh.gs(CoreUiStrings.clientcontrol_action_deliver_bolus)
        val closeAt = clock.markNow() + SmbPause.MAX_DURATION
        onMain {
            val doubleTap = launch { delay(DOUBLE_TAP_MS) }
            val answer = try {
                away { executor.prepare(WizardExecutor.WizardSource.Manual(inputs), label) }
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
                answer !is ActionProgress.Prepared  -> if (release(tap)) (answer as? ActionProgress.Rejected)?.let { tell(notGiven(it.text())) } ?: tellFailure()

                other != null && other != before    -> {
                    executor.discard(answer.id)
                    if (holds(tap)) asker.onOtherDose()
                    release(tap)
                }

                else                                -> confirm(tap, Pending(answer, label, closeAt, asker))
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

    private var lastOther: Difference? = null

    /** What the master will give. Below 0 it gives nothing. */
    private val EventData.WizardDetail.given: Double get() = unclampedInsulin.coerceAtLeast(0.0)

    private fun EventData.WizardDetail.differsFrom(inputs: MasterActionExecutor.WizardInputs, dose: Double): Boolean =
        Round.isMoreThanRounding(dose, given, bolusStep.takeIf { it > 0 } ?: LEAST_STEP) || carbs != inputs.carbs || eCarbsGrams != inputs.eCarbsGrams ||
            eCarbsDelayMinutes != inputs.eCarbsDelayMinutes || eCarbsDurationHours != inputs.eCarbsDurationHours || carbTimeMinutes != inputs.carbTime

    private class Pending(val prepared: ActionProgress.Prepared, val label: String, val closeAt: TimeMark, val asker: Asker) {

        val id: Long get() = prepared.id
        var isAnswered = false
    }

    private fun confirm(tap: Phase.Preparing, pending: Pending) {
        val confirming = Phase.Confirming(pending.id)
        if (!_phase.compareAndSet(tap, confirming)) return executor.discard(pending.id)
        if (pending.prepared.advisorApplies) rxBus.send(
            EventShowDialog.YesNoCancel(
                title = rh.gs(CoreUiStrings.bolus_advisor), message = rh.gs(CoreUiStrings.bolus_advisor_message),
                onYes = { onAdvisorAnswered(confirming, pending, asAdvisor = true) },
                onNo = { onAdvisorAnswered(confirming, pending, asAdvisor = false) },
                onCancel = { onCancelled(confirming, pending) }
            )
        )
        else askForOk(confirming, pending, asAdvisor = false)
    }

    /** OK of the confirmation comes to lie under the finger that said "Yes", as after the dose button. */
    private fun onAdvisorAnswered(question: Phase.Confirming, pending: Pending, asAdvisor: Boolean) {
        val answered = Phase.Answered(pending.id)
        if (!_phase.compareAndSet(question, answered)) return
        onMain {
            delay(DOUBLE_TAP_MS)
            val confirming = Phase.Confirming(pending.id)
            if (_phase.compareAndSet(answered, confirming)) askForOk(confirming, pending, asAdvisor)
        }
    }

    /** Upstream's `showWizardBolusConfirmation()`, which cannot wait between its two dialogs. */
    private fun askForOk(confirming: Phase.Confirming, pending: Pending, asAdvisor: Boolean) {
        if (pending.closeAt.hasPassedNow()) {
            onCancelled(confirming, pending)
            return tell(notGiven(rh.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus)))
        }
        val lines = if (asAdvisor) pending.prepared.advisorLines else pending.prepared.lines
        rxBus.send(
            EventShowDialog.OkCancel(
                title = rh.gs(CoreUiStrings.boluswizard), message = "", confirmationLines = lines, icon = IcCalculator, closeAt = pending.closeAt,
                onOk = { onOk(confirming, pending, asAdvisor) },
                onCancel = { onCancelled(confirming, pending) }
            )
        )
    }

    /** The dialog host calls this also when nobody has answered in time. */
    private fun onCancelled(confirming: Phase.Confirming, pending: Pending) {
        if (_phase.compareAndSet(confirming, Phase.Open) && pending.closeAt.hasPassedNow()) pending.asker.onRanOut()
        executor.discard(pending.id)
    }

    private fun onOk(confirming: Phase.Confirming, pending: Pending, asAdvisor: Boolean) {
        if (pending.isAnswered) return
        pending.isAnswered = true
        if (_phase.compareAndSet(confirming, Phase.Giving())) end(pending.closeAt, pending.asker, drop = { executor.discard(pending.id) }) { give(pending, asAdvisor) }
        // The screen was turned or left under the finger.
        else tell(notGiven(rh.gs(CoreUiStrings.clientcontrol_fail_no_pending_bolus)))
    }

    private sealed interface End {

        class Done(val then: () -> Unit = {}) : End
        class Refused(val why: String) : End
        class Unclear(val message: String) : End
    }

    /** [Phase.Giving] belongs to this alone: nothing else ends it, so there is one dose or record, or one refusal. */
    private fun end(closeAt: TimeMark, asker: Asker, drop: () -> Unit = {}, act: suspend () -> End) = onMain {
        // The second tap of a double tap on OK would close a message unread.
        val doubleTap = launch { delay(DOUBLE_TAP_MS) }
        val refusal = try {
            withTimeout(minOf(LONGEST_LOOK, -closeAt.elapsedNow())) { asker.refusal() }
        } catch (_: Exception) {
            ensureActive()
            rh.gs(if (closeAt.hasPassedNow()) CoreUiStrings.clientcontrol_fail_no_pending_bolus else CoreUiStrings.clientcontrol_fail_internal)
        }
        if (refusal != null) drop()
        when (val end = refusal?.let(End::Refused) ?: act()) {
            is End.Done    -> {
                _phase.value = Phase.Confirmed
                end.then()
            }

            is End.Refused -> {
                doubleTap.join()
                tell(notGiven(end.why))
                _phase.value = Phase.Open
                asker.onRefused()
            }

            is End.Unclear -> {
                doubleTap.join()
                tell(end.message)
                _phase.value = Phase.Confirmed
            }
        }
    }

    private suspend fun give(pending: Pending, asAdvisor: Boolean): End {
        val result = try {
            away { executor.commit(pending.id, asAdvisor, Sources.WizardDialog, pending.label) }
        } catch (_: Exception) {
            // The dose may have reached the queue already.
            currentCoroutineContext().ensureActive()
            null
        }
        return when {
            result is ActionProgress.Rejected && isBeforeThePump(result, pending) -> End.Refused(result.text())
            result != ActionProgress.Applied                                      -> End.Unclear(texts.gs(R.string.calculator_unclear))

            else                                                                  -> End.Done {
                val detail = pending.prepared.wizardDetail
                if ((detail?.totalInsulin ?: 0.0) > 0.0) automation.removeAutomationEventBolusReminder()
                // "Correct now, eat later" has just set a reminder to eat.
                if (!asAdvisor && (detail?.carbs ?: 0) > 0) automation.removeAutomationEventEatReminder()
            }
        }
    }

    private fun notGiven(reason: String): String = texts.gs(R.string.calculator_not_given, reason)

    /**
     * Whether surely nothing was given or recorded. A failure comes with no more than a text, so only what is known counts: the
     * words of the guard that stands before the queue. Later carbs go with the insulin and are refused with it; carbs without
     * insulin pass no guard and are recorded on two ways.
     */
    private suspend fun isBeforeThePump(rejected: ActionProgress.Rejected, pending: Pending): Boolean = when (rejected.reason) {
        FailureReason.NoPendingBolus  -> true

        FailureReason.ExecutionFailed -> try {
            val hasInsulin = (pending.prepared.wizardDetail?.given ?: 0.0) > 0
            hasInsulin && rejected.detail != null && rejected.detail == runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }

        else                          -> false
    }

    internal fun confirmRecord(tap: Phase.Preparing, lines: List<ConfirmationLine>, asker: Asker, write: suspend () -> Unit) {
        _phase.compareAndSet(tap, Phase.ConfirmingRecord(lines, closeAt = clock.markNow() + SmbPause.MAX_DURATION, asker, write))
    }

    fun record(asked: Phase.ConfirmingRecord) {
        if (_phase.compareAndSet(asked, Phase.Giving())) end(asked.closeAt, asked.asker) {
            try {
                away { asked.write() }
                End.Done()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                End.Unclear(texts.gs(R.string.calculator_record_unclear))
            }
        }
    }

    /** The dialog calls this also when nobody has answered in time. */
    fun recordCancelled(asked: Phase.ConfirmingRecord) {
        if (_phase.compareAndSet(asked, Phase.Open) && asked.closeAt.hasPassedNow()) asked.asker.onRanOut()
    }

    private fun onMain(block: suspend CoroutineScope.() -> Unit) = appScope.launch(Dispatchers.Main.immediate, block = block)

    private suspend fun <T> away(block: suspend () -> T): T = withContext(appScope.coroutineContext.minusKey(Job)) { block() }

    /**
     * The screen was left, turned or stopped. Upstream's dialog host drops an open confirmation then without a word, so nobody
     * else would free the button and the prepared dose. The answer is what to tell the user.
     */
    fun abandon(): Notice.Dropped? {
        lastOther = null
        val phase = _phase.value
        if (phase == Phase.Confirmed || phase is Phase.Giving || !_phase.compareAndSet(phase, Phase.Open)) return null
        ((phase as? Phase.Confirming)?.id ?: (phase as? Phase.Answered)?.id)?.let(executor::discard)
        return if (phase == Phase.Open) null else Notice.Dropped(record = phase is Phase.ConfirmingRecord || phase is Phase.Preparing && phase.record)
    }

    fun tell(message: String) {
        if (isGone) send(message) else _told.value += message
    }

    fun onRead() {
        _told.value = _told.value.drop(1)
    }

    /** The screen is gone for good, so what it has not shown goes to the one that comes. */
    fun onGone() {
        isGone = true
        _told.value.forEach(::send)
        _told.value = emptyList()
    }

    private fun send(message: String) = rxBus.send(EventShowDialog.Ok(title = rh.gs(CoreUiStrings.boluswizard), message = message))

    /** Only for before the commit: nothing was given. */
    fun tellFailure() = tell(notGiven(rh.gs(CoreUiStrings.clientcontrol_fail_internal)))

    private fun ActionProgress.Rejected.text(): String = detail ?: rh.gs(reason.failText())

    companion object {

        /**
         * With the keyboard open, OK of the confirmation appears under the finger that tapped the button. The confirmation waits
         * until the second tap of a double tap is over, or that one would give the dose unread.
         */
        const val DOUBLE_TAP_MS = 700L

        /** The records are read in milliseconds. After this they cannot be read. */
        private val LONGEST_LOOK = 10.seconds

        /** In units, for a master that does not tell its own. */
        internal const val LEAST_STEP = 0.001
    }
}
