package app.aaps.plus.closedloop

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.SmbSwitch
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.database.Converters
import app.aaps.database.persistence.converters.fromDb
import app.aaps.database.persistence.converters.toDb
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import app.aaps.database.entities.APSResult as StoredResult

internal class HovorkaMpcCycleTest : TestBaseWithProfile() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var bgQualityCheck: BgQualityCheck
    @Mock lateinit var glucoseStatusCalculator: GlucoseStatusCalculatorSMB
    @Mock lateinit var pump: PumpWithConcentration
    @Mock lateinit var hovorkaRxBus: RxBus

    private lateinit var plugin: HovorkaMpcPlugin
    private lateinit var testProfile: EffectiveProfile
    private var clockNow: Long = 0L
    private var glucoseStatus: GlucoseStatusSMB? = null

    /** The SMB switch in force: a scene sets it, or the "Enable SMB" checkbox does. See [SmbSwitch]. */
    private var smbInForce: SmbSwitch.State = SmbSwitch.State(isOn = true, sceneName = null)
    private val testSmbSwitch = object : SmbSwitch {
        override fun inForce(): SmbSwitch.State = smbInForce
        override fun observe(): Flow<SmbSwitch.State> = flowOf(smbInForce)
    }

    private fun checkbox(isOn: Boolean) {
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(isOn)
        smbInForce = SmbSwitch.State(isOn, sceneName = null)
    }

    private fun sceneSets(isOn: Boolean, name: String = "Sport") {
        smbInForce = SmbSwitch.State(isOn, sceneName = name)
    }

    private fun readingAt(timestampMs: Long) =
        GV(timestamp = timestampMs, value = 120.0, raw = null, noise = null, trendArrow = TrendArrow.FLAT, sourceSensor = SourceSensor.UNKNOWN)

    /** The DB readings at these absolute timestamps, in any order; the query filters by range. */
    private suspend fun stubReadingsAt(timestamps: List<Long>) {
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenAnswer { invocation ->
            val from = invocation.getArgument<Long>(0)
            val to = invocation.getArgument<Long>(1)
            timestamps.filter { it in from..to }.map(::readingAt)
        }
    }

    /** Exactly these readings at offsets in minutes from [clockNow] (0 is the reading this cycle runs on). */
    private suspend fun readingsAtOffsets(vararg minutesFromNow: Double) {
        stubReadingsAt(minutesFromNow.map { clockNow + (it * 60_000.0).toLong() })
    }

    /**
     * A stream of readings every [spacingMinutes], with the newest (the reading this cycle runs on) at the
     * current [clockNow] and the one before it [gapBeforeCurrentMinutes] earlier. The default is an unbroken
     * 5-minute stream with the current reading at the cycle's clock.
     */
    private suspend fun readings(
        spacingMinutes: Double = 5.0,
        gapBeforeCurrentMinutes: Double = spacingMinutes
    ) {
        val spacingMs = (spacingMinutes * 60_000.0).toLong()
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenAnswer { invocation ->
            val from = invocation.getArgument<Long>(0)
            val to = invocation.getArgument<Long>(1)
            val currentMs = clockNow
            val times = mutableListOf(currentMs)
            if (spacingMs > 0) {
                var t = currentMs - (gapBeforeCurrentMinutes * 60_000.0).toLong()
                val oldest = currentMs - 55 * 60_000L
                while (t >= oldest) {
                    times.add(t)
                    t -= spacingMs
                }
            }
            times.filter { it in from..to }.map(::readingAt)
        }
    }

    @BeforeEach
    fun prepare() = runTest {
        clockNow = now
        whenever(dateUtil.now()).thenAnswer { clockNow }
        testProfile = object : EffectiveProfile by effectiveProfile {
            override fun getProfileIsfMgdl(): Double = 54.0
            override fun getIcTimeFromMidnight(timeAsSeconds: Int): Double = 30.0
            override fun getIsfMgdl(caller: String): Double = throw AssertionError("HovorkaMpc must use static getProfileIsfMgdl(), not dynamic getIsfMgdl($caller)")
            override fun getIc(): Double = throw AssertionError("HovorkaMpc must use static getIcTimeFromMidnight(), not dynamic getIc()")
        }
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0)
        stubBase()
        plugin = newEnabledPlugin()
    }

    private fun validGlucose(
        glucose: Double = 220.0,
        delta: Double = 12.0,
        date: Long = clockNow
    ) = GlucoseStatusSMB(
        glucose = glucose,
        delta = delta,
        shortAvgDelta = delta * 0.8,
        longAvgDelta = delta * 0.6,
        noise = 0.0,
        date = date
    )

    private suspend fun stubBase() {
        whenever(config.APS).thenReturn(true)
        whenever(config.isDev()).thenReturn(true)
        whenever(config.isEngineeringMode()).thenReturn(true)
        whenever(profileFunction.getProfile()).thenReturn(testProfile)
        whenever(bgQualityCheck.state).thenReturn(BgQualityCheck.State.FIVE_MIN_DATA)
        whenever(processedTbrEbData.getTempBasalIncludingConvertedExtended(any())).thenReturn(null)
        whenever(iobCobCalculator.calculateFromTreatmentsAndTemps(any(), any()))
            .thenReturn(IobTotal(time = clockNow, iob = 0.0, activity = 0.0))
        whenever(iobCobCalculator.getMealDataWithWaitingForCalculationFinish())
            .thenReturn(MealData(carbs = 0.0, mealCOB = 0.0))
        whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(5.0, aapsLogger))
        whenever(constraintsChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(10.0, aapsLogger))
        whenever(constraintsChecker.isSMBModeEnabled(any<Constraint<Boolean>>()))
            .thenAnswer { it.getArgument<Constraint<Boolean>>(0) }
        whenever(constraintsChecker.applyBolusConstraints(any()))
            .thenAnswer { it.getArgument<Constraint<Double>>(0) }
        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(5.0)
        whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(10.0)
        whenever(preferences.get(DoubleKey.SafetyMaxBolus)).thenReturn(5.0)
        whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(10.0)
        whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(10.0)
        whenever(preferences.get(IntKey.ApsMaxSmbFrequency)).thenReturn(3)
        whenever(preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb)).thenReturn(30)
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(true)
        smbInForce = SmbSwitch.State(isOn = true, sceneName = null)
        whenever(preferences.get(ClosedLoopDoubleKey.BodyWeight)).thenReturn(75.0)
        whenever(preferences.get(ClosedLoopDoubleKey.TotalDailyDose)).thenReturn(30.0)
        whenever(preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)).thenReturn(false)
        whenever(preferences.get(ClosedLoopBooleanKey.Diagnostics)).thenReturn(false)
        whenever(preferences.get(StringKey.SafetyAge)).thenReturn("adult")
        whenever(profileFunction.getUnits()).thenReturn(GlucoseUnit.MGDL)
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.model()).thenReturn(PumpType.GENERIC_AAPS)
        whenever(pump.serialNumber()).thenReturn("SIM-1")
        whenever(pump.baseBasalRate).thenReturn(PumpRate(1.0))
        whenever(pump.pumpDescription).thenReturn(
            PumpDescription().apply {
                tempAbsoluteStep = 0.05
                bolusStep = 0.05
            }
        )
        whenever(ch.fromPump(any<PumpRate>())).thenAnswer { it.getArgument<PumpRate>(0).cU }
        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).thenReturn(null)
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryBasalsActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getCarbsFromTimeNotExpanded(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.CANNULA_CHANGE), any()))
            .thenReturn(emptyList())
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenReturn(null)
        whenever(persistenceLayer.getEffectiveProfileSwitchesFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getOldestBolus()).thenReturn(null)
        whenever(persistenceLayer.getOldestTemporaryBasalRecord()).thenReturn(null)
        whenever(persistenceLayer.getOldestExtendedBolusRecord()).thenReturn(null)
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch())
            .thenReturn(effectiveProfileSwitch.copy(timestamp = clockNow - 8 * 3_600_000L))
        whenever(glucoseStatusCalculator.getGlucoseStatusData(any())).thenAnswer { glucoseStatus }
        readings()
    }

    private fun newPlugin(): HovorkaMpcPlugin = HovorkaMpcPlugin(
        aapsLogger = aapsLogger,
        rh = baseText,
        preferences = preferences,
        notificationManager = notificationManager,
        config = config,
        hardLimits = hardLimits,
        glucoseStatusCalculator = glucoseStatusCalculator,
        constraintsChecker = constraintsChecker,
        profileFunction = profileFunction,
        activePlugin = activePlugin,
        iobCobCalculator = iobCobCalculator,
        dateUtil = dateUtil,
        processedTbrEbData = processedTbrEbData,
        persistenceLayer = persistenceLayer,
        bgQualityCheck = bgQualityCheck,
        rxBus = hovorkaRxBus,
        apsResultProvider = apsResultProvider,
        ch = ch,
        historyReader = AapsHistoryReader(persistenceLayer),
        smbSwitch = testSmbSwitch
    )

    private suspend fun newEnabledPlugin(): HovorkaMpcPlugin = newPlugin().also {
        it.setPluginEnabled(PluginType.APS, true)?.join()
        assertThat(it.isEnabled()).isTrue()
    }

    private fun seedStaleResult() {
        plugin.lastAPSResult = apsResultProvider().with(
            RT(
                algorithm = APSResult.Algorithm.HOVORKA_MPC,
                runningDynamicIsf = false,
                rate = 3.0,
                duration = 30,
                units = 1.0
            )
        )
    }

    private suspend fun invokeAndAssertCleared(message: String) {
        seedStaleResult()
        plugin.invoke("test", false)
        assertWithMessage(message).that(plugin.lastAPSResult).isNull()
    }

    private fun StoredResult.throughItsColumns(): StoredResult =
        with(Converters()) { copy(algorithm = toAlgorithm(fromAlgorithm(algorithm))!!) }

    private fun APSResult.throughTheDatabase(): APSResult =
        toDb().throughItsColumns().fromDb { apsResultProvider() }

    private fun assertOnPumpStep(value: Double, step: Double) {
        val ratio = value / step
        assertThat(abs(ratio - round(ratio))).isAtMost(1e-6)
    }

    @Test
    fun `happy path produces Hovorka MPC decision, ui state, events and storage round trip`() = runTest {
        plugin.invoke("test", false)

        val result = plugin.lastAPSResult
        assertThat(result).isNotNull()
        val aps = result!!
        val rt = aps.rawData() as RT
        assertThat(aps.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(rt.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(rt.runningDynamicIsf).isFalse()
        assertThat(aps.variableSens).isNull()
        assertThat(rt.variable_sens).isNull()
        assertThat(rt.eventualBG).isNotNull()
        assertThat(rt.eventualBG!!.isFinite()).isTrue()
        assertThat(rt.targetBG).isNotNull()
        assertThat(rt.targetBG!!.isFinite()).isTrue()
        val iobPrediction = rt.predBGs?.IOB
        assertThat(iobPrediction).isNotNull()
        val iobPoints = iobPrediction!!
        assertThat(iobPoints.first()).isEqualTo(220)
        assertThat(iobPoints.size).isGreaterThan(1)

        assertThat(aps.isTempBasalRequested).isTrue()
        assertThat(aps.rate.isFinite()).isTrue()
        assertThat(aps.rate).isGreaterThan(1.0)
        assertThat(aps.duration).isGreaterThan(0)
        assertThat(aps.smb).isGreaterThan(0.0)
        assertThat(aps.isBolusRequested).isTrue()
        assertThat(rt.consoleError).isNull()
        assertThat(aps.scriptDebug).isNull()

        val ui = plugin.uiState.value
        assertThat(ui.lastRunTimeMs).isEqualTo(clockNow)
        val decision = checkNotNull(ui.decision)
        assertThat(decision.rateUph).isEqualTo(aps.rate)
        assertThat(decision.durationMinutes).isEqualTo(aps.duration)
        assertThat(decision.smbUnits).isEqualTo(rt.units)
        assertThat(ui.estimator).isNotNull()
        assertThat(ui.safety).isNotNull()
        assertThat(ui.safety!!.lgsActive).isFalse()
        assertThat(ui.setFailure.state).isEqualTo(SetFailureState.OK)
        assertThat(ui.statusMessage).isNull()

        verify(hovorkaRxBus).send(any<EventAPSCalculationFinished>())
        verify(hovorkaRxBus).send(any<EventOpenAPSUpdateGui>())

        val clone = aps.newAndClone()
        assertThat(clone.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(clone.variableSens).isNull()
        assertThat(clone.rate).isEqualTo(aps.rate)
        assertThat(clone.duration).isEqualTo(aps.duration)
        assertThat(clone.smb).isEqualTo(aps.smb)

        val stored = aps.throughTheDatabase()
        assertThat(stored.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(stored.variableSens).isNull()
        assertThat(stored.rate).isEqualTo(aps.rate)
        assertThat(stored.duration).isEqualTo(aps.duration)
        assertThat(stored.smb).isEqualTo(aps.smb)
    }

    @Test
    fun `diagnostics preference emits non-empty diagnostic lines only when enabled`() = runTest {
        whenever(preferences.get(ClosedLoopBooleanKey.Diagnostics)).thenReturn(true)
        plugin.invoke("test", false)

        val aps = plugin.lastAPSResult!!
        val rt = aps.rawData() as RT
        val lines = rt.consoleError
        assertThat(lines).isNotNull()
        val diagnosticLines = lines!!
        assertThat(diagnosticLines).isNotEmpty()
        assertThat(diagnosticLines.all { it.isNotBlank() }).isTrue()
        assertThat(aps.scriptDebug).isEqualTo(diagnosticLines)
    }

    @Test
    fun `disabled plugin clears stale result`() = runTest {
        plugin.setPluginEnabled(PluginType.APS, false)?.join()
        assertThat(plugin.isEnabled()).isFalse()
        invokeAndAssertCleared("disabled")
    }

    @Test
    fun `missing stale and future cgm clear stale result`() = runTest {
        glucoseStatus = null
        invokeAndAssertCleared("missing cgm")

        glucoseStatus = validGlucose(date = clockNow - 8 * 60_000L)
        invokeAndAssertCleared("stale cgm")

        glucoseStatus = validGlucose(date = clockNow + 61_000L)
        invokeAndAssertCleared("future cgm")
    }

    @Test
    fun `invalid and throwing cgm fail closed without crashing`() = runTest {
        for (value in listOf(0.0, -5.0, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN)) {
            glucoseStatus = validGlucose(glucose = value)
            whenever(glucoseStatusCalculator.getGlucoseStatusData(any())).thenAnswer { glucoseStatus }
            readings()
            assertWithMessage("getGlucoseStatusData($value)").that(plugin.getGlucoseStatusData(false)).isNull()
            invokeAndAssertCleared("invalid glucose $value")
        }

        whenever(glucoseStatusCalculator.getGlucoseStatusData(any()))
            .thenThrow(IllegalArgumentException("non-finite glucose"))
        assertThat(plugin.getGlucoseStatusData(false)).isNull()
        invokeAndAssertCleared("throwing glucose status")
    }

    @Test
    fun `non-finite and invalid inputs abort before ConstraintObject clamping`() = runTest {
        val nonFinite = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)

        suspend fun expectAbort(name: String, mutate: suspend () -> Unit) {
            glucoseStatus = validGlucose()
            stubBase()
            mutate()
            invokeAndAssertCleared(name)
        }

        for (bad in nonFinite) {
            expectAbort("maxIob=$bad") {
                whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(bad, aapsLogger))
            }
            expectAbort("maxBasal=$bad") {
                whenever(constraintsChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(bad, aapsLogger))
            }
            expectAbort("maxBolus=$bad") {
                whenever(constraintsChecker.applyBolusConstraints(any())).thenReturn(ConstraintObject(bad, aapsLogger))
            }
            expectAbort("safetyMaxBolusPreference=$bad") {
                whenever(preferences.get(DoubleKey.SafetyMaxBolus)).thenReturn(bad)
            }
            expectAbort("bodyWeight=$bad") {
                whenever(preferences.get(ClosedLoopDoubleKey.BodyWeight)).thenReturn(bad)
            }
            expectAbort("tdd=$bad") {
                whenever(preferences.get(ClosedLoopDoubleKey.TotalDailyDose)).thenReturn(bad)
            }
            expectAbort("iob=$bad") {
                whenever(iobCobCalculator.calculateFromTreatmentsAndTemps(any(), any()))
                    .thenReturn(IobTotal(time = clockNow, iob = bad, activity = 0.0))
            }
            expectAbort("mealCOB=$bad") {
                whenever(iobCobCalculator.getMealDataWithWaitingForCalculationFinish())
                    .thenReturn(MealData(carbs = 0.0, mealCOB = bad))
            }
            expectAbort("pumpBaseBasal=$bad") {
                whenever(ch.fromPump(any<PumpRate>())).thenReturn(bad)
            }
        }

        expectAbort("negative safetyMaxBolusPreference") {
            whenever(preferences.get(DoubleKey.SafetyMaxBolus)).thenReturn(-1.0)
        }
        expectAbort("zero bodyWeight") {
            whenever(preferences.get(ClosedLoopDoubleKey.BodyWeight)).thenReturn(0.0)
        }
        expectAbort("negative bodyWeight") {
            whenever(preferences.get(ClosedLoopDoubleKey.BodyWeight)).thenReturn(-1.0)
        }
        expectAbort("negative tdd") {
            whenever(preferences.get(ClosedLoopDoubleKey.TotalDailyDose)).thenReturn(-1.0)
        }
        expectAbort("negative maxBasal") {
            whenever(constraintsChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(-1.0, aapsLogger))
        }
        expectAbort("negative maxBolus") {
            whenever(constraintsChecker.applyBolusConstraints(any())).thenReturn(ConstraintObject(-1.0, aapsLogger))
        }
    }

    @Test
    fun `concurrent invokes serialize under cycle mutex without overlapping`() = runTest {
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)

        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).doSuspendableAnswer {
            val call = calls.incrementAndGet()
            val current = active.incrementAndGet()
            maxActive.accumulateAndGet(current) { left, right -> max(left, right) }
            if (call == 1) firstEntered.complete(Unit) else secondEntered.complete(Unit)
            release.await()
            active.decrementAndGet()
            null
        }

        val first = launch { plugin.invoke("loop", false) }
        firstEntered.await()
        val secondStarted = CompletableDeferred<Unit>()
        val second = launch {
            secondStarted.complete(Unit)
            plugin.invoke("ui", false)
        }
        secondStarted.await()
        val enteredWhileFirstHeld = withContext(Dispatchers.Default) {
            withTimeoutOrNull(250) { secondEntered.await() } != null
        }
        assertThat(enteredWhileFirstHeld).isFalse()

        release.complete(Unit)
        first.join()
        second.join()

        assertThat(calls.get()).isEqualTo(2)
        assertThat(maxActive.get()).isEqualTo(1)
        assertThat(plugin.lastAPSResult).isNotNull()
    }

    @Test
    fun `lgs suppresses smb and caps tbr at scheduled basal`() = runTest {
        whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(0.0, aapsLogger))
        plugin.invoke("test", false)

        val aps = plugin.lastAPSResult
        assertThat(aps).isNotNull()
        val result = aps!!
        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(plugin.uiState.value.safety!!.lgsActive).isTrue()
    }

    @Test
    fun `smb disabled suppresses smb while still producing tbr`() = runTest {
        whenever(constraintsChecker.isSMBModeEnabled(any<Constraint<Boolean>>()))
            .thenReturn(ConstraintObject(false, aapsLogger))
        plugin.invoke("test", false)

        val aps = plugin.lastAPSResult
        assertThat(aps).isNotNull()
        val result = aps!!
        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.isTempBasalRequested).isTrue()
        assertThat(result.rate.isFinite()).isTrue()
        assertThat(result.rate).isAtLeast(0.0)
        assertThat(result.duration).isGreaterThan(0)
        assertThat(plugin.uiState.value.safety!!.smbAllowed).isFalse()
    }

    private suspend fun smbOfThisRun(): Double {
        plugin.invoke("test", false)
        val aps = checkNotNull(plugin.lastAPSResult)
        return aps.smb
    }

    /** A scene that sets SMB decides while it runs; the checkbox is neither read nor written. See [SmbSwitch]. */
    @Test
    fun `a scene that turns smb off stops the smb although the checkbox is on`() = runTest {
        checkbox(isOn = true)
        sceneSets(isOn = false)

        assertThat(smbOfThisRun()).isEqualTo(0.0)
        assertThat(plugin.uiState.value.safety!!.smbAllowed).isFalse()
        assertThat((plugin.lastAPSResult!!.rawData() as RT).smbAllowed).isFalse()
    }

    @Test
    fun `a scene that turns smb on gives an smb although the checkbox is off`() = runTest {
        checkbox(isOn = false)
        sceneSets(isOn = true)

        assertThat(smbOfThisRun()).isGreaterThan(0.0)
        assertThat((plugin.lastAPSResult!!.rawData() as RT).smbAllowed).isTrue()
    }

    /** Once the scene has ended the switch is the checkbox again, with nothing to put back. */
    @Test
    fun `when the scene has ended the checkbox decides again`() = runTest {
        checkbox(isOn = true)
        sceneSets(isOn = false)
        assertThat(smbOfThisRun()).isEqualTo(0.0)

        checkbox(isOn = true)
        assertThat(smbOfThisRun()).isGreaterThan(0.0)
    }

    @Test
    fun `the smb constraint says which scene turned smb off`() = runTest {
        sceneSets(isOn = false, name = "Sport")
        val constraint = plugin.isSMBModeEnabled(ConstraintObject(true, aapsLogger))

        assertThat(constraint.value()).isFalse()
        assertThat(constraint.getReasons()).contains("Sport")
    }

    /**
     * 4.0.2 runs the loop also when the last hour holds few readings. The first reading after a gap runs on the
     * safe fallback: basal capped at the scheduled rate, no SMB.
     */
    @Test
    fun `the first reading after a cgm gap caps the basal and gives no smb`() = runTest {
        readings(gapBeforeCurrentMinutes = 35.0)

        plugin.invoke("test", false)

        val result = checkNotNull(plugin.lastAPSResult)
        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat((result.rawData() as RT).smbAllowed).isFalse()
        assertThat(result.reason).contains("CGM_GAP")
        // The cycle counts as one in a gap, so the estimator does not assimilate this reading as one of a
        // stream and the supervisor's stale branch holds the delivery
        assertThat(plugin.uiState.value.safety!!.violations).contains("STALE_OR_MISSING_CGM")
    }

    @Test
    fun `no readings at all before this one count as a gap`() = runTest {
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenReturn(emptyList())

        plugin.invoke("test", false)

        val result = checkNotNull(plugin.lastAPSResult)
        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
    }

    private suspend fun runCycle(): APSResult {
        plugin.invoke("test", false)
        return checkNotNull(plugin.lastAPSResult)
    }

    private fun APSResult.smbWasAllowed(): Boolean = (rawData() as RT).smbAllowed == true

    /**
     * AAPS makes the readings in between up once the spacing passes 8 whole minutes (`createBucketedData5min`
     * marks them `filledGap`) and `DeltaCalculator` reads them unfiltered, so above the approved 10-minute
     * threshold no SMB goes out. The basal authority stays: that rule only takes the SMB away.
     */
    @Test
    fun `readings more than ten minutes apart suppress the smb but leave the basal`() = runTest {
        readings(gapBeforeCurrentMinutes = 12.0, spacingMinutes = 5.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        assertThat(result.reason).contains("made up")
        // Not the basal hold: the rate may still go above the scheduled 1.00 U/h
        assertThat(result.rate).isGreaterThan(1.0)
    }

    @Test
    fun `exactly ten minutes is still a stream`() = runTest {
        readings(gapBeforeCurrentMinutes = 10.0, spacingMinutes = 10.0)

        val result = runCycle()

        assertThat(result.smb).isGreaterThan(0.0)
        assertThat(result.smbWasAllowed()).isTrue()
    }

    /** Exactly 20 minutes is not yet the basal hold, which needs more than 20. */
    @Test
    fun `exactly twenty minutes suppresses the smb only`() = runTest {
        readings(gapBeforeCurrentMinutes = 20.0, spacingMinutes = 5.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isGreaterThan(1.0)
    }

    @Test
    fun `just over twenty minutes holds the delivery at the scheduled basal`() = runTest {
        readings(gapBeforeCurrentMinutes = 20.5, spacingMinutes = 5.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
    }

    @Test
    fun `a one-minute sensor runs the normal cycle`() = runTest {
        readings(gapBeforeCurrentMinutes = 1.0, spacingMinutes = 1.0)

        val result = runCycle()

        assertThat(result.smb).isGreaterThan(0.0)
        assertThat(result.smbWasAllowed()).isTrue()
    }

    /** The query answers newest first, but a backfill can arrive in any order and repeat a time. */
    @Test
    fun `backfilled and out-of-order readings are judged by their times`() = runTest {
        readingsAtOffsets(-15.0, -5.0, -25.0, -10.0, 0.0, -5.0, -20.0, -30.0)

        val result = runCycle()

        assertThat(result.smb).isGreaterThan(0.0)
        assertThat(result.smbWasAllowed()).isTrue()
    }

    /** A backfill that left a hole inside the delta window is still a hole, whatever order it arrived in. */
    @Test
    fun `a hole inside the delta window suppresses the smb whatever the order`() = runTest {
        readingsAtOffsets(0.0, -20.0, -5.0, -17.0, -25.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
    }

    /**
     * A hole whose newer reading is inside the delta window must measure the whole spacing to its predecessor.
     * Clipping at the 20-minute window edge turned the 29.9-minute hole into 9.9 minutes and let the SMB out
     * while AAPS had interpolated a bucket around T-15.1 that `shortAvgDelta` consumes.
     */
    @Test
    fun `a hole starting inside the delta window measures the full spacing to its predecessor`() = runTest {
        readingsAtOffsets(0.0, -5.0, -10.1, -40.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        // SMB only: the basal authority is untouched
        assertThat(result.rate).isGreaterThan(1.0)
    }

    @Test
    fun `a missing predecessor for a reading inside the delta window suppresses the smb`() = runTest {
        readingsAtOffsets(0.0, -5.0, -10.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        assertThat(result.rate).isGreaterThan(1.0)
    }

    /**
     * The bucketed `glucoseStatus.date` can be later than the current raw reading. Its own DB row must not be
     * taken as a predecessor, or a >20-minute gap behind it is hidden and the basal hold is skipped.
     */
    @Test
    fun `a bucket timestamp up to 90 seconds after the reading does not hide a gap`() = runTest {
        // 5-minute path: bucket is 90 s after the newest raw reading, which is 35 minutes after its predecessor
        readingsAtOffsets(-1.5, -36.5, -41.5, -46.5)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(result.reason).contains("CGM_GAP")
    }

    /** Same for the recalculated path, whose newest bucket can be up to 30 s after the reading it holds. */
    @Test
    fun `a recalculated bucket timestamp ahead of the reading does not hide a gap`() = runTest {
        readingsAtOffsets(-0.5, -35.5, -40.5, -45.5)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(result.reason).contains("CGM_GAP")
    }

    /** A normal stream with the bucket timestamp shifted later must not be mistaken for a gap. */
    @Test
    fun `a shifted bucket timestamp on an unbroken stream keeps the normal cycle`() = runTest {
        val times = mutableListOf(clockNow - 90_000L)
        var t = clockNow - 90_000L - 60_000L
        while (t >= clockNow - 50 * 60_000L) {
            times.add(t)
            t -= 60_000L
        }
        stubReadingsAt(times)

        val result = runCycle()

        assertThat(result.smb).isGreaterThan(0.0)
        assertThat(result.smbWasAllowed()).isTrue()
    }

    /**
     * The recalculated path can also stamp the newest bucket up to 4.5 minutes before the raw reading. That
     * shift must not make a 22-minute gap look like 17.5 minutes and skip the basal hold.
     */
    @Test
    fun `a bucket timestamp behind the reading does not hide a gap`() = runTest {
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = clockNow - (4.5 * 60_000.0).toLong())
        readingsAtOffsets(0.0, -22.0, -27.0, -32.0, -37.0, -42.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(result.reason).contains("CGM_GAP")
    }

    @Test
    fun `a newer row written after bucketing does not mask a gap behind the current reading`() = runTest {
        val bucketMs = clockNow
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = bucketMs)
        clockNow = bucketMs + (4.5 * 60_000.0).toLong()
        stubReadingsAt(listOf(bucketMs - 30 * 60_000L, bucketMs, bucketMs + 4 * 60_000L))

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(result.reason).contains("CGM_GAP")
        assertThat(plugin.uiState.value.safety!!.violations).contains("STALE_OR_MISSING_CGM")
    }

    @Test
    fun `a future dated row beyond the skew bound does not mask a gap`() = runTest {
        val bucketMs = clockNow
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = bucketMs)
        stubReadingsAt(listOf(bucketMs - 30 * 60_000L, bucketMs, bucketMs + 4 * 60_000L))

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isAtMost(1.0 + 1e-6)
        assertThat(result.reason).contains("CGM_GAP")
        assertThat(plugin.uiState.value.safety!!.violations).contains("STALE_OR_MISSING_CGM")
    }

    /**
     * The cycles after a long gap: the basal authority comes back at once, the SMB only when the window the
     * deltas are averaged over holds no made-up reading any more.
     */
    @Test
    fun `the cycles after a gap keep the smb off until the delta window is clean`() = runTest {
        // The gap ran from 40 to 5 minutes ago, so the cycle before this one was the first reading after it.
        readingsAtOffsets(0.0, -5.0, -40.0)
        val secondCycle = runCycle()
        assertThat(secondCycle.smb).isEqualTo(0.0)
        assertThat(secondCycle.smbWasAllowed()).isFalse()
        // Basal authority is back: this is no longer the cycle in the gap
        assertThat(secondCycle.rate).isGreaterThan(1.0)

        // Later, with the window full of real readings again
        clockNow += 10 * 60_000L
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = clockNow)
        readings()
        val laterCycle = runCycle()
        assertThat(laterCycle.smbWasAllowed()).isTrue()
    }

    /**
     * Walking through the cycles after a 35-minute gap with the raw stream growing by one reading each cycle:
     * basal authority returns on the second cycle, SMB stays off while the gap boundary is inside the 20-minute
     * window, and comes back once the window holds only post-gap readings.
     */
    @Test
    fun `the smb returns only after the gap boundary leaves the delta window`() = runTest {
        val gapEnd = clockNow
        val preGap = listOf(-35.0, -40.0, -45.0).map { gapEnd + (it * 60_000.0).toLong() }
        suspend fun cycleAt(offsetMinutes: Double) {
            clockNow = gapEnd + (offsetMinutes * 60_000.0).toLong()
            glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = clockNow)
            val postGap = generateSequence(0.0) { it + 5.0 }.takeWhile { it <= offsetMinutes }
                .map { gapEnd + (it * 60_000.0).toLong() }
                .toList()
            stubReadingsAt(postGap + preGap)
            val result = runCycle()
            assertThat(result.smbWasAllowed()).isFalse()
            if (offsetMinutes >= 5.0) {
                assertThat(result.rate).isGreaterThan(1.0)
            }
        }

        cycleAt(0.0)   // first reading after the gap: basal hold
        cycleAt(5.0)
        cycleAt(10.0)
        cycleAt(15.0)
        cycleAt(20.0)

        clockNow = gapEnd + 25 * 60_000L
        glucoseStatus = validGlucose(glucose = 220.0, delta = 12.0, date = clockNow)
        stubReadingsAt(
            generateSequence(0.0) { it + 5.0 }.takeWhile { it <= 25.0 }
                .map { gapEnd + (it * 60_000.0).toLong() }.toList() + preGap
        )
        val clean = runCycle()
        assertThat(clean.smbWasAllowed()).isTrue()
        assertThat(clean.smb).isGreaterThan(0.0)
    }

    /** The supervisor and the mapper can still take the SMB away; the published flag has to follow them. */
    @Test
    fun `a run the smb gate blocked does not say smb was allowed`() = runTest {
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(
            listOf(BS(timestamp = clockNow - 60_000L, utcOffset = 0L, amount = 0.3, type = BS.Type.SMB, iCfg = someICfg))
        )

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
    }

    @Test
    fun `a run below the hypo floor does not say smb was allowed`() = runTest {
        glucoseStatus = validGlucose(glucose = 78.0, delta = -3.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        assertThat(plugin.uiState.value.safety!!.smbAllowed).isFalse()
    }

    /** A hold at a high glucose must not be logged as a low-glucose suspend. */
    @Test
    fun `the gap hold does not claim a hypo suspend`() = runTest {
        readings(gapBeforeCurrentMinutes = 35.0)

        val result = runCycle()

        assertThat(result.reason).contains("CGM_GAP")
        assertThat(result.reason).doesNotContain("Low-glucose suspend")
        assertThat(result.reason).doesNotContain("hypo")
    }

    /** A low reading right after a gap suspends; it must not merely be capped at the scheduled basal. */
    @Test
    fun `a low reading after a gap suspends`() = runTest {
        readings(gapBeforeCurrentMinutes = 35.0)
        glucoseStatus = validGlucose(glucose = 68.0, delta = -4.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.smbWasAllowed()).isFalse()
        assertThat(result.rate).isWithin(1e-6).of(0.0)
    }

    @Test
    fun `a reading at 4_5 mmol_l after a gap also suspends`() = runTest {
        readings(gapBeforeCurrentMinutes = 35.0)
        glucoseStatus = validGlucose(glucose = 81.0, delta = -2.0)

        val result = runCycle()

        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate).isWithin(1e-6).of(0.0)
    }

    @Test
    fun `an unbroken stream of readings runs the normal cycle`() = runTest {
        readings()

        plugin.invoke("test", false)

        val result = checkNotNull(plugin.lastAPSResult)
        assertThat(result.rate > 1.0 + 1e-6 || result.smb > 0.0).isTrue()
        assertThat((result.rawData() as RT).smbAllowed).isTrue()
    }

    @Test
    fun `tempBasalFallback passes false to smb permission and suppresses smb`() = runTest {
        var capturedStart: Boolean? = null
        whenever(constraintsChecker.isSMBModeEnabled(any<Constraint<Boolean>>())).thenAnswer {
            val constraint = it.getArgument<Constraint<Boolean>>(0)
            capturedStart = constraint.value()
            ConstraintObject(true, aapsLogger)
        }

        plugin.invoke("test", true)

        assertThat(capturedStart).isFalse()
        val aps = plugin.lastAPSResult
        assertThat(aps).isNotNull()
        val result = aps!!
        assertThat(result.smb).isEqualTo(0.0)
        assertThat(result.rate.isFinite()).isTrue()
        assertThat(result.duration).isGreaterThan(0)
        assertThat(plugin.uiState.value.safety!!.tempBasalFallback).isTrue()
        assertThat(plugin.uiState.value.safety!!.smbAllowed).isFalse()
    }

    @Test
    fun `post-quantisation joint tbr and smb exposure stays within remaining max iob`() = runTest {
        whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(2.0, aapsLogger))
        whenever(iobCobCalculator.calculateFromTreatmentsAndTemps(any(), any()))
            .thenReturn(IobTotal(time = clockNow, iob = 1.6, activity = 0.0))
        plugin.invoke("test", false)

        val aps = plugin.lastAPSResult
        assertThat(aps).isNotNull()
        val result = aps!!
        assertThat(result.isTempBasalRequested).isTrue()
        val durationHours = result.duration / 60.0
        val positiveTbrDeviation = max(0.0, (result.rate - 1.0) * durationHours)
        assertThat(positiveTbrDeviation + result.smb).isAtMost(0.4 + 1e-6)
        assertOnPumpStep(result.rate, 0.05)
        assertOnPumpStep(result.smb, 0.05)
    }

    private suspend fun lgsCappedRate(pumpBaseBasal: Double, insulinBasal: Double): Double {
        glucoseStatus = validGlucose(glucose = 300.0, delta = 15.0)
        stubBase()
        whenever(pump.baseBasalRate).thenReturn(PumpRate(pumpBaseBasal))
        whenever(ch.fromPump(any<PumpRate>())).thenReturn(insulinBasal)
        whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(0.0, aapsLogger))
        val fresh = newEnabledPlugin()
        fresh.invoke("test", false)
        val result = fresh.lastAPSResult
        assertThat(result).isNotNull()
        return result!!.rate
    }

    @Test
    fun `base basal is scaled into insulin units through ConcentrationHelper`() = runTest {
        assertThat(lgsCappedRate(pumpBaseBasal = 0.5, insulinBasal = 1.0)).isWithin(1e-6).of(1.0)
        assertThat(lgsCappedRate(pumpBaseBasal = 2.0, insulinBasal = 1.0)).isWithin(1e-6).of(1.0)
        assertThat(lgsCappedRate(pumpBaseBasal = 1.0, insulinBasal = 2.0)).isWithin(1e-6).of(2.0)
    }

    @Test
    fun `sustained hyperglycaemia detects set failure ignores pre-episode cannula change and clears on new cannula change`() = runTest {
        val deliveredBoluses = mutableListOf<BS>()
        val deliveredTemps = mutableListOf<TB>()
        val start = clockNow
        val preEpisodeSiteChange = TE(
            timestamp = start - 2 * 3_600_000L,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val siteChanges = mutableListOf(preEpisodeSiteChange)

        whenever(persistenceLayer.getBolusesFromTime(any(), any()))
            .doSuspendableAnswer { deliveredBoluses.toList() }
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any()))
            .doSuspendableAnswer { deliveredTemps.toList() }
        whenever(persistenceLayer.getTemporaryBasalsActiveAt(any()))
            .doSuspendableAnswer { emptyList<TB>() }
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.CANNULA_CHANGE), eq(false)))
            .doSuspendableAnswer { siteChanges.sortedByDescending { it.timestamp } }

        val stepMs = 5 * 60_000L
        var detectedStep = -1
        for (step in 0 until 60) {
            clockNow = start + step * stepMs
            glucoseStatus = validGlucose(glucose = 280.0, delta = 0.0, date = clockNow)
            plugin.invoke("loop", false)
            val result = plugin.lastAPSResult
            assertWithMessage("step=$step").that(result).isNotNull()
            val aps = result!!
            if (aps.smb > 0.0) {
                deliveredBoluses += BS(
                    timestamp = clockNow,
                    utcOffset = 0L,
                    amount = aps.smb,
                    type = BS.Type.SMB,
                    iCfg = someICfg
                )
            }
            if (aps.isTempBasalRequested && aps.rate > 0.0 && aps.duration > 0) {
                deliveredTemps += TB(
                    timestamp = clockNow,
                    utcOffset = 0L,
                    type = TB.Type.NORMAL,
                    isAbsolute = true,
                    rate = aps.rate,
                    duration = aps.duration * 60_000L
                )
            }
            if (plugin.uiState.value.setFailure.state == SetFailureState.DETECTED) {
                detectedStep = step
                break
            }
        }
        assertThat(detectedStep).isAtLeast(0)
        assertThat(plugin.uiState.value.setFailure.state).isEqualTo(SetFailureState.DETECTED)

        // An older pre-episode CANNULA_CHANGE still inside the lookback window must NOT clear DETECTED.
        clockNow = start + (detectedStep + 1) * stepMs
        glucoseStatus = validGlucose(glucose = 280.0, delta = 0.0, date = clockNow)
        plugin.invoke("loop", false)
        val capped = plugin.lastAPSResult
        assertThat(capped).isNotNull()
        val bounded = capped!!
        assertThat(bounded.smb).isEqualTo(0.0)
        assertThat(bounded.rate).isAtMost(1.0 + 1e-6)
        assertThat(plugin.uiState.value.setFailure.state).isEqualTo(SetFailureState.DETECTED)

        // Logging a new AAPS Site Change (TE.Type.CANNULA_CHANGE) automatically clears DETECTED and resumes dosing.
        clockNow += stepMs
        siteChanges += TE(
            timestamp = clockNow - 60_000L,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        glucoseStatus = validGlucose(glucose = 300.0, delta = 12.0, date = clockNow)
        plugin.invoke("loop", false)
        val afterChange = plugin.lastAPSResult
        assertThat(afterChange).isNotNull()
        val resumed = afterChange!!
        assertThat(resumed.rate > 1.0 + 1e-6 || resumed.smb > 0.0).isTrue()
        assertThat(plugin.uiState.value.setFailure.state).isEqualTo(SetFailureState.OK)
    }

    @Test
    fun `unannounced meals toggle skips or reads announced carbs`() = runTest {
        val carb = CA(timestamp = clockNow - 10 * 60_000L, utcOffset = 0L, duration = 0L, amount = 30.0)
        whenever(persistenceLayer.getCarbsFromTimeNotExpanded(any(), any())).thenReturn(listOf(carb))
        whenever(preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)).thenReturn(true)
        clearInvocations(persistenceLayer)
        plugin.invoke("test", false)
        assertThat(plugin.lastAPSResult).isNotNull()
        verify(persistenceLayer, never()).getCarbsFromTimeNotExpanded(any(), any())

        clearInvocations(persistenceLayer)
        whenever(preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)).thenReturn(false)
        clockNow += 5 * 60_000L
        glucoseStatus = validGlucose(date = clockNow)
        plugin.invoke("test", false)
        assertThat(plugin.lastAPSResult).isNotNull()
        verify(persistenceLayer, times(1)).getCarbsFromTimeNotExpanded(any(), any())
    }

    @Test
    fun `empty or fresh history enforces cold-start cap until coverage matures`() = runTest {
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch()).thenReturn(null)
        plugin.invoke("cold-empty", false)
        val emptyResult = checkNotNull(plugin.lastAPSResult)
        assertThat(emptyResult.smb).isEqualTo(0.0)
        assertThat(emptyResult.rate).isAtMost(1.0 + 1e-6)

        clockNow += 5 * 60_000L
        glucoseStatus = validGlucose(date = clockNow)
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch())
            .thenReturn(effectiveProfileSwitch.copy(timestamp = clockNow - 60 * 60_000L))
        plugin.invoke("cold-fresh", false)
        val freshResult = checkNotNull(plugin.lastAPSResult)
        assertThat(freshResult.smb).isEqualTo(0.0)
        assertThat(freshResult.rate).isAtMost(1.0 + 1e-6)

        clockNow += 5 * 60_000L
        glucoseStatus = validGlucose(date = clockNow)
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch())
            .thenReturn(effectiveProfileSwitch.copy(timestamp = clockNow - 240 * 60_000L))
        plugin.invoke("cold-mature", false)
        val matureResult = checkNotNull(plugin.lastAPSResult)
        assertThat(matureResult.rate > 1.0 + 1e-6 || matureResult.smb > 0.0).isTrue()
    }

    @Test
    fun `unconstrained Double MAX_VALUE sentinels and non-finite max iob or max basal preferences abort cleanly`() = runTest {
        suspend fun expectAbort(name: String, mutate: suspend () -> Unit) {
            glucoseStatus = validGlucose()
            stubBase()
            mutate()
            invokeAndAssertCleared(name)
        }

        expectAbort("unconstrained maxIob sentinel") {
            whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(Double.MAX_VALUE, aapsLogger))
        }
        expectAbort("unconstrained maxBasal sentinel") {
            whenever(constraintsChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(Double.MAX_VALUE, aapsLogger))
        }
        expectAbort("unconstrained maxBolus sentinel") {
            whenever(constraintsChecker.applyBolusConstraints(any())).thenReturn(ConstraintObject(Double.MAX_VALUE, aapsLogger))
        }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0)) {
            expectAbort("ApsSmbMaxIob=$bad") {
                whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(bad)
            }
        }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -1.0)) {
            expectAbort("ApsMaxBasal=$bad") {
                whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(bad)
            }
        }
    }

    @Test
    fun `onStop clears lastAPSResult and resets controller state`() = runTest {
        plugin.invoke("before-stop", false)
        assertThat(plugin.lastAPSResult).isNotNull()

        plugin.onStop()

        assertThat(plugin.lastAPSResult).isNull()
        assertThat(plugin.uiState.value.setFailure.state).isEqualTo(SetFailureState.OK)
    }

    @Test
    fun `switching active pump resets controller state cleanly`() = runTest {
        whenever(preferences.get(ClosedLoopBooleanKey.Diagnostics)).thenReturn(true)
        plugin.invoke("pump-a", false)
        val firstDiag = (plugin.lastAPSResult!!.rawData() as RT).consoleError!!.joinToString("\n")
        assertThat(firstDiag).contains("rebuilt=true")

        clockNow += 5 * 60_000L
        glucoseStatus = validGlucose(date = clockNow)
        plugin.invoke("pump-a-next", false)
        val samePumpDiag = (plugin.lastAPSResult!!.rawData() as RT).consoleError!!.joinToString("\n")
        assertThat(samePumpDiag).contains("rebuilt=false")

        // Switch pump serial while keeping the EXACT same glucose timestamp: reset must run before
        // isNewReading is computed so the first post-switch cycle still processes the reading as new.
        whenever(pump.serialNumber()).thenReturn("SIM-2")
        val sameReadingDate = glucoseStatus!!.date
        glucoseStatus = validGlucose(glucose = 240.0, delta = 15.0, date = sameReadingDate)
        plugin.invoke("pump-b", false)
        val switchedDiag = (plugin.lastAPSResult!!.rawData() as RT).consoleError!!.joinToString("\n")
        assertThat(switchedDiag).contains("rebuilt=true")
        assertThat(switchedDiag).contains("estBg=240.0")
    }

    @Test
    fun `validateCommand rejects smb exceeding remaining iob on no-change and cancel tbr`() {
        val constraints = MpcConstraints(
            scheduledBasalUph = 1.0,
            maxBasalUph = 5.0,
            maxDailyBasalUph = 1.0,
            maxBolusUnits = 5.0,
            maxIobUnits = 2.0,
            currentAppIobUnits = 1.8,
            smbAllowed = true
        )
        val noChangeExcessSmb = ActuationCommand(
            rateUph = null,
            durationMinutes = null,
            bolusUnits = 0.35,
            eventualBgMgdl = 130.0,
            targetBgMgdl = 110.0,
            valid = true
        )
        val cancelExcessSmb = ActuationCommand(
            rateUph = 0.0,
            durationMinutes = 0,
            bolusUnits = 0.35,
            eventualBgMgdl = 130.0,
            targetBgMgdl = 110.0,
            valid = true
        )
        val allowedSmb = ActuationCommand(
            rateUph = null,
            durationMinutes = null,
            bolusUnits = 0.15,
            eventualBgMgdl = 130.0,
            targetBgMgdl = 110.0,
            valid = true
        )

        assertThat(plugin.validateCommand(noChangeExcessSmb, constraints, tempBasalFallback = false)).isNotNull()
        assertThat(plugin.validateCommand(cancelExcessSmb, constraints, tempBasalFallback = false)).isNotNull()
        assertThat(plugin.validateCommand(allowedSmb, constraints, tempBasalFallback = false)).isNull()
    }
}
