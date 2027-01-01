package app.aaps.plus.closedloop.shadow

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.database.di.DatabaseConfig
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.AapsHistoryReader
import app.aaps.plus.closedloop.ClosedLoopBooleanKey
import app.aaps.plus.closedloop.ClosedLoopDoubleKey
import app.aaps.plus.closedloop.HovorkaMpcPlugin
import app.aaps.plus.closedloop.core.HovorkaCycleRequest
import app.aaps.plus.closedloop.sim.shadow.ShadowDivergenceAnalyzer
import app.aaps.plus.closedloop.sim.shadow.ShadowLogArchive
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.time.Instant

internal class HovorkaMpcShadowPluginTest : TestBaseWithProfile() {

    @TempDir
    lateinit var tempDir: File

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var bgQualityCheck: BgQualityCheck
    @Mock lateinit var glucoseStatusCalculator: GlucoseStatusCalculatorSMB
    @Mock lateinit var pump: PumpWithConcentration
    @Mock lateinit var loop: Loop
    @Mock lateinit var liveOrefAps: APS

    private lateinit var guiEvents: MutableSharedFlow<EventLoopUpdateGui>
    private lateinit var shadowRxBus: RxBus
    private lateinit var spiedHardLimits: HardLimits
    private lateinit var plugin: HovorkaMpcShadowPlugin
    private lateinit var logStore: ShadowLogStore
    private lateinit var testProfile: EffectiveProfile
    private var clockNow: Long = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()

