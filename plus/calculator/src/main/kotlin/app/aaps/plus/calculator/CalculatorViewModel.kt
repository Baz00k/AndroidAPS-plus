package app.aaps.plus.calculator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.utils.Round
import app.aaps.ui.compose.wizardDialog.WizardDialogViewModel
import app.aaps.ui.compose.wizardDialog.bgRange
import app.aaps.ui.compose.wizardDialog.bgStep
import app.aaps.ui.compose.wizardDialog.isMgdl
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Keeps one [Preview] for the entries and facts of the moment, which the button, a tap and a record all go by. Upstream's
 * [WizardDialogViewModel] starts with the settings and holds the entries that stand for themselves, [Entry] the others.
 */
@AssistedInject
class CalculatorViewModel(
    @Assisted private val wizard: WizardDialogViewModel,
    private val doseFlow: DoseFlow,
    private val factsReader: FactsReader,
    private val previewer: Previewer,
    private val persistenceLayer: PersistenceLayer,
    private val rxBus: RxBus
) : ViewModel() {

    private val facts = MutableStateFlow<Facts?>(null)
    private val entry = MutableStateFlow(Entry())
    private val preview = MutableStateFlow<Preview?>(null)
    private val highlighted = MutableStateFlow(false)
    private val shown = MutableStateFlow(false)
    private val reading = Mutex()

    /** Runs while the dose may have changed under the user's finger. */
    private var settling: Job? = null

    val phase: StateFlow<DoseFlow.Phase> = doseFlow.phase

    /** Null until everything was read and calculated once. */
    val state: StateFlow<CalculatorState?> =
        combine(wizard.uiState, entry, preview, doseFlow.phase, highlighted) { wizard, entry, preview, phase, highlighted ->
            preview?.let { calculatorState(wizard, entry, it, phase, highlighted) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch { shown.collectLatest { if (it) keepUpToDate() } }
        viewModelScope.launch {
            combine(wizard.uiState, entry, facts) { _, _, _ -> question() }.filterNotNull().distinctUntilChanged().collectLatest { orElse(Unit) { caughtUp() } }
        }
        viewModelScope.launch {
            var before: Preview? = null
            preview.filterNotNull().collect { now ->
                val last = before
                before = now
                // The user changes entries, never facts.
                if (last == null) settle(highlight = false)
                else if (now.question.facts !== last.question.facts && now.offer != last.offer) settle(highlight = true)
            }
        }
    }

    private val Preview.offer: Offer get() = shownState().offer

    private fun Preview.shownState(): CalculatorState = calculatorState(wizard.uiState.value, entry.value, this)

    private suspend fun keepUpToDate() {
        val changes = merge(
            persistenceLayer.observeChanges(BS::class),
            persistenceLayer.observeChanges(CA::class),
            persistenceLayer.observeChanges(TB::class),
            persistenceLayer.observeChanges(EB::class),
            persistenceLayer.observeChanges(TT::class),
            persistenceLayer.observeChanges(EPS::class),
            persistenceLayer.observeChanges(RM::class),
            rxBus.toFlow(EventAutosensCalculationFinished::class),
            rxBus.toFlow(EventInitializationChanged::class)
        )
        val clock = flow {
            while (true) {
                emit(Unit)
                delay(REFRESH_MS)
            }
        }
        // Whichever comes last, everything is read again after it.
        merge(clock, changes).conflate().collect { orElse(Unit) { readFacts() } }
    }

    /** The next look tries again, and a tap says it when nothing can be read. */
    private suspend inline fun <T> orElse(failed: T, read: () -> T): T = try {
        read()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        failed
    }

    /** One at a time, or an earlier look that takes longer would replace a later one. */
    private suspend fun readFacts() = reading.withLock { facts.value = factsReader.read() }

    /** Null until upstream's view model has read the settings and the reading was looked at. */
    private fun question(): Question? {
        val facts = facts.value ?: return null
        val choices = wizard.uiState.value
        if (!choices.initialized && facts.hasProfile) return null
        val entry = entry.value
        return Question(choices.toInputs(entry, facts), (entry.correction as? Correction.Total)?.units, choices.maxBolus, facts)
    }

    /** The preview for the entries and facts at its end, however often they change on the way. */
    private suspend fun caughtUp(): Preview? {
        while (true) {
            val question = question() ?: return null
            val answer = preview.value?.takeIf { it.question == question } ?: previewer.read(question)
            if (question == question()) return answer.also { preview.value = it }
        }
    }

    private suspend fun lookAgain(): Preview? {
        readFacts()
        return caughtUp()
    }

    fun onShown() {
        shown.value = true
        // The button may lie elsewhere now.
        settle(highlight = false)
    }

    fun onHidden() {
        shown.value = false
        doseFlow.abandon()
    }

    override fun onCleared() = doseFlow.abandon()

    private fun settle(highlight: Boolean) {
        settling?.cancel()
        settling = viewModelScope.launch {
            highlighted.value = highlight
            delay(SETTLE_MS)
            highlighted.value = false
        }
    }

    private inline fun change(action: () -> Unit) {
        doseFlow.dropPreparing()
        action()
    }

    fun onType(field: TypedField, text: String) = change {
        val number = numberOf(text)
        val limit = number?.let { limitFor(field, it) }
        val usable = number?.takeIf { limit == null }
        entry.update {
            val typed = it.copy(typing = it.typing + (field to Typing(text, limit, revision = it.typing[field]?.revision ?: 0)))
            when (field) {
                TypedField.CARBS      -> typed
                TypedField.CORRECTION -> typed.copy(correction = Correction.Added(usable ?: 0.0))
                TypedField.DOSE       -> typed.copy(correction = usable?.let(Correction::Total) ?: Correction.None)
                TypedField.GLUCOSE    -> typed.copy(typedGlucose = usable, countsGlucose = it.countsGlucose || usable != null)
            }
        }
        if (field == TypedField.CARBS) wizard.updateCarbs((number ?: 0.0).toInt())
    }

    /** What can be reached with "Total dose" follows from the calculation. */
    private fun limitFor(field: TypedField, number: Double): Limit? {
        val state = wizard.uiState.value
        fun glucose(value: Double, kind: Limit.Kind) = Limit(glucoseText(value, state.units), if (state.isMgdl) LimitUnit.MGDL else LimitUnit.MMOL, kind)
        return when (field) {
            TypedField.CARBS      -> Limit("${state.maxCarbs}", LimitUnit.GRAMS).takeIf { number > state.maxCarbs }
            TypedField.CORRECTION -> Limit(plainText(state.maxBolus), LimitUnit.INSULIN).takeIf { abs(number) > state.maxBolus }
            TypedField.DOSE       -> null
            TypedField.GLUCOSE    -> when {
                number < state.bgStep               -> glucose(state.bgStep, Limit.Kind.AT_LEAST)
                number > state.bgRange.endInclusive -> glucose(state.bgRange.endInclusive, Limit.Kind.AT_MOST)
                else                                -> null
            }
        }
    }

    /** A number that cannot be used stays in sight and keeps the dose away until it is changed. */
    fun onLeave(field: TypedField) {
        val left = entry.value
        if (field != TypedField.DOSE || left.correction !is Correction.Total) {
            if (left.typing[field]?.limit == null) entry.update { it.copy(typing = it.typing - field) }
            return
        }
        val question = question() ?: return
        val known = preview.value?.takeIf { it.question == question }
        if (known != null) keepAsCorrection(known) else viewModelScope.launch { orElse(Unit) { keepAsCorrection(previewer.read(question)) } }
    }

    /** From here on the total moves again with whatever changes, by the correction it stood for when its field was left. */
    private fun keepAsCorrection(left: Preview) {
        val correction = left.outcome?.inputs?.directCorrection?.takeIf { left.missed == null } ?: return
        entry.update { if (it.correction == left.question.total?.let(Correction::Total)) it.copy(typing = it.typing - TypedField.DOSE, correction = Correction.Added(correction)) else it }
    }

    fun onStep(field: TypedField, steps: Int) = change {
        val choices = wizard.uiState.value
        val state = state.value ?: return@change
        when (field) {
            TypedField.CARBS      -> setCarbs(choices.carbs + steps)

            TypedField.CORRECTION -> {
                val next = Round.roundTo(state.correction + steps * choices.bolusStep, choices.bolusStep).coerceIn(-choices.maxBolus, choices.maxBolus)
                entry.update { it.copy(typing = it.typing - field, correction = Correction.Added(next)) }
            }

            TypedField.DOSE       -> {
                val total = state.typing[field]?.let { numberOf(it.text) } ?: state.suggested ?: return@change
                val next = Round.roundTo(total + steps * choices.bolusStep, choices.bolusStep).coerceIn(0.0, choices.maxBolus)
                entry.update { it.copy(typing = it.typing + (field to Typing(unitsText(next), revision = (it.typing[field]?.revision ?: 0) + 1)), correction = Correction.Total(next)) }
            }

            TypedField.GLUCOSE    -> {
                val shown = entry.value.typedGlucose ?: facts.value?.freshReading?.value ?: return@change
                val next = Round.roundTo(shown + steps * choices.bgStep, choices.bgStep).coerceIn(choices.bgStep, choices.bgRange.endInclusive)
                entry.update { it.copy(typing = it.typing - field, typedGlucose = next, countsGlucose = true) }
            }
        }
    }

    fun onAddCarbs(grams: Int) = change { setCarbs(wizard.uiState.value.carbs + grams) }

    /** The field shows the new value again and not what was typed. */
    private fun setCarbs(grams: Int) {
        entry.update { it.copy(typing = it.typing - TypedField.CARBS) }
        wizard.updateCarbs(grams)
    }

    /** Starts at the dose on the button, or at the suggested one when the correction was too large for any. */
    fun onTypeTotal() = change {
        entry.update { it.copy(typing = it.typing - TypedField.CORRECTION + (TypedField.DOSE to Typing("", edited = false))) }
    }

    fun onBackToSuggested() = change { entry.update { it.copy(typing = it.typing - TypedField.DOSE, correction = Correction.None) } }

    fun onSwitch(which: CountSwitch, on: Boolean) = change {
        when (which) {
            CountSwitch.GLUCOSE          -> entry.update { it.copy(countsGlucose = on) }
            CountSwitch.TARGET           -> entry.update { it.copy(countsTarget = on) }
            CountSwitch.TREND            -> wizard.toggleTrend(on)
            CountSwitch.CARBS_ON_BOARD   -> wizard.toggleCOB(on)

            CountSwitch.INSULIN_ON_BOARD -> {
                if (!on) entry.update { it.copy(countsCarbsOnBoardAgain = wizard.uiState.value.useCOB) }
                wizard.toggleIOB(on)
                if (on && entry.value.countsCarbsOnBoardAgain) wizard.toggleCOB(true)
            }
        }
    }

    /** Gives or records only what was on the screen at the tap, [seen]. When anything of it is different by now, that is shown first. */
    fun onDose(seen: CalculatorState) {
        if (!seen.canGive || settling?.isActive == true) return
        val tap = doseFlow.begin() ?: return
        viewModelScope.launch {
            try {
                val now = lookAgain()
                val state = now?.shownState()
                val outcome = now?.outcome
                when {
                    !doseFlow.holds(tap)                                                     -> Unit

                    state == null || outcome == null || !state.canGive || state.offer != seen.offer -> {
                        settle(highlight = true)
                        doseFlow.release(tap)
                    }

                    state.recordOnly                                                         -> {
                        delay(DoseFlow.DOUBLE_TAP_MS)
                        doseFlow.confirmRecord(tap, outcome.recordLines(), state.offer)
                    }

                    else                                                                     -> doseFlow.prepare(tap, outcome.inputs, outcome.dose) {
                        viewModelScope.launch {
                            settle(highlight = true)
                            orElse(Unit) { lookAgain() }
                        }.join()
                    }
                }
            } catch (_: Exception) {
                ensureActive()
                if (doseFlow.release(tap)) doseFlow.tellFailure()
            }
        }
    }

    fun onRecordConfirmed(asked: DoseFlow.Phase.ConfirmingRecord) = doseFlow.record(asked) {
        val now = lookAgain()
        val state = now?.shownState()
        now?.outcome?.takeIf { state?.canGive == true && state.offer == asked.offer && it.recordLines() == asked.lines }?.let { it::record }
    }

    fun onRecordCancelled(asked: DoseFlow.Phase.ConfirmingRecord) = doseFlow.recordCancelled(asked)

    @ContributesIntoMap(AppScope::class, binding = binding<ManualViewModelAssistedFactory>())
    @ManualViewModelAssistedFactoryKey(Factory::class)
    @AssistedFactory
    fun interface Factory : ManualViewModelAssistedFactory {

        fun create(wizard: WizardDialogViewModel): CalculatorViewModel
    }

    companion object {

        const val SETTLE_MS = 700L
        private const val REFRESH_MS = 5_000L
    }
}
