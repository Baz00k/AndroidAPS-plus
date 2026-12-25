package app.aaps.plus.calculator

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.iob.CobInfo
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import app.aaps.core.interfaces.alerts.EatReminder
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.core.interfaces.bolus.WizardExecutor
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.clientcontrol.FailureReason
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.rx.events.EventShowDialog
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.objects.runningMode.RunningModeGuard
import app.aaps.core.objects.wizard.BolusWizard
import app.aaps.shared.tests.TestBaseWithProfile
import app.aaps.ui.compose.wizardDialog.WizardDialogViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import kotlin.time.TimeMark
import kotlin.coroutines.CoroutineContext

/**
 * The calculator over upstream's real view model, arithmetic and dialogs. Only the executor, the pump, the records and the settings
 * are made up: ISF 50 mg/dL, IC 10 g, target 90 to 110, steps of 0.05 U, at most 10 U and 100 g.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class CalculatorTestBase : TestBaseWithProfile() {

    @Mock lateinit var runningModeGuard: RunningModeGuard
    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var uel: UserEntryLogger
    @Mock lateinit var automation: Automation
    @Mock lateinit var eatReminder: EatReminder
    @Mock lateinit var aps: APS
    @Mock lateinit var ads: AutosensDataStore
    @Mock lateinit var profile: EffectiveProfile

    protected val dispatcher = StandardTestDispatcher()

    /** The app's own scope runs beside the main thread. With one dispatcher for both, no test could see what they do to each other. */
    @OptIn(InternalCoroutinesApi::class)
    private inner class BesideMain(private val inner: TestDispatcher = StandardTestDispatcher(dispatcher.scheduler)) : CoroutineDispatcher(), Delay by inner {

        override fun dispatch(context: CoroutineContext, block: Runnable) = inner.dispatch(context) {
            isBesideMain = true
            try {
                block.run()
            } finally {
                isBesideMain = false
            }
        }
    }

    protected var isBesideMain = false
        private set
    private val scope = CoroutineScope(BesideMain())
    protected val executor = FakeExecutor(::master)
    /** Upstream's, over any screen, and those of the calculator, each from when it came up. */
    protected val dialogs = mutableListOf<Any>()

    protected class AdvisorQuestion(val onYes: () -> Unit, val onNo: () -> Unit, val onCancel: () -> Unit)
    protected class Confirmation(val confirmationLines: List<ConfirmationLine>, val closeAt: TimeMark, val onOk: () -> Unit, val onCancel: () -> Unit)
    protected val smb = MutableStateFlow(false)
    protected val targets = MutableSharedFlow<List<TT>>(extraBufferCapacity = 1)
    protected val boluses = MutableSharedFlow<List<BS>>(extraBufferCapacity = 1)
    private var trend: Double? = null
    private val glucoseStatusProvider = object : GlucoseStatusProvider {

        override val glucoseStatusData: GlucoseStatus? get() = trend?.let { GlucoseStatusSMB(0.0, shortAvgDelta = it) }
        override fun getGlucoseStatusData(allowOldData: Boolean) = glucoseStatusData
    }

    protected lateinit var upstream: WizardDialogViewModel
    protected lateinit var sut: CalculatorViewModel

    protected val state get() = sut.state.value!!

    @BeforeEach
    fun prepareCalculator() = runBlocking<Unit> {
        Dispatchers.setMain(dispatcher)
        units(GlucoseUnit.MGDL)
        whenever(profile.getTargetLowMgdl()).thenReturn(90.0)
        whenever(profile.getTargetHighMgdl()).thenReturn(110.0)
        whenever(profile.getIsfMgdlTimeFromMidnight(any())).thenReturn(50.0)
        whenever(profile.getIc()).thenReturn(10.0)
        whenever(profile.units).thenReturn(GlucoseUnit.MGDL)
        whenever(profile.iCfg).thenReturn(someICfg)
        whenever(profileFunction.getProfile()).thenReturn(profile)
        whenever(profileFunction.getProfileName()).thenReturn("Everyday")
        whenever(persistenceLayer.getLoopSensitivities(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.observeChanges(TT::class)).thenReturn(targets)
        whenever(persistenceLayer.observeChanges(BS::class)).thenReturn(boluses)
        whenever(persistenceLayer.observeChanges(CA::class)).thenReturn(MutableSharedFlow())
        whenever(persistenceLayer.observeChanges(TB::class)).thenReturn(MutableSharedFlow())
        whenever(persistenceLayer.observeChanges(EB::class)).thenReturn(MutableSharedFlow())
        whenever(persistenceLayer.observeChanges(EPS::class)).thenReturn(MutableSharedFlow())
        whenever(persistenceLayer.observeChanges(RM::class)).thenReturn(MutableSharedFlow())
        whenever(iobCobCalculator.ads).thenReturn(ads)
        whenever(profileFunction.getOriginalProfileName()).thenReturn("Everyday")
        whenever(activePlugin.activeAPS).thenReturn(aps)
        whenever(constraintsChecker.applyCarbsConstraints(any())).thenAnswer { ConstraintObject(minOf(100, it.getArgument<Constraint<Int>>(0).value()), aapsLogger) }
        whenever(constraintsChecker.applyBolusConstraints(any())).thenAnswer { ConstraintObject(minOf(10.0, it.getArgument<Constraint<Double>>(0).value()), aapsLogger) }
        whenever(constraintsChecker.getMaxBolusAllowed()).thenReturn(ConstraintObject(10.0, aapsLogger))
        whenever(constraintsChecker.getMaxCarbsAllowed()).thenReturn(ConstraintObject(100, aapsLogger))
        whenever(preferences.get(BooleanKey.OverviewUseBolusAdvisor)).thenReturn(false)
        whenever(preferences.get(BooleanNonKey.WizardIncludeTrend)).thenReturn(true)
        whenever(preferences.get(BooleanNonKey.WizardIncludeCob)).thenReturn(true)
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(100)
        whenever(preferences.get(IntKey.OverviewResetBolusPercentageTime)).thenReturn(16)
        whenever(preferences.get(IntKey.OverviewCarbsButtonIncrement1)).thenReturn(5)
        whenever(preferences.get(IntKey.OverviewCarbsButtonIncrement2)).thenReturn(10)
        whenever(preferences.get(IntKey.OverviewCarbsButtonIncrement3)).thenReturn(-10)
        whenever(commandQueue.smbBeingDelivered).thenReturn(smb)
        whenever(rh.gs(R.string.calculator_changed_meanwhile)).thenReturn(CHANGED)
        whenever(rh.gs(eq(R.string.calculator_not_given), any<String>())).thenAnswer { notGiven(it.getArgument(1)) }
        whenever(rh.gs(R.string.calculator_less_now)).thenReturn(LESS)
        whenever(rh.gs(R.string.calculator_less_suggested_now)).thenReturn(LESS_SUGGESTED)
        whenever(rh.gs(R.string.calculator_no_dose_now)).thenReturn(NO_DOSE)
        whenever(rh.gs(R.string.calculator_pump_not_ready)).thenReturn(NOT_READY)
        whenever(rh.gs(R.string.calculator_automatic_bolus)).thenReturn(AUTOMATIC)
        whenever(rh.gs(R.string.calculator_unclear)).thenReturn(UNCLEAR)
        whenever(rh.gs(R.string.calculator_record_unclear)).thenReturn(RECORD_UNCLEAR)
        testPumpPlugin.pumpDescription = PumpDescription().also { it.bolusStep = 0.05 }
        reading(110.0)
        trend(0.0)
        onBoard(bolus = 0.0, carbs = 0.0)
    }

    @AfterEach
    fun stop() {
        if (::sut.isInitialized) sut.viewModelScope.cancel()
        if (::upstream.isInitialized) upstream.viewModelScope.cancel()
        scope.cancel()
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    protected fun units(units: GlucoseUnit) {
        val mgdl = units == GlucoseUnit.MGDL
        whenever(profileFunction.getUnits()).thenReturn(units)
        whenever(preferences.get(StringKey.GeneralUnits)).thenReturn(units.asText)
        whenever(preferences.get(UnitDoubleKey.OverviewLowMark)).thenReturn(if (mgdl) 72.0 else 4.0)
        whenever(preferences.get(UnitDoubleKey.OverviewHighMark)).thenReturn(if (mgdl) 180.0 else 10.0)
    }

    private val dialogHost by lazy { scope.launch { rxBus.toFlow(EventShowDialog::class).collect { dialogs += it } } }

    /** Null: there is none. */
    protected fun reading(mgdl: Double?, ageMinutes: Long = 1) {
        val value = mgdl?.let { InMemoryGlucoseValue(timestamp = now - T.mins(ageMinutes).msecs(), value = it) }
        whenever(ads.lastBg()).thenReturn(value)
        whenever(ads.actualBg()).thenAnswer { value?.takeIf { it.timestamp > now - T.mins(9).msecs() } }
        runBlocking {
            whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(
                value?.let { GV(timestamp = it.timestamp, value = it.value, raw = null, noise = null, trendArrow = TrendArrow.FLAT, sourceSensor = SourceSensor.UNKNOWN) }
            )
        }
    }

    /** In mg/dL in 5 minutes. Null: not known. */
    protected fun trend(change: Double?) {
        trend = change
    }

    protected fun onBoard(bolus: Double, carbs: Double?) = runBlocking<Unit> {
        whenever(iobCobCalculator.calculateIobFromBolus()).thenAnswer { IobTotal(0).also { it.iob = bolus } }
        whenever(iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended()).thenAnswer { IobTotal(0) }
        whenever(iobCobCalculator.getCobInfo(any())).thenReturn(CobInfo(0, carbs, 0.0))
    }

    protected fun temporaryTarget(mgdl: Double?) = runBlocking<Unit> {
        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).thenReturn(
            mgdl?.let { TT(timestamp = now, reason = TT.Reason.ACTIVITY, highTarget = it, lowTarget = it, duration = T.mins(60).msecs()) }
        )
    }

    protected fun pumpRefuses(why: String?) = runBlocking<Unit> { whenever(runningModeGuard.rejectionMessage(any())).thenReturn(why) }

    /** What happens while the records are read, by upstream at opening and by us, and while a dose is calculated. */
    protected var atOpening: suspend () -> Unit = {}
    protected var whileReading: suspend () -> Unit = {}
    protected var whileCalculating: suspend () -> Unit = {}

    private inner class Records : PersistenceLayer by persistenceLayer {

        override suspend fun getLastGlucoseValue(): GV? {
            atOpening()
            return persistenceLayer.getLastGlucoseValue()
        }

        override suspend fun getTemporaryTargetActiveAt(timestamp: Long): TT? {
            whileReading()
            return persistenceLayer.getTemporaryTargetActiveAt(timestamp)
        }

        override suspend fun getLoopSensitivities(start: Long, end: Long): List<PersistenceLayer.LoopSensitivity> {
            whileCalculating()
            return persistenceLayer.getLoopSensitivities(start, end)
        }
    }

    private val records by lazy { Records() }
    private val wizards = {
        BolusWizard(
            aapsLogger, baseText, preferences, profileFunction, profileUtil, constraintsChecker, iobCobCalculator, dateUtil, config, uel, automation, eatReminder,
            glucoseStatusProvider, records, ch
        )
    }

    /** What the master works out from what it is asked, as `MasterActionExecutorImpl.prepareWizard()` does. */
    protected suspend fun master(inputs: MasterActionExecutor.WizardInputs): EventData.WizardDetail {
        val wizard = wizards().doCalc(
            inputs.profileName?.let { ProfileSealed.Pure(profileRepository.profile.value!!.getSpecificProfile(it)!!, activePlugin) } ?: profile, "", persistenceLayer.getTemporaryTargetActiveAt(now), inputs.carbs, iobCobCalculator.getCobInfo("").displayCob?.takeIf { inputs.useCob } ?: 0.0, inputs.bg,
            inputs.directCorrection, inputs.percentage, inputs.useBg, inputs.useCob, inputs.useIob, inputs.useIob, false, inputs.useTt, inputs.useTrend, inputs.alarm, inputs.notes, inputs.carbTime
        )
        val capped = wizard.calculatedTotalInsulin - wizard.insulinAfterConstraints >= 0.05
        return wizard.buildWizardDetail().copy(
            unclampedInsulin = if (capped) wizard.insulinAfterConstraints else wizard.unclampedCalculatedInsulin, eCarbsGrams = inputs.eCarbsGrams, eCarbsDelayMinutes = inputs.eCarbsDelayMinutes,
            eCarbsDurationHours = inputs.eCarbsDurationHours, carbTimeMinutes = inputs.carbTime, bolusStep = 0.05
        )
    }

    protected fun open(route: Map<String, String> = emptyMap()) {
        start(route)
        settle()
    }

    protected fun start(route: Map<String, String> = emptyMap()) {
        dialogHost
        upstream = WizardDialogViewModel(
            SavedStateHandle(route), wizards, constraintsChecker, profileFunction, profileUtil, profileRepository, activePlugin, ch, iobCobCalculator, records,
            preferences, config, baseText, dateUtil, decimalFormatter, aapsLogger, runningModeGuard, automation, executor, rxBus, scope, commandQueue
        )
        sut = CalculatorViewModel(
            upstream,
            DoseFlow(executor, runningModeGuard, automation, rxBus, baseText, rh, scope).also { it.clock = dispatcher.scheduler.timeSource },
            FactsReader(
                iobCobCalculator, glucoseStatusProvider, profileFunction, profileRepository, profileUtil, records, runningModeGuard, activePlugin, constraintsChecker, preferences, dateUtil
            ),
            Previewer(wizards, profileFunction, profileRepository, activePlugin, constraintsChecker, profileUtil, ch, aapsLogger),
            persistenceLayer, rxBus, preferences, rh
        )
        sut.viewModelScope.launch {
            sut.phase.collect {
                if (it is DoseFlow.Phase.AskingAdvisor) dialogs += AdvisorQuestion({ sut.onAdvisorAnswered(it, true) }, { sut.onAdvisorAnswered(it, false) }, { sut.onAdvisorCancelled(it) })
                if (it is DoseFlow.Phase.Confirming) dialogs += Confirmation(it.lines, it.closeAt, { sut.onConfirmed(it) }, { sut.onCancelled(it) })
            }
        }
        sut.onShown()
    }

    /** Lets everything that was started end, and the time run out in which the button waits for a changed dose. */
    protected fun settle() = pass(1_000)

    protected fun pass(ms: Long) {
        dispatcher.scheduler.advanceTimeBy(ms)
        dispatcher.scheduler.runCurrent()
    }

    /** The phone's clock goes on. */
    protected fun laterBy(minutes: Long) {
        now += T.mins(minutes).msecs()
        whenever(dateUtil.now()).thenReturn(now)
    }

    protected fun tap() {
        sut.onDose(state)
        dispatcher.scheduler.runCurrent()
    }

    /** What the user does in a dialog, as upstream's dialog host passes it on. */
    protected fun answer(what: suspend () -> Unit) {
        CoroutineScope(dispatcher).launch { what() }
        dispatcher.scheduler.runCurrent()
    }

    protected val confirmations get() = dialogs.filterIsInstance<Confirmation>()
    protected val advisorQuestions get() = dialogs.filterIsInstance<AdvisorQuestion>()

    /** On the screen, or on the one that comes after it. */
    protected val messages get() = sut.told.value + dialogs.filterIsInstance<EventShowDialog.Ok>().map { it.message }

    /** Answers as the master does, or with what a test puts here. */
    protected class FakeExecutor(master: suspend (MasterActionExecutor.WizardInputs) -> EventData.WizardDetail) : WizardExecutor {

        val asked = mutableListOf<MasterActionExecutor.WizardInputs>()
        val committed = mutableListOf<Long>()
        val discarded = mutableListOf<Long>()
        var onPrepare: suspend (id: Long) -> ActionProgress = { ActionProgress.Prepared(it, listOf(ConfirmationLine(ConfirmationRole.BOLUS, "dose $it")), wizardDetail = master(asked.last())) }
        var onCommit: ActionProgress = ActionProgress.Applied
        var beforeCommitAnswers: () -> Unit = {}

        override suspend fun prepare(source: WizardExecutor.WizardSource, label: String): ActionProgress {
            asked += (source as WizardExecutor.WizardSource.Manual).inputs
            return onPrepare(asked.size.toLong())
        }

        override suspend fun commit(bolusId: Long, asAdvisor: Boolean, source: Sources, label: String, correctionU: Double): ActionProgress {
            if (bolusId in discarded) return ActionProgress.Rejected(FailureReason.NoPendingBolus)
            committed += bolusId
            beforeCommitAnswers()
            return onCommit
        }

        override fun discard(bolusId: Long) {
            discarded += bolusId
        }

        fun neverAnswers() {
            onPrepare = { awaitCancellation() }
        }
    }

    protected companion object {

        const val CHANGED = "changed"
        const val LESS = "less"
        const val LESS_SUGGESTED = "less suggested"
        const val NO_DOSE = "no dose"
        const val NOT_READY = "pump not ready"
        const val AUTOMATIC = "automatic bolus"

        fun notGiven(why: String) = "nothing given: $why"
        const val UNCLEAR = "unclear"
        const val RECORD_UNCLEAR = "record unclear"
    }
}