    @BeforeEach
    fun prepare() = runTest {
        clockNow = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()
        whenever(dateUtil.now()).thenAnswer { clockNow }
        whenever(config.APS).thenReturn(true)
        whenever(config.isDev()).thenReturn(true)
        whenever(config.isEngineeringMode()).thenReturn(true)

        guiEvents = MutableSharedFlow(extraBufferCapacity = 16)
        shadowRxBus = mock()
        whenever(shadowRxBus.toFlow(EventLoopUpdateGui::class)).thenReturn(guiEvents)
        spiedHardLimits = spy(hardLimits)

        testProfile = object : EffectiveProfile by effectiveProfile {
            override fun getProfileIsfMgdl(): Double = 54.0
            override fun getIsfMgdl(caller: String): Double = throw AssertionError("Shadow mode must not invoke dynamic getIsfMgdl($caller)")
            override fun getIc(): Double = throw AssertionError("Shadow mode must not invoke dynamic getIc()")
            override fun getIcTimeFromMidnight(timeAsSeconds: Int): Double = 15.0
            override fun getBasal(timestamp: Long): Double = 1.0
            override fun getBasal(): Double = 1.0
            override fun getMaxDailyBasal(): Double = 1.0
            override fun getTargetLowMgdl(): Double = 100.0
            override fun getTargetHighMgdl(): Double = 110.0
            override fun getTargetMgdl(): Double = 105.0
        }
        whenever(profileFunction.getProfile()).thenReturn(testProfile)
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(activePlugin.activeAPS).thenReturn(liveOrefAps)
        whenever(pump.baseBasalRate).thenReturn(PumpRate(1.0))
        whenever(pump.model()).thenReturn(PumpType.GENERIC_AAPS)
        whenever(pump.serialNumber()).thenReturn("VIRTUAL-1")
        whenever(pump.pumpDescription).thenReturn(PumpDescription().apply {
            tempAbsoluteStep = 0.05
            bolusStep = 0.05
        })
        whenever(ch.fromPump(any<PumpRate>())).thenAnswer { inv -> inv.getArgument<PumpRate>(0).cU }

        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(6.0)
        whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(5.0)
        whenever(preferences.get(DoubleKey.SafetyMaxBolus)).thenReturn(5.0)
        whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(4.0)
        whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(4.0)
        whenever(preferences.get(IntKey.ApsMaxSmbFrequency)).thenReturn(3)
        whenever(preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb)).thenReturn(30)
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(true)
        whenever(preferences.get(ClosedLoopDoubleKey.BodyWeight)).thenReturn(70.0)
        whenever(preferences.get(ClosedLoopDoubleKey.TotalDailyDose)).thenReturn(42.0)
        whenever(preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)).thenReturn(false)

        whenever(constraintsChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(6.0, aapsLogger))
        whenever(constraintsChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(5.0, aapsLogger))
        whenever(constraintsChecker.isSMBModeEnabled(any<Constraint<Boolean>>())).thenAnswer { inv ->
            inv.getArgument<Constraint<Boolean>>(0)
        }
        whenever(constraintsChecker.applyBolusConstraints(any())).thenAnswer { inv ->
            inv.getArgument<Constraint<Double>>(0)
        }

        whenever(iobCobCalculator.calculateFromTreatmentsAndTemps(any(), any())).thenReturn(
            IobTotal(clockNow, iob = 0.5, activity = 0.005)
        )
        whenever(iobCobCalculator.getMealDataWithWaitingForCalculationFinish()).thenReturn(
            MealData(carbs = 0.0, mealCOB = 0.0)
        )
        whenever(bgQualityCheck.state).thenReturn(BgQualityCheck.State.FIVE_MIN_DATA)

        val anchorTime = clockNow - 8 * 3_600_000L
        val anchorTb = TB(timestamp = anchorTime, utcOffset = 0L, type = TB.Type.NORMAL, isAbsolute = true, rate = 1.0, duration = 5 * 60_000L)
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(emptyList())
        // An unbroken 5-minute stream of readings ending at the status timestamp, so the cycle is not the
        // first one after a CGM gap
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenAnswer { invocation ->
            val from = invocation.getArgument<Long>(0)
            val to = invocation.getArgument<Long>(1)
            generateSequence(clockNow - 60_000L) { it - 5 * 60_000L }
                .takeWhile { it >= clockNow - 55 * 60_000L }
                .filter { it in from..to }
                .map { GV(timestamp = it, value = 120.0, raw = null, noise = null, trendArrow = TrendArrow.FLAT, sourceSensor = SourceSensor.UNKNOWN) }
                .toList()
        }
        whenever(persistenceLayer.getTemporaryBasalsActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getCarbsFromTimeNotExpanded(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.CANNULA_CHANGE), any()))
            .thenReturn(emptyList())
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenReturn(null)
        whenever(persistenceLayer.getEffectiveProfileSwitchesFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).thenReturn(null)
        whenever(persistenceLayer.getOldestTemporaryBasalRecord()).thenReturn(anchorTb)
        whenever(persistenceLayer.getOldestBolus()).thenReturn(null)
        whenever(persistenceLayer.getOldestExtendedBolusRecord()).thenReturn(null)
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch()).thenReturn(null)

        whenever(glucoseStatusCalculator.getGlucoseStatusData(any())).thenAnswer {
            GlucoseStatusSMB(
                glucose = 185.0,
                delta = 8.0,
                shortAvgDelta = 7.5,
                longAvgDelta = 6.0,
                date = clockNow - 60_000L
            )
        }

        logStore = ShadowLogStore(File(tempDir, "shadow-logs"))
        plugin = HovorkaMpcShadowPlugin(
            context = context,
            databaseConfig = DatabaseConfig.IN_MEMORY,
            aapsLogger = aapsLogger,
            rh = baseText,
            preferences = preferences,
            notificationManager = notificationManager,
            config = config,
            hardLimits = spiedHardLimits,
            glucoseStatusCalculator = glucoseStatusCalculator,
            constraintsChecker = constraintsChecker,
            profileFunction = profileFunction,
            activePlugin = activePlugin,
            loop = loop,
            iobCobCalculator = iobCobCalculator,
            dateUtil = dateUtil,
            processedTbrEbData = processedTbrEbData,
            persistenceLayer = persistenceLayer,
            bgQualityCheck = bgQualityCheck,
            rxBus = shadowRxBus,
            ch = ch,
            historyReader = AapsHistoryReader(persistenceLayer),
            smbSwitch = smbSwitch
        ).apply {
            logStoreOverride = logStore
            exportDirOverride = File(tempDir, "exports")
            workerDispatcher = Dispatchers.Default
        }
    }

    private suspend fun enableAndStart() {
        plugin.setPluginEnabled(PluginType.GENERAL, true)?.join()
        assertThat(plugin.isEnabled()).isTrue()
    }

    private fun makeLiveLastRun(
        timestampMs: Long,
        rate: Double? = 1.6,
        duration: Int? = 30,
        smb: Double? = 0.25,
        algorithm: APSResult.Algorithm = APSResult.Algorithm.SMB
    ): Loop.LastRun {
        val rt = RT(
            algorithm = algorithm,
            runningDynamicIsf = false,
            timestamp = timestampMs,
            deliverAt = timestampMs,
            bg = 185.0,
            eventualBG = 140.0,
            targetBG = 105.0,
            rate = rate,
            duration = duration,
            units = smb,
            IOB = 0.5,
            COB = 0.0,
            reason = StringBuilder("live oref1")
        )
        val result = apsResultProvider().with(rt).also { it.date = timestampMs }
        return Loop.LastRun().apply {
            lastAPSRun = timestampMs
            request = result
            constraintsProcessed = result
        }
    }

    @Test
    fun `only an engineering dev build can enable shadow mode and non-APS hides it`() = runTest {
        enableAndStart()
        assertThat(plugin.enforcedState()).isNull()
        assertThat(plugin.isDefault()).isFalse()
        assertThat(plugin.showInList()).isTrue()

        whenever(config.APS).thenReturn(false)
        assertThat(plugin.showInList()).isFalse()
        whenever(config.APS).thenReturn(true)

        for ((dev, eng) in listOf(false to false, true to false, false to true)) {
            whenever(config.isDev()).thenReturn(dev)
            whenever(config.isEngineeringMode()).thenReturn(eng)
            assertThat(plugin.enforcedState()).isEqualTo(EnforcedState.Disabled)
            assertThat(plugin.isEnabled()).isFalse()
        }
        plugin.onStop()
    }

    private suspend fun emitAndAwait(count: Int = 1) {
        val target = plugin.observedEvents() + count
        repeat(count) { guiEvents.emit(EventLoopUpdateGui()) }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (plugin.observedEvents() < target && System.nanoTime() < deadline) {
            Thread.sleep(2)
        }
        plugin.awaitLastCycle()
    }

    @Test
    fun `deduplicates repeated EventLoopUpdateGui emissions and writes valid aapsplus-shadow-v1 records`() = runTest {
        enableAndStart()
        val liveRun = makeLiveLastRun(clockNow, rate = 1.6, duration = 30, smb = 0.25)
        whenever(loop.lastRun).thenReturn(liveRun)

        // LoopPlugin emits EventLoopUpdateGui multiple times during one live cycle.
        emitAndAwait(4)

        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(1L)
        assertThat(plugin.uiState.value.errorCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.timeoutCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.lastCycle?.liveAlgorithm).isEqualTo("SMB")
        assertThat(plugin.uiState.value.lastCycle?.shadowValid).isTrue()

        // Second cycle with no-change live TBR (-1 / -1 sentinel -> null / null).
        clockNow += 5 * 60_000L
        val noChangeRun = makeLiveLastRun(clockNow, rate = null, duration = null, smb = null)
        whenever(loop.lastRun).thenReturn(noChangeRun)
        emitAndAwait()

        // Third cycle with live cancel TBR (0.0 / 0).
        clockNow += 5 * 60_000L
        val cancelRun = makeLiveLastRun(clockNow, rate = 0.0, duration = 0, smb = null)
        whenever(loop.lastRun).thenReturn(cancelRun)
        emitAndAwait()

        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(3L)

        // Verify all records parse cleanly with Chunk 1's sim archive & analyzer.
        val files = logStore.listFiles()
        assertThat(files).hasSize(1)
        ShadowLogArchive(files.single().parentFile!!).use { archive ->
            val records = archive.records().toList()
            val ingest = archive.ingest()
            assertThat(ingest.malformedLines).isEqualTo(0L)
            assertThat(ingest.damagedFiles).isEmpty()
            assertThat(records).hasSize(3)
            assertThat(records[0].live.rateUph).isEqualTo(1.6)
            assertThat(records[0].live.durationMinutes).isEqualTo(30)
            assertThat(records[0].live.bolusUnits).isEqualTo(0.25)
            assertThat(records[1].live.rateUph).isNull()
            assertThat(records[1].live.durationMinutes).isNull()
            assertThat(records[2].live.rateUph).isEqualTo(0.0)
            assertThat(records[2].live.durationMinutes).isEqualTo(0)
            assertThat(records.all { it.shadow.usable }).isTrue()

            val analyzer = ShadowDivergenceAnalyzer()
            records.forEach(analyzer::add)
            val report = analyzer.report(ingest)
            assertThat(report.totalCycles).isEqualTo(3L)
            assertThat(report.comparedCycles).isEqualTo(3L)
        }

        // Hard isolation: zero DB writes and zero EventAPSCalculationFinished emissions.
        verify(persistenceLayer, never()).insertOrUpdateApsResult(any())
        verify(shadowRxBus, never()).send(any<EventAPSCalculationFinished>())
        plugin.onStop()
    }

    @Test
    fun `skips silently when live APS is HovorkaMpcPlugin or lastRun request is null`() = runTest {
        enableAndStart()
        val hovorkaMock = mock<HovorkaMpcPlugin>()
        whenever(activePlugin.activeAPS).thenReturn(hovorkaMock)
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow, algorithm = APSResult.Algorithm.HOVORKA_MPC))

        emitAndAwait()
        assertThat(logStore.listFiles()).isEmpty()
        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(0L)

        whenever(activePlugin.activeAPS).thenReturn(liveOrefAps)
        whenever(loop.lastRun).thenReturn(Loop.LastRun().apply { request = null })
        emitAndAwait()
        assertThat(logStore.listFiles()).isEmpty()
        plugin.onStop()
    }

    @Test
    fun `timeout and exception are isolated and logged as valid shadow records without affecting later cycles`() = runTest {
        enableAndStart()

        // 1. Timeout
        plugin.shadowTimeoutMs = 50L
        plugin.controllerStepOverride = {
            delay(500L)
            error("unreachable")
        }
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()

        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(1L)
        assertThat(plugin.uiState.value.timeoutCount).isEqualTo(1L)
        assertThat(plugin.uiState.value.errorCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.lastCycle?.shadowTimedOut).isTrue()

        // 2. Exception
        clockNow += 5 * 60_000L
        plugin.shadowTimeoutMs = 2_000L
        plugin.controllerStepOverride = { throw IllegalStateException("synthetic solver crash") }
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()

        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(2L)
        assertThat(plugin.uiState.value.timeoutCount).isEqualTo(1L)
        assertThat(plugin.uiState.value.errorCount).isEqualTo(1L)
        assertThat(plugin.uiState.value.lastCycle?.shadowError).isEqualTo("synthetic solver crash")

        // 3. Recovery on next normal cycle
        clockNow += 5 * 60_000L
        plugin.controllerStepOverride = null
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()

        assertThat(plugin.uiState.value.cyclesLogged).isEqualTo(3L)
        assertThat(plugin.uiState.value.lastCycle?.shadowValid).isTrue()

        ShadowLogArchive(logStore.listFiles().single().parentFile!!).use { archive ->
            val records = archive.records().toList()
            assertThat(archive.ingest().malformedLines).isEqualTo(0L)
            assertThat(records).hasSize(3)
            assertThat(records[0].shadow.timedOut).isTrue()
            assertThat(records[1].shadow.error).isEqualTo("synthetic solver crash")
            assertThat(records[2].shadow.usable).isTrue()
        }
        plugin.onStop()
    }

    @Test
    fun `onStop disposes subscription and ignores subsequent live loop events`() = runTest {
        enableAndStart()
        plugin.onStop()

        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        guiEvents.emit(EventLoopUpdateGui())
        plugin.awaitLastCycle()

        assertThat(plugin.uiState.value.isActive).isFalse()
        assertThat(logStore.listFiles()).isEmpty()
    }

    private fun createApsResultsDb(name: String, vararg algorithms: String): File {
        val dbFile = File(tempDir, name)
        val conn = BundledSQLiteDriver().open(dbFile.path)
        try {
            conn.prepare(
                """
                CREATE TABLE apsResults (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    version INTEGER NOT NULL,
                    dateCreated INTEGER NOT NULL,
                    isValid INTEGER NOT NULL,
                    referenceId INTEGER,
                    timestamp INTEGER NOT NULL,
                    utcOffset INTEGER NOT NULL,
                    algorithm TEXT NOT NULL,
                    resultJson TEXT NOT NULL,
                    FOREIGN KEY(referenceId) REFERENCES apsResults(id)
                )
                """.trimIndent()
            ).apply { step(); close() }
            algorithms.forEachIndexed { idx, algorithm ->
                val ts = (idx + 1) * 1_000L
                conn.prepare(
                    "INSERT INTO apsResults (version, dateCreated, isValid, referenceId, timestamp, utcOffset, algorithm, resultJson) VALUES (1, $ts, 1, NULL, $ts, 0, '$algorithm', '{}')"
                ).apply { step(); close() }
            }
        } finally {
            conn.close()
        }
        return dbFile
    }

    @Test
    fun `control surface exports clears and purges HOVORKA_MPC database rows`() = runTest {
        val dbFile = createApsResultsDb("androidaps.db", "SMB", "HOVORKA_MPC")
        plugin.dbFileOverride = dbFile

        enableAndStart()
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()

        plugin.refreshStats()
        assertThat(plugin.uiState.value.hovorkaDbRowCount).isEqualTo(1L)
        assertThat(plugin.uiState.value.dbStockCompatible).isFalse()
        assertThat(plugin.uiState.value.archiveStats.fileCount).isEqualTo(1)

        val exported = plugin.exportLogs()
        assertThat(exported.isFile).isTrue()
        assertThat(plugin.uiState.value.lastExportPath).isEqualTo(exported.absolutePath)

        plugin.clearLogs()
        assertThat(plugin.uiState.value.archiveStats.fileCount).isEqualTo(0)

        val report = plugin.purgeHovorkaDatabaseRows()
        assertThat(report.purgedRowCount).isEqualTo(1L)
        assertThat(report.remainingRowsCount).isEqualTo(1L)
        assertThat(report.stockCompatible).isTrue()
        assertThat(report.exportedFile?.isFile).isTrue()
        assertThat(plugin.uiState.value.hovorkaDbRowCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.dbStockCompatible).isTrue()
        plugin.onStop()
    }

    @Test
    fun `shadow mode never calls side-effecting HardLimits checkHardLimits or verifyHardLimits even out of range`() = runTest {
        // 1. Out-of-range targets (clamped silently in readOnly mode without calling verifyHardLimits).
        val clampedTargetProfile = object : EffectiveProfile by testProfile {
            override fun getTargetLowMgdl(): Double = 50.0
            override fun getTargetHighMgdl(): Double = 260.0
            override fun getTargetMgdl(): Double = 250.0
        }
        whenever(profileFunction.getProfile()).thenReturn(clampedTargetProfile)
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        enableAndStart()
        emitAndAwait()
        assertThat(plugin.uiState.value.lastCycle?.shadowValid).isTrue()

        // 2. Out-of-range ISF (aborted silently in readOnly mode without calling checkHardLimits).
        clockNow += 5 * 60_000L
        val outOfRangeIsfProfile = object : EffectiveProfile by testProfile {
            override fun getProfileIsfMgdl(): Double = 5_000.0
        }
        whenever(profileFunction.getProfile()).thenReturn(outOfRangeIsfProfile)
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()
        assertThat(plugin.uiState.value.lastCycle?.shadowValid).isFalse()

        verify(spiedHardLimits, never()).checkHardLimits(any<Double>(), any<TextRef>(), any<ClosedFloatingPointRange<Double>>())
        verify(spiedHardLimits, never()).checkHardLimits(any<Double>(), any<TextRef>(), any<Double>(), any<Double>())
        verify(spiedHardLimits, never()).verifyHardLimits(any<Double>(), any<TextRef>(), any<ClosedFloatingPointRange<Double>>())
        verify(spiedHardLimits, never()).verifyHardLimits(any<Double>(), any<TextRef>(), any<Double>(), any<Double>())
        plugin.onStop()
    }

    @Test
    fun `shadow mode gates SMB on the SMB switch even when constraintsChecker permits SMB`() = runTest {
        enableAndStart()
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(false)
        var capturedRequest: HovorkaCycleRequest? = null
        plugin.controllerStepOverride = { req ->
            capturedRequest = req
            app.aaps.plus.closedloop.core.HovorkaMpcController().step(req)
        }
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow, algorithm = APSResult.Algorithm.AMA))
        emitAndAwait()

        assertThat(capturedRequest).isNotNull()
        assertThat(capturedRequest!!.constraints.smbAllowed).isFalse()
        assertThat(plugin.uiState.value.lastCycle?.shadowSmbUnits ?: 0.0).isEqualTo(0.0)
        plugin.onStop()
    }

    @Test
    fun `shadow mode excludes live SMB delivered after live cycle timestamp`() = runTest {
        enableAndStart()
        val priorBolus = BS(timestamp = clockNow - 20 * 60_000L, utcOffset = 0L, amount = 0.5, type = BS.Type.SMB, iCfg = someICfg)
        val liveEnactedSmb = BS(timestamp = clockNow + 500L, utcOffset = 0L, amount = 0.35, type = BS.Type.SMB, iCfg = someICfg)
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(listOf(priorBolus, liveEnactedSmb))
        whenever(iobCobCalculator.calculateFromTreatmentsAndTemps(any(), any())).thenReturn(
            IobTotal(clockNow, iob = 0.5, activity = 0.005).also { it.lastBolusTime = liveEnactedSmb.timestamp }
        )

        var capturedRequest: HovorkaCycleRequest? = null
        plugin.controllerStepOverride = { req ->
            capturedRequest = req
            app.aaps.plus.closedloop.core.HovorkaMpcController().step(req)
        }
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()

        val req = checkNotNull(capturedRequest)
        assertThat(req.insulinHistory.boluses.map { it.timeMs }).containsExactly(priorBolus.timestamp)
        assertThat(req.constraints.lastBolusTimeMs).isEqualTo(priorBolus.timestamp)
        plugin.onStop()
    }

    @Test
    fun `purgeHovorkaDatabaseRows rejects while HovorkaMpcPlugin is active APS`() = runTest {
        val dbFile = createApsResultsDb("active-guard.db", "HOVORKA_MPC")
        plugin.dbFileOverride = dbFile
        whenever(activePlugin.activeAPS).thenReturn(mock<HovorkaMpcPlugin>())

        val error = assertThrows<IllegalStateException> {
            plugin.purgeHovorkaDatabaseRows()
        }
        assertThat(error).hasMessageThat().contains("Hovorka MPC")
        assertThat(app.aaps.plus.closedloop.rollback.HovorkaDatabaseRollback().inspect(dbFile).hovorkaRowCount).isEqualTo(1L)
    }

    @Test
    fun `user-confirmed export clear and purge complete under NonCancellable when caller cancels`() = runTest {
        val dbFile = createApsResultsDb("noncancellable.db", "HOVORKA_MPC")
        plugin.dbFileOverride = dbFile

        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val hookedRollback = app.aaps.plus.closedloop.rollback.HovorkaDatabaseRollback().apply {
            beforeDeleteTransactionHook = {
                started.complete(Unit)
                kotlinx.coroutines.runBlocking { release.await() }
            }
        }
        plugin.rollbackOverride = hookedRollback

        val job = launch(Dispatchers.Default) { plugin.purgeHovorkaDatabaseRows() }
        started.await()
        job.cancel()
        release.complete(Unit)
        job.join()

        assertThat(app.aaps.plus.closedloop.rollback.HovorkaDatabaseRollback().inspect(dbFile).hovorkaRowCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.hovorkaDbRowCount).isEqualTo(0L)
        assertThat(plugin.uiState.value.dbStockCompatible).isTrue()
    }

    @Test
    fun `shadow mode detects set failure ignores pre-episode cannula change and resets on new cannula change`() = runTest {
        enableAndStart()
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
        whenever(glucoseStatusCalculator.getGlucoseStatusData(any())).thenAnswer {
            GlucoseStatusSMB(
                glucose = 280.0,
                delta = 0.0,
                shortAvgDelta = 0.0,
                longAvgDelta = 0.0,
                date = clockNow
            )
        }

        val stepMs = 5 * 60_000L
        var detectedStep = -1
        for (step in 0 until 60) {
            clockNow = start + step * stepMs
            // Feed excess delivered insulin so the shadow detector observes unabsorbed delivery.
            deliveredBoluses += BS(
                timestamp = clockNow - 60_000L,
                utcOffset = 0L,
                amount = 0.35,
                type = BS.Type.SMB,
                iCfg = someICfg
            )
            whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
            emitAndAwait()
            val latestRecord = ShadowLogArchive(logStore.listFiles().single().parentFile!!).use { it.records().last() }
            if (latestRecord.shadow.setFailureState == "DETECTED") {
                detectedStep = step
                break
            }
        }
        assertThat(detectedStep).isAtLeast(0)

        // Pre-episode site change still inside lookback must not clear DETECTED.
        clockNow = start + (detectedStep + 1) * stepMs
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()
        val stillDetected = ShadowLogArchive(logStore.listFiles().single().parentFile!!).use { it.records().last() }
        assertThat(stillDetected.shadow.setFailureState).isEqualTo("DETECTED")

        // New AAPS Site Change clears DETECTED on the next shadow cycle.
        clockNow += stepMs
        siteChanges += TE(
            timestamp = clockNow - 30_000L,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        whenever(loop.lastRun).thenReturn(makeLiveLastRun(clockNow))
        emitAndAwait()
        val cleared = ShadowLogArchive(logStore.listFiles().single().parentFile!!).use { it.records().last() }
        assertThat(cleared.shadow.setFailureState).isEqualTo("OK")
        plugin.onStop()
    }
}
