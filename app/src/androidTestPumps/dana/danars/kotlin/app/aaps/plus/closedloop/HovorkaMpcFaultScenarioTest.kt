package app.aaps.plus.closedloop

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.configuration.ExternalOptions
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.interfaces.pump.emulator.PumpEmulatorControl
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.di.EmulatedOptions
import app.aaps.di.ResetGraphRule
import app.aaps.di.testGraphs
import app.aaps.e2e.DanaRSPumpUnderTest
import app.aaps.e2e.RetryRule
import app.aaps.e2e.scenario.PumpScenario
import app.aaps.pump.danars.emulator.EmulatorBleTransport
import app.aaps.testcategories.ShardD
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@ShardD
@RunWith(AndroidJUnit4::class)
class HovorkaMpcFaultScenarioTest {

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryRule()).around(ResetGraphRule())

    private lateinit var scenario: PumpScenario
    private lateinit var hovorkaPlugin: HovorkaMpcPlugin

    @Before
    fun setUp() {
        scenario = PumpScenario(DanaRSPumpUnderTest())
    }

    @After
    fun tearDown() {
        scenario.tearDown()
    }

    @Test
    fun tbrCommandFailure_suppressesSmb_andFaultFires() {
        bringUpClosedLoopOnDana()

        assertWithMessage("inject TEMP_BASAL_START loseCommand")
            .that(scenario.control.loseCommand(EmulatedCommand.TEMP_BASAL_START)).isTrue()

        runBlocking { testGraphs.loop.invoke("fault-tbr-fail", allowNotification = false) }
        scenario.awaitQueueIdle()

        assertAllInjectedFaultsFired(scenario.control)
        val lastRun = checkNotNull(testGraphs.loop.lastRun) { "LoopPlugin produced no lastRun" }
        val request = checkNotNull(lastRun.request)
        assertThat(request.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertWithMessage("controller wanted an SMB so suppression is non-vacuous")
            .that(request.smb).isGreaterThan(0.0)
        val tbrResult = checkNotNull(lastRun.tbrSetByPump)
        assertThat(tbrResult.success).isFalse()
        assertThat(tbrResult.enacted).isFalse()
        // LoopPlugin pre-populates smbSetByPump with a queued=true placeholder before applyTBRRequest;
        // when TBR fails, applySMBRequest is never invoked (lastSMBRequest == 0, enacted == false).
        assertWithMessage("TBR failure must suppress SMB request").that(lastRun.lastSMBRequest).isEqualTo(0L)
        assertWithMessage("TBR failure must suppress SMB enactment").that(lastRun.lastSMBEnact).isEqualTo(0L)
        assertWithMessage("SMB placeholder was never enacted").that(lastRun.smbSetByPump?.enacted).isNotEqualTo(true)
        assertWithMessage("SMB placeholder did not succeed").that(lastRun.smbSetByPump?.success).isNotEqualTo(true)
        assertWithMessage("emulated pump delivered zero boluses")
            .that(scenario.control.state().boluses).isEmpty()
    }

    @Test
    fun smbFailure_triggersOneShotTempBasalFallback_withoutLooping() {
        bringUpClosedLoopOnDana()

        val apsFinishes = AtomicInteger(0)
        val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            testGraphs.rxBus.toFlow(EventAPSCalculationFinished::class)
                .onEach { apsFinishes.incrementAndGet() }
                .launchIn(listenerScope)

            assertWithMessage("inject BOLUS_START loseCommand")
                .that(scenario.control.loseCommand(EmulatedCommand.BOLUS_START)).isTrue()

            runBlocking { testGraphs.loop.invoke("fault-smb-fail", allowNotification = false) }

            scenario.awaitTrue("one-shot tempBasalFallback executed", timeoutMs = 20_000L) {
                apsFinishes.get() >= 2 &&
                    hovorkaPlugin.uiState.value.safety?.tempBasalFallback == true &&
                    testGraphs.loop.lastRun?.request?.smb == 0.0
            }
            scenario.awaitQueueIdle()

            // Wait past multiple 1-second fallback intervals to prove fallback does NOT loop.
            SystemClock.sleep(3_500L)
            scenario.awaitQueueIdle()

            assertAllInjectedFaultsFired(scenario.control)
            assertWithMessage("fallback must run exactly once (initial + 1 fallback)")
                .that(apsFinishes.get()).isEqualTo(2)
            val fallbackRun = checkNotNull(testGraphs.loop.lastRun)
            assertThat(fallbackRun.request?.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
            assertThat(fallbackRun.request?.smb).isEqualTo(0.0)
            assertThat(hovorkaPlugin.uiState.value.safety?.tempBasalFallback).isTrue()
            assertWithMessage("failed SMB delivered zero boluses on pump")
                .that(scenario.control.state().boluses).isEmpty()
            assertWithMessage("fallback left protective TBR running on pump")
                .that(scenario.control.state().tempBasal).isNotNull()
        } finally {
            listenerScope.cancel()
        }
    }

    @Test
    fun loseAnswerBolus_andPartialBolusReconciliation_countDeliveredUnitsOnce() {
        bringUpClosedLoopOnDana()

        val apsFinishes = AtomicInteger(0)
        val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            testGraphs.rxBus.toFlow(EventAPSCalculationFinished::class)
                .onEach { apsFinishes.incrementAndGet() }
                .launchIn(listenerScope)

            assertWithMessage("inject BOLUS_START loseAnswer")
                .that(scenario.control.loseAnswer(EmulatedCommand.BOLUS_START)).isTrue()

            runBlocking { testGraphs.loop.invoke("fault-smb-lose-answer", allowNotification = false) }
            scenario.awaitTrue("pump finished SMB after lost answer", PumpScenario.BOLUS_TIMEOUT) {
                !scenario.control.state().bolusRunning
            }
            scenario.awaitQueueIdle()
            scenario.readStatus()

            assertAllInjectedFaultsFired(scenario.control)
            assertWithMessage("pump gave exactly one SMB despite lost answer")
                .that(scenario.control.state().boluses).hasSize(1)
            scenario.checkBolusRecords(PumpScenario.BOLUS_TIMEOUT)

            // Deterministically await the scheduled fallback run if the lost answer triggered one.
            scenario.awaitTrue("post-lost-answer fallback settled", timeoutMs = 10_000L) {
                apsFinishes.get() >= 2 || hovorkaPlugin.uiState.value.safety?.tempBasalFallback == true
            }
            scenario.awaitQueueIdle()
            assertWithMessage("fallback after lost answer did not double-bolus")
                .that(scenario.control.state().boluses).hasSize(1)

            val partialAnswer = scenario.startBolus(2.0)
            scenario.awaitGiven(0.5)
            scenario.stopBolus()
            scenario.await(partialAnswer)
            scenario.readStatus()

            val pumpBoluses = scenario.control.state().boluses
            assertThat(pumpBoluses).hasSize(2)
            assertWithMessage("stopped bolus delivered partial amount")
                .that(pumpBoluses.last()).isLessThan(2.0)
            scenario.checkBolusRecords(PumpScenario.BOLUS_TIMEOUT)

            val reader = AapsHistoryReader(testGraphs.persistenceLayer)
            val profile = checkNotNull(runBlocking { testGraphs.profileFunction.getProfile() })
            val (bolusCount, bolusTotalUnits) = runBlocking {
                reader.deliveredBolusSummary(
                    nowMs = testGraphs.dateUtil.now(),
                    profile = profile,
                    lookbackMinutes = 600
                )
            }
            assertThat(bolusCount).isEqualTo(2)
            assertWithMessage("reconciled history counts every delivered unit once without double counting")
                .that(bolusTotalUnits)
                .isWithin(0.05).of(pumpBoluses.sum())
        } finally {
            listenerScope.cancel()
        }
    }

    @Test
    fun smbIntervalGate_andControllerRestartRecovery_preventDoubleBolus() {
        bringUpClosedLoopOnDana()
        testGraphs.preferences.put(IntKey.ApsMaxSmbFrequency, 3)

        runBlocking { testGraphs.loop.invoke("fault-interval-first", allowNotification = false) }
        scenario.awaitQueueIdle()
        scenario.readStatus()

        assertWithMessage("first cycle delivered exactly one SMB")
            .that(scenario.control.state().boluses).hasSize(1)
        scenario.checkBolusRecords(PumpScenario.BOLUS_TIMEOUT)

        // Simulate controller restart/rebuild while SMB interval gate is still active.
        val prevGlucoseDate = checkNotNull(hovorkaPlugin.getGlucoseStatusData(allowOldData = false)).date
        runBlocking {
            setRunningMode(RM.Mode.DISABLED_LOOP)
            hovorkaPlugin.onControllerRestart()
        }

        // Initial readings ended at newestSeededTime (~now - 5 min), so prevGlucoseDate + 5 min stays on the 5-min grid.
        val freshTime = minOf(testGraphs.dateUtil.now(), prevGlucoseDate + 5 * 60_000L)
        testGraphs.loop.lastBgTriggeredRun = freshTime
        runBlocking {
            testGraphs.persistenceLayer.insertCgmSourceData(
                Sources.Random,
                listOf(
                    GV(
                        timestamp = freshTime,
                        value = 245.0,
                        raw = 0.0,
                        noise = null,
                        trendArrow = TrendArrow.SINGLE_UP,
                        sourceSensor = SourceSensor.RANDOM
                    )
                ),
                emptyList(),
                null
            )
        }
        scenario.awaitTrue("fresh CGM reflected in bucketed status", timeoutMs = 45_000L) {
            val status = hovorkaPlugin.getGlucoseStatusData(allowOldData = false)
            status != null && status.date > prevGlucoseDate && status.glucose >= 235.0
        }
        runBlocking {
            testGraphs.loop.invoke("fault-interval-drain", allowNotification = false)
            testGraphs.loop.lastBgTriggeredRun = maxOf(testGraphs.loop.lastBgTriggeredRun, testGraphs.dateUtil.now())
            setRunningMode(RM.Mode.CLOSED_LOOP)
        }

        runBlocking { testGraphs.loop.invoke("fault-interval-after-restart", allowNotification = false) }
        scenario.awaitQueueIdle()

        val afterRestart = checkNotNull(testGraphs.loop.lastRun)
        assertThat(afterRestart.request?.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        val uiSafety = checkNotNull(hovorkaPlugin.uiState.value.safety)
        val uiDecision = checkNotNull(hovorkaPlugin.uiState.value.decision)
        assertWithMessage("not vacuously suppressed by BgQualityCheck.DOUBLED / LGS")
            .that(uiSafety.lgsActive).isFalse()
        assertWithMessage("SMB suppressed specifically by interval gate / lockout after restart")
            .that(
                uiDecision.reason.contains("SMB interval", ignoreCase = true) ||
                    uiSafety.violations.any { it == "SMB_INTERVAL_GATE" || it == "MIN_INTER_BOLUS_LOCKOUT" }
            ).isTrue()
        assertWithMessage("SMB suppressed by interval gate after controller restart")
            .that(afterRestart.request?.smb).isEqualTo(0.0)
        assertWithMessage("no double bolus delivered on pump")
            .that(scenario.control.state().boluses).hasSize(1)
    }

    private fun bringUpClosedLoopOnDana() {
        scenario.bringUp()
        EmulatedOptions.enabled = EmulatedOptions.enabled + ExternalOptions.ENGINEERING_MODE
        testGraphs.l.findByName(LTag.PUMPEMULATOR.name).enabled = true
        testGraphs.l.findByName(LTag.APS.name).enabled = true
        scenario.pair()

        runBlocking { testGraphs.objectivesPlugin.onStart() }
        testGraphs.objectivesPlugin.objectives.forEach {
            it.startedOn = 1L
            it.accomplishedOn = 1L
        }

        val prefs = testGraphs.preferences
        prefs.put(DoubleKey.ApsSmbMaxIob, 7.0)
        prefs.put(DoubleKey.ApsMaxBasal, 5.0)
        prefs.put(DoubleKey.ApsMaxCurrentBasalMultiplier, 5.0)
        prefs.put(DoubleKey.ApsMaxDailyMultiplier, 5.0)
        prefs.put(DoubleKey.SafetyMaxBolus, 5.0)
        prefs.put(BooleanKey.ApsUseSmb, true)
        prefs.put(IntKey.ApsMaxSmbFrequency, 3)
        prefs.put(ClosedLoopDoubleKey.BodyWeight, 70.0)
        prefs.put(ClosedLoopDoubleKey.TotalDailyDose, 0.0)
        prefs.put(ClosedLoopBooleanKey.UnannouncedMeals, false)
        prefs.put(ClosedLoopBooleanKey.Diagnostics, true)

        hovorkaPlugin = testGraphs.activePlugin.getSpecificPluginsListByInterface(HovorkaMpcPlugin::class).single() as HovorkaMpcPlugin
        testGraphs.configBuilder.performPluginSwitch(hovorkaPlugin, true, PluginType.APS)
        scenario.awaitTrue("HovorkaMpcPlugin active") {
            testGraphs.activePlugin.activeAPS === hovorkaPlugin && hovorkaPlugin.isEnabled()
        }

        runBlocking {
            // Keep loop disabled while seeding CGM so PostCalculationRunner cannot enact before fault injection.
            setRunningMode(RM.Mode.DISABLED_LOOP)
            // Neutral 5-minute anchor 8h ago satisfies cold-start coverage with zero IOB impact.
            testGraphs.persistenceLayer.syncNsTemporaryBasals(
                listOf(
                    TB(
                        timestamp = testGraphs.dateUtil.now() - 8 * 3_600_000L,
                        utcOffset = 0L,
                        type = TB.Type.NORMAL,
                        isAbsolute = true,
                        rate = PumpScenario.BASAL_RATE,
                        duration = 5 * 60_000L
                    )
                ),
                doLog = false
            )
            val now = testGraphs.dateUtil.now()
            val newestSeededTime = now - 5 * 60_000L
            val readings = listOf(
                GV(timestamp = now - 30 * 60_000L, value = 165.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 25 * 60_000L, value = 178.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 20 * 60_000L, value = 192.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 15 * 60_000L, value = 205.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 10 * 60_000L, value = 218.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = newestSeededTime, value = 228.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM)
            )
            testGraphs.loop.lastBgTriggeredRun = newestSeededTime
            testGraphs.persistenceLayer.insertCgmSourceData(Sources.Random, readings, emptyList(), null)
        }
        scenario.awaitTrue("hyperglycaemic CGM bucketed for HovorkaMpcPlugin", timeoutMs = 45_000L) {
            hovorkaPlugin.getGlucoseStatusData(allowOldData = false) != null
        }
        runBlocking { testGraphs.loop.invoke("fault-setup-drain", allowNotification = false) }
        testGraphs.loop.lastBgTriggeredRun = maxOf(testGraphs.loop.lastBgTriggeredRun, testGraphs.dateUtil.now())
        scenario.awaitQueueIdle()
        testGraphs.loop.lastRun = null
        runBlocking { setRunningMode(RM.Mode.CLOSED_LOOP) }
    }

    private suspend fun setRunningMode(mode: RM.Mode) {
        testGraphs.persistenceLayer.insertOrUpdateRunningMode(
            runningMode = RM(
                timestamp = testGraphs.dateUtil.now(),
                mode = mode,
                autoForced = false,
                duration = T.hours(2).msecs()
            ),
            action = Action.CLOSED_LOOP_MODE,
            source = Sources.Aaps,
            listValues = emptyList()
        )
    }

    /** Confirms every queued emulator fault was actually consumed by the transport (non-vacuous proof). */
    private fun assertAllInjectedFaultsFired(control: PumpEmulatorControl) {
        val transport = control as EmulatorBleTransport
        val lostCommandsField = EmulatorBleTransport::class.java.getDeclaredField("lostCommands").apply { isAccessible = true }
        val lostAnswersField = EmulatorBleTransport::class.java.getDeclaredField("lostAnswers").apply { isAccessible = true }
        val lostCommands = lostCommandsField.get(transport) as List<*>
        val lostAnswers = lostAnswersField.get(transport) as List<*>
        val pendingCommands = synchronized(lostCommands) { lostCommands.toList() }
        val pendingAnswers = synchronized(lostAnswers) { lostAnswers.toList() }
        assertWithMessage("injected lostCommands must have fired").that(pendingCommands).isEmpty()
        assertWithMessage("injected lostAnswers must have fired").that(pendingAnswers).isEmpty()
    }
}
