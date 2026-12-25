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
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.utils.Round
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Drives upstream's [WizardDialogViewModel], which holds the entries and works out the preview, and adds what it lacks: the age of
 * the reading by the clock, what is not known, the state of the pump now, and one dose for one tap through [DoseFlow].
 */
@AssistedInject
class CalculatorViewModel(
    @Assisted private val wizard: WizardDialogViewModel,
    private val doseFlow: DoseFlow,
    private val factsReader: FactsReader,
    private val partsReader: PartsReader,
    private val persistenceLayer: PersistenceLayer,
    private val rxBus: RxBus,
    private val rh: ResourceHelper
) : ViewModel() {

    private val facts = MutableStateFlow<Facts?>(null)
    private val parts = MutableStateFlow<Parts?>(null)
    private val entry = MutableStateFlow(Entry())
    private val highlighted = MutableStateFlow(false)
    private val shown = MutableStateFlow(false)

    /** The switches as the user set them, for when upstream's couplings turn them off along with another one. */
    private var wantsGlucose = true
    private var wantsTarget = true
    private var wantsCarbsOnBoard = false
    private var trendHeldBack = false

    /** Runs while the dose may have changed under the user's finger. */
    private var settling: Job? = null

    /** Runs while a changed dose comes from what the user has just done. */
    private var acting: Job? = null

    val phase: StateFlow<DoseFlow.Phase> = doseFlow.phase

    /** Null until everything was read once. */
    val state: StateFlow<CalculatorState?> =
        combine(wizard.uiState, facts, parts, entry, combine(doseFlow.phase, highlighted, ::Pair)) { wizard, facts, parts, entry, (phase, highlighted) ->
            facts?.takeIf { wizard.initialized || !it.hasProfile }?.let { calculatorState(wizard, it, parts, entry, phase, highlighted) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch { shown.collectLatest { if (it) keepUpToDate() } }
        viewModelScope.launch {
            combine(wizard.uiState, facts.filterNotNull()) { state, facts -> state to facts }.collectLatest { (state, facts) ->
                parts.value = partsReader.read(state, facts)
                keepTotal()
            }
        }
        viewModelScope.launch {
            var before: Offer? = null
            state.filterNotNull().map { Offer(it.dose, it.carbs, it.recordOnly) }.distinctUntilChanged().collect { offer ->
                if (acting?.isActive != true) settle(highlight = before?.dose != null)
                before = offer
            }
        }
    }

    /** What the button offers. */
    private data class Offer(val dose: Double?, val carbs: Int, val recordOnly: Boolean)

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
        ).map { true }
        val clock = flow {
            while (true) {
                emit(false)
                delay(REFRESH_MS)
            }
        }
        merge(clock, changes).conflate().collect { recorded -> refresh(recalculate = recorded) }
    }

    private suspend fun refresh(recalculate: Boolean = false): Facts {
        val now = factsReader.read()
        val before = facts.value
        facts.value = now
        countGlucose()
        holdBackTrend(now.reading?.isAhead(now.now) == true)
        if (recalculate || before != null && now.changesPreview(before)) wizard.recalculate()
        return now
    }

    /** Upstream recalculates with every entry, also with one that changes nothing. */
    private fun WizardDialogViewModel.recalculate() = updatePercentage(uiState.value.percentage)

    /** Makes upstream's view model count the typed glucose, or the reading while it is not old, or none. */
    private fun countGlucose() {
        val facts = facts.value ?: return
        if (!wizard.uiState.value.initialized) return
        val typed = entry.value.typedGlucose
        val counted = (typed ?: facts.freshReading?.value)?.coerceIn(wizard.uiState.value.bgRange)
        if (counted != null) wizard.setGlucose(counted, typed != null)
        val useGlucose = counted != null && wantsGlucose
        if (wizard.uiState.value.useBg != useGlucose) wizard.toggleBg(useGlucose)
        val useTarget = useGlucose && wantsTarget
        if (wizard.uiState.value.useTT != useTarget) wizard.toggleTT(useTarget)
    }

    /** Upstream's preview would count the trend of a reading from the future. Its switch is a stored setting, so it is given back. */
    private fun holdBackTrend(hold: Boolean) {
        if (hold && wizard.uiState.value.useTrend) {
            wizard.toggleTrend(false)
            trendHeldBack = true
        } else if (!hold && trendHeldBack) {
            wizard.toggleTrend(true)
            trendHeldBack = false
        }
    }

    /** Upstream follows the readings until a value differs from the last one, so a typed one that does not would be replaced later. */
    private fun WizardDialogViewModel.setGlucose(value: Double, typed: Boolean) {
        val state = uiState.value
        if (typed && !state.bgEdited && state.bg == value) updateBg(if (value > state.bgStep) value - state.bgStep else value + state.bgStep)
        if (uiState.value.bg != value) updateBg(value)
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

    override fun onCleared() {
        doseFlow.abandon()
        holdBackTrend(false)
    }

    private fun settle(highlight: Boolean) {
        settling?.cancel()
        settling = viewModelScope.launch {
            highlighted.value = highlight
            delay(SETTLE_MS)
            highlighted.value = false
        }
    }

    private inline fun byUser(action: () -> Unit) {
        acting?.cancel()
        acting = viewModelScope.launch { delay(ACTION_MS) }
        action()
    }

    fun onType(field: TypedField, text: String) = byUser {
        type(field, Typing(text, overLimit(field, text), revision = entry.value.typing[field]?.revision ?: 0))
    }

    private fun type(field: TypedField, typing: Typing) {
        entry.update { it.copy(typing = it.typing + (field to typing)) }
        val number = numberOf(typing.text)
        val state = wizard.uiState.value
        when (field) {
            TypedField.CARBS      -> wizard.updateCarbs((number ?: 0.0).toInt())
            TypedField.CORRECTION -> wizard.updateDirectCorrection(number ?: 0.0)
            TypedField.DOSE       -> keepTotal()

            TypedField.GLUCOSE    -> {
                val typed = number?.takeIf { it > 0 && it in state.bgRange }
                entry.update { it.copy(typedGlucose = typed) }
                if (typed != null) wantsGlucose = true
                countGlucose()
            }
        }
    }

    private fun overLimit(field: TypedField, text: String): OverLimit? {
        val state = wizard.uiState.value
        val number = numberOf(text) ?: return null
        return when (field) {
            TypedField.CARBS      -> OverLimit("${state.maxCarbs}", LimitUnit.GRAMS).takeIf { number > state.maxCarbs }
            TypedField.CORRECTION -> OverLimit(plainText(state.maxBolus), LimitUnit.INSULIN).takeIf { abs(number) > state.maxBolus }
            TypedField.DOSE       -> mostInTotal(state).let { most -> OverLimit(plainText(most), LimitUnit.INSULIN).takeIf { number > most + SHOWN_DIFFERENCE } }
            TypedField.GLUCOSE    -> OverLimit(glucoseText(state.bgRange.endInclusive, state.units), if (state.isMgdl) LimitUnit.MGDL else LimitUnit.MMOL).takeIf { number !in state.bgRange }
        }
    }

    /** The correction has a limit too, so the whole dose cannot always reach the largest bolus. */
    private fun mostInTotal(state: WizardDialogUiState): Double = minOf(state.maxBolus, (parts.value?.suggestedUncut ?: 0.0) + state.maxBolus).coerceAtLeast(0.0)

    /** While the whole dose is typed, the correction is what it differs from the suggested one, also when that one changes. */
    private fun keepTotal() {
        val total = entry.value.typing[TypedField.DOSE]?.takeIf { it.edited }?.let { numberOf(it.text) } ?: return
        val suggested = parts.value?.suggestedUncut ?: return
        val correction = Round.roundTo(total - suggested, CORRECTION_STEP)
        if (abs(wizard.uiState.value.directCorrection - correction) > SHOWN_DIFFERENCE) wizard.updateDirectCorrection(correction)
    }

    /** A number that cannot be used stays in sight and keeps the dose away until it is changed. */
    fun onLeave(field: TypedField) = byUser {
        entry.update { if (it.typing[field]?.overLimit == null) it.copy(typing = it.typing - field) else it }
    }

    fun onStep(field: TypedField, steps: Int) = byUser {
        val state = wizard.uiState.value
        when (field) {
            TypedField.CARBS      -> setCarbs(state.carbs + steps)
            TypedField.CORRECTION -> set(field) { wizard.updateDirectCorrection(Round.roundTo(state.directCorrection + steps * state.bolusStep, state.bolusStep)) }

            TypedField.DOSE       -> {
                val total = entry.value.typing[field]?.let { numberOf(it.text) } ?: 0.0
                val next = Round.roundTo(total + steps * state.bolusStep, state.bolusStep).coerceIn(0.0, mostInTotal(state))
                type(field, Typing(unitsText(next), revision = nextRevision(field)))
            }

            TypedField.GLUCOSE    -> {
                val next = Round.roundTo((entry.value.typedGlucose ?: state.bg) + steps * state.bgStep, state.bgStep).coerceIn(state.bgStep, state.bgRange.endInclusive)
                set(field) { type(field, Typing(glucoseText(next, state.units))) }
            }
        }
    }

    fun onAddCarbs(grams: Int) = byUser { setCarbs(wizard.uiState.value.carbs + grams) }

    private fun setCarbs(grams: Int) = set(TypedField.CARBS) { wizard.updateCarbs(grams) }

    /** The field shows the new value again and not what was typed. */
    private fun set(field: TypedField, change: () -> Unit) {
        change()
        entry.update { it.copy(typing = it.typing - field) }
    }

    private fun nextRevision(field: TypedField) = (entry.value.typing[field]?.revision ?: 0) + 1

    fun onTypeTotal() = byUser {
        val dose = state.value?.dose ?: 0.0
        entry.update { it.copy(typing = it.typing - TypedField.CORRECTION + (TypedField.DOSE to Typing(unitsText(dose), edited = false))) }
    }

    fun onBackToSuggested() = byUser {
        entry.update { it.copy(typing = it.typing - TypedField.DOSE) }
        wizard.updateDirectCorrection(0.0)
    }

    fun onSwitch(which: CountSwitch, on: Boolean) = byUser {
        when (which) {
            CountSwitch.GLUCOSE          -> {
                wantsGlucose = on
                countGlucose()
            }

            CountSwitch.TARGET           -> {
                wantsTarget = on
                countGlucose()
            }

            CountSwitch.TREND            -> wizard.toggleTrend(on)
            CountSwitch.CARBS_ON_BOARD   -> wizard.toggleCOB(on)

            CountSwitch.INSULIN_ON_BOARD -> {
                if (!on) wantsCarbsOnBoard = wizard.uiState.value.useCOB
                wizard.toggleIOB(on)
                if (on && wantsCarbsOnBoard) wizard.toggleCOB(true)
            }
        }
    }

    /** Does nothing unless [seen], what was on the screen at the tap, still holds. */
    fun onDose(seen: CalculatorState) {
        if (!seen.canGive || settling?.isActive == true) return
        val tap = doseFlow.begin() ?: return
        viewModelScope.launch {
            val facts = try {
                refresh()
            } catch (_: Exception) {
                ensureActive()
                doseFlow.release(tap)
                return@launch doseFlow.tellFailure()
            }
            val now = calculatorState(wizard.uiState.value, facts, parts.value, entry.value)
            when {
                !now.canGive || now.glucoseLine.on != seen.glucoseLine.on || now.recordOnly != seen.recordOnly -> {
                    doseFlow.release(tap)
                    settle(highlight = true)
                }

                now.recordOnly                                                                               -> {
                    delay(DoseFlow.DOUBLE_TAP_MS)
                    doseFlow.confirmRecord(tap, recordLines())
                }

                else                                                                                         -> doseFlow.prepare(tap, wizard.uiState.value.toInputs(facts))
            }
        }
    }

    /** Upstream says that nothing is delivered only when the pump was away at opening already. */
    private fun recordLines(): List<ConfirmationLine> {
        val lines = wizard.getConfirmationSummary()
        val onlyRecorded = ConfirmationLine(ConfirmationRole.WARNING, rh.gs(InterfacesStrings.bolus_recorded_only))
        val insulin = wizard.uiState.value.insulinAfterConstraints > 0
        return if (insulin && onlyRecorded !in lines) lines + onlyRecorded else lines
    }

    fun onRecordConfirmed(asked: DoseFlow.Phase.ConfirmingRecord) {
        // Upstream records its newest preview, which may be another one than the user has just read.
        if (recordLines() != asked.lines || state.value?.canGive != true) {
            doseFlow.recordCancelled(asked)
            doseFlow.tell(rh.gs(R.string.calculator_changed_meanwhile))
        } else if (doseFlow.recordConfirmed(asked)) wizard.recordOnly()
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
        private const val ACTION_MS = 500L
        private const val REFRESH_MS = 5_000L
        private const val CORRECTION_STEP = 0.01
    }
}
