package app.aaps.plus.calculator

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.CarbsType
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.pow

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
    private val rxBus: RxBus,
    private val preferences: Preferences,
    private val rh: ResourceHelper
) : ViewModel() {

    private val facts = MutableStateFlow<Facts?>(null)
    private val entry = MutableStateFlow(Entry())
    private val preview = MutableStateFlow<Preview?>(null)
    private val highlighted = MutableStateFlow(Highlight())
    private val dropped = MutableStateFlow<Notice.Dropped?>(null)
    private val shown = MutableStateFlow(false)
    private val reading = Mutex()

    /** Calculations are numbered as they begin. [newest] is the one in [preview]. */
    private var begun = 0
    private var newest = 0

    /** From before the percentage was typed in, for as long as no usable one comes of it. */
    private var percentageBefore: Int? = null

    private var storedPercentage = preferences.get(IntKey.OverviewBolusPercentage)

    /** Runs until upstream has taken over what was changed in the settings. */
    private var refreshing: Job? = null

    /** Runs while the dose may have changed under the user's finger. */
    private var settling: Job? = null

    val phase: StateFlow<DoseFlow.Phase> = doseFlow.phase
    val told: StateFlow<List<String>> = doseFlow.told

    /** Behind the message the changed dose would light up unseen. */
    private var lightsAfterReading = false

    /** Null until everything was read and calculated once. */
    val state: StateFlow<CalculatorState?> =
        combine(wizard.uiState, entry, preview, doseFlow.phase, combine(highlighted, dropped, ::Pair)) { wizard, entry, preview, phase, (highlighted, dropped) ->
            preview?.let { calculatorState(wizard, entry, it, phase, highlighted, dropped) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            val settings = wizard.uiState.first { it.initialized }
            entry.update { it.copy(usualPercentage = settings.percentage, usualTrend = settings.useTrend, usualCarbsOnBoard = settings.useCOB) }
        }
        viewModelScope.launch { shown.collectLatest { if (it) keepUpToDate() } }
        viewModelScope.launch {
            combine(wizard.uiState, entry) { _, _ -> question() }.filterNotNull().distinctUntilChanged().collectLatest { orElse(Unit) { caughtUp(anew = false) } }
        }
        viewModelScope.launch {
            var before: Preview? = null
            preview.filterNotNull().collect { now ->
                val last = before
                before = now
                // With the same facts another question comes from the user, and another answer to the same one from upstream.
                val byItself = last != null && (now.question.facts != last.question.facts || now.question == last.question)
                if (last == null) settle()
                else if (byItself && now.offer != last.offer) settle(now.offer.changesFrom(last.offer))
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
        merge(clock, changes).conflate().collect { orElse(Unit) { lookAgain() } }
    }

    /** The next look tries again, and a tap says it when nothing can be read. */
    private suspend inline fun <T> orElse(failed: T, read: () -> T): T = try {
        read()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        failed
    }

    /** One at a time, or an earlier look that takes longer would replace a later one. */
    private suspend fun readFacts() = reading.withLock {
        val before = facts.value
        val now = factsReader.read()
        facts.value = now
        if (before != null && (before.step != now.step || before.maxBolus != now.maxBolus)) readAnew(now)
    }

    /** A changed limit can allow or refuse what is typed. With another step of the pump, no correction may keep decimals that its field no longer shows. */
    private fun readAnew(facts: Facts) {
        entry.update { if (it.correction is Correction.Added) it.copy(correction = Correction.Added(Round.roundTo(it.correction.units, 10.0.pow(-facts.decimals)))) else it }
        for (field in listOf(TypedField.CORRECTION, TypedField.DOSE)) entry.value.typing[field]?.takeIf { it.edited && it.limit?.kind != Limit.Kind.NO_NUMBER }?.let { take(field, it.text) }
        val total = (entry.value.correction as? Correction.Total)?.units?.let { plainText(it) } ?: return
        if (TypedField.DOSE !in entry.value.typing && flawOf(TypedField.DOSE, total, facts.decimals, LimitUnit.INSULIN) != null) take(TypedField.DOSE, total)
    }

    private val choices: WizardDialogUiState get() = wizard.uiState.value.within(facts.value)

    /** Null until upstream's view model has read the settings and the reading was looked at. */
    private fun question(): Question? {
        val facts = facts.value ?: return null
        if (!choices.initialized && facts.hasProfile) return null
        return question(choices, entry.value, facts)
    }

    private fun question(choices: WizardDialogUiState, entry: Entry, facts: Facts) = Question(choices.toInputs(entry, facts), (entry.correction as? Correction.Total)?.units, choices.maxBolus, facts)

    /** The preview for the entries and facts at its end, however often they change on the way. [anew]: also when it is known for the same ones. */
    private suspend fun caughtUp(anew: Boolean): Preview? {
        while (true) {
            val question = question() ?: return null
            if (!anew) preview.value?.takeIf { it.question == question }?.let { return it }
            val turn = ++begun
            val answer = previewer.read(question)
            if (question != question()) continue
            // One that began earlier may end later, with what was true before.
            if (turn < newest) {
                preview.value?.takeIf { it.question == question }?.let { return it }
                continue
            }
            newest = turn
            preview.value = answer
            return answer
        }
    }

    /** Always calculates: upstream also goes by what [Facts] does not hold, like the sensitivity of the hour. */
    private suspend fun lookAgain(): Preview? {
        readFacts()
        return caughtUp(anew = true)
    }

    fun onShown() {
        shown.value = true
        // The button may lie elsewhere now.
        settle(highlighted.value)
    }

    fun onHidden() {
        shown.value = false
        giveUp()
    }

    /** Also when the way out is pressed: the screen stays for a moment, in which a confirmation could come up and stand over home. */
    fun giveUp() {
        doseFlow.abandon()?.let { dropped.value = it }
    }

    fun onLaidOut() = settle(highlighted.value)

    override fun onCleared() {
        doseFlow.abandon()
        doseFlow.onGone()
    }

    fun onRead() {
        doseFlow.onRead()
        if (lightsAfterReading) settle(Highlight(dose = true))
        lightsAfterReading = false
    }

    private fun settle(highlight: Highlight = Highlight()) {
        settling?.cancel()
        settling = viewModelScope.launch {
            highlighted.value = highlight
            delay(SETTLE_MS)
            highlighted.value = Highlight()
        }
    }

    private inline fun change(action: () -> Unit) {
        dropped.value = doseFlow.dropPreparing()
        action()
    }

    fun typed(field: TypedField): Typing? = entry.value.typing[field]

    fun onType(field: TypedField, text: String) = change { take(field, text) }

    private fun take(field: TypedField, text: String) {
        val number = numberOf(text)
        val flaw = flawOf(field, text, decimalsFor(field), wizard.uiState.value.unitOf(field))
        // Of a number with too many decimals the range is the more important.
        val limit = if (flaw == null || flaw.kind == Limit.Kind.DECIMALS) number?.let { limitFor(field, it) } ?: flaw else flaw
        val usable = number?.takeIf { limit == null }
        entry.update {
            val typed = it.copy(typing = it.typing + (field to Typing(text, limit)))
            when (field) {
                TypedField.CARBS,
                TypedField.CARB_TIME,
                TypedField.PERCENTAGE -> typed

                TypedField.CORRECTION -> typed.copy(correction = Correction.Added(usable ?: 0.0))
                TypedField.DOSE       -> typed.copy(correction = usable?.let(Correction::Total) ?: Correction.None)
                TypedField.GLUCOSE    -> typed.copy(typedGlucose = usable, countsGlucose = it.countsGlucose || usable != null)
            }
        }
        when (field) {
            // Of one that is refused nothing is left: the last good one can be a digit on the way to it, as the 6 of 60.
            TypedField.CARBS      -> wizard.updateCarbs(usable?.toInt() ?: 0)
            TypedField.CARB_TIME  -> wizard.updateCarbTime(usable?.toInt() ?: 0)

            TypedField.PERCENTAGE -> {
                val before = percentageBefore ?: wizard.uiState.value.percentage.also { percentageBefore = it }
                wizard.updatePercentage(usable?.toInt() ?: before)
            }

            else                  -> Unit
        }
    }

    private fun decimalsFor(field: TypedField): Int = when (field) {
        TypedField.CARBS, TypedField.CARB_TIME, TypedField.PERCENTAGE -> 0
        TypedField.CORRECTION, TypedField.DOSE                        -> facts.value?.decimals ?: 2
        TypedField.GLUCOSE                                            -> if (wizard.uiState.value.isMgdl) 0 else 1
    }

    private fun within(most: Double, text: String, number: Double, unit: LimitUnit): Limit? = when {
        number > most  -> Limit(text, unit)
        number < -most -> Limit("$MINUS$text", unit, Limit.Kind.AT_LEAST)
        else           -> null
    }

    /** What can be reached with "Total dose" follows from the calculation. */
    private fun limitFor(field: TypedField, number: Double): Limit? {
        val state = choices
        fun glucose(value: Double, kind: Limit.Kind) = Limit(glucoseText(value, state.units), state.unitOf(field), kind)
        return when (field) {
            TypedField.CARBS      -> Limit("${state.maxCarbs}", LimitUnit.GRAMS).takeIf { number > state.maxCarbs }
            TypedField.CORRECTION -> within(state.maxBolus, mostUnitsText(state.maxBolus, decimalsFor(field)), number, LimitUnit.INSULIN)
            TypedField.CARB_TIME  -> within(MOST_CARB_TIME.toDouble(), "$MOST_CARB_TIME", number, LimitUnit.MINUTES)
            TypedField.DOSE       -> null

            TypedField.PERCENTAGE -> when {
                number < PERCENTAGES.first -> Limit("${PERCENTAGES.first}", LimitUnit.PERCENT, Limit.Kind.AT_LEAST)
                number > PERCENTAGES.last  -> Limit("${PERCENTAGES.last}", LimitUnit.PERCENT)
                else                       -> null
            }

            TypedField.GLUCOSE    -> when {
                number < state.bgStep               -> glucose(state.bgStep, Limit.Kind.AT_LEAST)
                number > state.bgRange.endInclusive -> glucose(state.bgRange.endInclusive, Limit.Kind.AT_MOST)
                else                                -> null
            }
        }
    }

    /**
     * A number that cannot be used stays in sight and keeps the dose away until it is changed. The percentage is typed in a sheet,
     * where nothing can be given, and goes back.
     */
    fun onLeave(field: TypedField) {
        if (field == TypedField.PERCENTAGE) percentageBefore = null
        entry.update {
            val limit = it.typing[field]?.limit
            when {
                limit == null || field == TypedField.PERCENTAGE -> it.copy(typing = it.typing - field)
                limit.kind == Limit.Kind.UNFINISHED             -> it.copy(typing = it.typing + (field to it.typing.getValue(field).copy(limit = limit.copy(kind = Limit.Kind.NO_NUMBER))))
                else                                            -> it
            }
        }
    }

    fun onStep(field: TypedField, steps: Int) = change {
        val choices = choices
        val state = state.value ?: return@change
        val step = facts.value?.step ?: return@change
        val typing = entry.value.typing[field]
        if (if (steps < 0) !typing.canLess else !typing.canMore) return@change
        if (step <= 0 && (field == TypedField.CORRECTION || field == TypedField.DOSE)) return@change
        val refused = typing?.takeIf { it.limit != null }?.let { numberOf(it.text) ?: return@change }
        when (field) {
            TypedField.CARBS      -> setCarbs((refused?.toInt() ?: choices.carbs) + steps)

            TypedField.CORRECTION -> {
                val shown = refused ?: state.correction
                val next = nextStep(shown, steps, step).coerceIn(-state.mostUnits, state.mostUnits)
                entry.update { it.copy(typing = it.typing - field, correction = Correction.Added(next)) }
            }

            TypedField.DOSE       -> {
                val total = refused ?: (entry.value.correction as? Correction.Total)?.units ?: state.dose ?: state.suggested ?: return@change
                val next = nextStep(total, steps, step).coerceIn(0.0, state.mostUnits)
                entry.update { it.copy(typing = it.typing - field, correction = Correction.Total(next)) }
            }

            TypedField.CARB_TIME  -> setCarbTime(nextTick(refused?.toInt() ?: choices.carbTime, steps).coerceIn(-MOST_CARB_TIME, MOST_CARB_TIME))
            TypedField.PERCENTAGE -> setPercentage(nextTick(refused?.toInt() ?: choices.percentage, steps))

            TypedField.GLUCOSE    -> {
                val shown = refused ?: entry.value.typedGlucose ?: facts.value?.freshReading?.value ?: return@change
                val next = Round.roundTo(shown + steps * choices.bgStep, choices.bgStep).coerceIn(choices.bgStep, choices.bgRange.endInclusive)
                entry.update { it.copy(typing = it.typing - field, typedGlucose = next, countsGlucose = true) }
            }
        }
    }

    /** From 5.12 on to 5.15 or back to 5.10 with a [step] of 0.05. */
    private fun nextStep(value: Double, steps: Int, step: Double): Double = Round.roundTo((if (steps > 0) Round.floorTo(value, step) else Round.ceilTo(value, step)) + steps * step, step)

    /** From 7 on to 10 or back to 5. */
    private fun nextTick(value: Int, steps: Int): Int = if (steps > 0) (value.floorDiv(TICK) + steps) * TICK else -((-value).floorDiv(TICK) - steps) * TICK

    fun onCarbTime(minutes: Int) = change { setCarbTime(minutes) }

    private fun setCarbTime(minutes: Int) {
        entry.update { it.copy(typing = it.typing - TypedField.CARB_TIME) }
        wizard.updateCarbTime(minutes)
    }

    fun onReminder(on: Boolean) = change { wizard.toggleAlarm(on) }

    fun onPercentage(percentage: Int) = change { setPercentage(percentage) }

    private fun setPercentage(percentage: Int) {
        percentageBefore = null
        entry.update { it.copy(typing = it.typing - TypedField.PERCENTAGE) }
        wizard.updatePercentage(percentage.coerceIn(PERCENTAGES))
    }

    fun onMeal(meal: CarbsType) = change { wizard.updateCarbsType(meal) }

    fun onProfile(option: ProfileOption) = change { wizard.selectProfile(option.index) }

    fun onNote(note: String) = change { wizard.updateNotes(note) }

    fun onSettingsClosed() = change {
        // Every switch of the calculator is stored at once, so what is different afterwards was changed in the settings.
        val before = wizard.uiState.value
        val refresh = wizard.refreshAfterSettings()
        refreshing = viewModelScope.launch {
            refresh.join()
            val now = wizard.uiState.value
            entry.update {
                it.copy(
                    usualTrend = if (now.useTrend != before.useTrend) now.useTrend else it.usualTrend,
                    usualCarbsOnBoard = if (now.useCOB != before.useCOB) now.useCOB else it.usualCarbsOnBoard
                )
            }
            val stored = preferences.get(IntKey.OverviewBolusPercentage)
            if (stored != storedPercentage) {
                storedPercentage = stored
                entry.update { it.copy(usualPercentage = wizard.uiState.value.percentage) }
            }
        }
    }

    fun onAddCarbs(grams: Int) = change { if (!entry.value.typing[TypedField.CARBS].isRefused) setCarbs(wizard.uiState.value.carbs + grams) }

    /** The field shows the new value again and not what was typed. */
    private fun setCarbs(grams: Int) {
        entry.update { it.copy(typing = it.typing - TypedField.CARBS) }
        wizard.updateCarbs(minOf(grams, choices.maxCarbs))
    }

    /** Starts at the dose on the button, or at the suggested one when the correction was too large for any. */
    fun onTypeTotal() = change {
        entry.update { it.copy(typing = it.typing - TypedField.CORRECTION + (TypedField.DOSE to Typing("", edited = false))) }
    }

    private fun WizardDialogUiState.unitOf(field: TypedField): LimitUnit = when (field) {
        TypedField.CARBS                       -> LimitUnit.GRAMS
        TypedField.CORRECTION, TypedField.DOSE -> LimitUnit.INSULIN
        TypedField.CARB_TIME                   -> LimitUnit.MINUTES
        TypedField.PERCENTAGE                  -> LimitUnit.PERCENT
        TypedField.GLUCOSE                     -> if (isMgdl) LimitUnit.MGDL else LimitUnit.MMOL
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
        val tap = doseFlow.begin(record = seen.recordOnly) ?: return
        dropped.value = null
        viewModelScope.launch {
            try {
                refreshing?.join()
                val now = lookAgain()
                val state = now?.shownState()
                val outcome = now?.outcome
                when {
                    !doseFlow.holds(tap)                                                     -> Unit

                    state == null || outcome == null || !state.canGive || state.offer != seen.offer -> {
                        settle(state?.offer?.changesFrom(seen.offer) ?: Highlight(dose = true))
                        doseFlow.release(tap)
                    }

                    state.recordOnly                                                         -> {
                        delay(DoseFlow.DOUBLE_TAP_MS)
                        // With the calculation that was confirmed: under a total a newer one can have another correction.
                        doseFlow.confirmRecord(tap, outcome.recordLines(), RecordAsker(choices, entry.value, now), outcome::record)
                    }

                    else                                                                     -> doseFlow.prepare(tap, outcome.inputs, outcome.dose, DoseAsker(choices, entry.value, now))
                }
            } catch (_: Exception) {
                ensureActive()
                if (doseFlow.release(tap)) doseFlow.tellFailure()
            }
        }
    }

    /** The entries of a tap. The screen can be gone when it is asked again. */
    private abstract inner class Asker(private val choices: WizardDialogUiState, private val entries: Entry, private val record: Boolean) : DoseFlow.Asker {

        override suspend fun onOtherDose() = viewModelScope.launch { showChange() }.join()

        override suspend fun refusal(): String? {
            readFacts()
            val facts = facts.value ?: return rh.gs(R.string.calculator_no_dose_now)
            val now = previewer.read(question(choices.within(facts), entries, facts))
            return refusal(calculatorState(choices.copy(smbBeingDelivered = wizard.uiState.value.smbBeingDelivered), entries, now), now)
        }

        protected abstract fun refusal(state: CalculatorState, now: Preview): String?

        override fun onRefused() {
            lightsAfterReading = true
            viewModelScope.launch { showChange() }
        }

        override fun onRanOut() {
            dropped.value = Notice.Dropped(record)
        }

        private suspend fun showChange() {
            settle(Highlight(dose = true))
            orElse(Unit) { lookAgain() }
        }
    }

    private inner class DoseAsker(choices: WizardDialogUiState, entries: Entry, private val before: Preview) : Asker(choices, entries, record = false) {

        /** More than was confirmed does not matter: that is what is given. */
        override fun refusal(state: CalculatorState, now: Preview): String? {
            val facts = now.question.facts
            fun isLess(amount: (Outcome) -> Double): Boolean {
                val was = before.outcome?.let(amount) ?: return true
                val isNow = now.outcome?.let(amount) ?: return true
                return isNow < was && Round.isMoreThanRounding(was, isNow, facts.step.takeIf { it > 0 } ?: DoseFlow.LEAST_STEP)
            }
            return when {
                facts.recordOnly != null                                  -> facts.recordOnly.reason ?: rh.gs(R.string.calculator_pump_not_ready)
                Notice.AutomaticBolus in state.notices                    -> rh.gs(R.string.calculator_automatic_bolus)
                !state.canGive                                            -> rh.gs(R.string.calculator_no_dose_now)
                isLess { it.dose }                                        -> rh.gs(R.string.calculator_less_now)
                // The total itself never moves. Below 0 the suggestion can still fall.
                state.total != null && isLess { it.parts.suggestedUncut } -> rh.gs(R.string.calculator_less_suggested_now)
                else                                                      -> null
            }
        }
    }

    private inner class RecordAsker(choices: WizardDialogUiState, entries: Entry, private val before: Preview) : Asker(choices, entries, record = true) {

        private val offer = calculatorState(choices, entries, before).offer

        /** What was injected stays true when only the suggestion beside a total has moved. No entry may have changed since. */
        override fun refusal(state: CalculatorState, now: Preview): String? {
            val entered = question()
            val holds = state.canGive && !state.offer.changesFrom(offer).dose && now.outcome?.recordLines() == before.outcome?.recordLines() &&
                entered?.inputs?.copy(bg = 0.0) == before.question.inputs.copy(bg = 0.0) && entered.total == before.question.total
            return if (holds) null else rh.gs(R.string.calculator_changed_meanwhile)
        }
    }

    fun onAdvisorAnswered(asked: DoseFlow.Phase.AskingAdvisor, correctsNow: Boolean) = doseFlow.advisorAnswered(asked, correctsNow)

    fun onAdvisorCancelled(asked: DoseFlow.Phase.AskingAdvisor) = doseFlow.advisorCancelled(asked)

    fun onConfirmed(asked: DoseFlow.Phase.Confirming) = doseFlow.confirmed(asked)

    fun onCancelled(asked: DoseFlow.Phase.Confirming) = doseFlow.cancelled(asked)

    fun onRecordConfirmed(asked: DoseFlow.Phase.ConfirmingRecord) = doseFlow.record(asked)

    fun onRecordCancelled(asked: DoseFlow.Phase.ConfirmingRecord) = doseFlow.recordCancelled(asked)

    @ContributesIntoMap(AppScope::class, binding = binding<ManualViewModelAssistedFactory>())
    @ManualViewModelAssistedFactoryKey
    @AssistedFactory
    fun interface Factory : ManualViewModelAssistedFactory {

        fun create(wizard: WizardDialogViewModel): CalculatorViewModel
    }

    companion object {

        const val SETTLE_MS = 700L
        private const val MOST_CARB_TIME = 60
        private const val TICK = 5
        private val PERCENTAGES = Constants.WIZARD_PERCENTAGE_RANGE.start.toInt()..Constants.WIZARD_PERCENTAGE_RANGE.endInclusive.toInt()
        private const val REFRESH_MS = 5_000L
    }
}
