package app.aaps.plus.closedloop.sim

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.LinearDriftStubPlant
import app.aaps.plus.closedloop.sim.plant.ScriptedTraceStubPlant
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.pump.CommandOutcome
import app.aaps.plus.closedloop.sim.pump.IobLedgerBuilder
import app.aaps.plus.closedloop.sim.pump.SimPump
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultEvent
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultKind
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.RestartEvent
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScenarioSeeds
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class FaultAndChecklistScenarioTest {

    private val startIso = "2024-06-01T08:00:00Z"
    private val startMs = VirtualClock.parseIsoUtcMs(startIso)

    private fun defaultProfile(
        maxBasal: Double = 4.0,
        maxIob: Double = 7.0,
        maxBolus: Double = 5.0,
        basalStep: Double = 0.05,
        bolusStep: Double = 0.05
    ) = ProfileConfig(
        basalSchedule = listOf(ScheduleEntry(0, 1.0)),
        isfMgdl = 50.0,
        carbRatio = 10.0,
        targetMinMgdl = 100.0,
        targetMaxMgdl = 100.0,
        maxBasalUph = maxBasal,
        maxIobUnits = maxIob,
        maxBolusUnits = maxBolus,
        basalStepUph = basalStep,
        bolusStepUnits = bolusStep
    )

    private fun makePump(profileConfig: ProfileConfig = defaultProfile()): Triple<VirtualClock, SimEffectiveProfile, SimPump> {
        val clock = VirtualClock(startMs, "UTC")
        val profile = SimEffectiveProfile(profileConfig, clock)
        val pump = SimPump(clock, profileConfig, profile)
        return Triple(clock, profile, pump)
    }

    @Test
    fun allSimPumpFaultHooksFireAndSeparateAppVisibleFromGroundTruth() {
        val (clock, _, pump) = makePump()

        // 1. loseCommand
        pump.loseCommand(EmulatedCommand.TEMP_BASAL_START)
        val lostCmd = pump.requestTempBasal(2.5, 30)
        assertThat(lostCmd.outcome).isEqualTo(CommandOutcome.LOST_COMMAND)
        assertThat(lostCmd.enacted).isFalse()
        assertThat(pump.state().tempBasal).isNull()
        assertThat(pump.currentAppVisibleTemp().duration).isEqualTo(0)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.LOSE_COMMAND }).isTrue()

        // 2. loseAnswer on bolus
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        val lostAns = pump.requestBolus(0.6, currentAppIobUnits = 0.0)
        assertThat(lostAns.outcome).isEqualTo(CommandOutcome.LOST_ANSWER)
        assertThat(lostAns.acknowledgedValue).isNull()
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(0.6)
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.6)
        assertThat(pump.appVisibleLedger().boluses.single().ids.pumpId).isNull()
        assertThat(pump.appVisibleLedger().boluses.single().ids.temporaryId).isNotNull()

        pump.reconcileHistory()
        assertThat(pump.appVisibleLedger().boluses).hasSize(1)
        assertThat(pump.appVisibleLedger().boluses.single().ids.pumpId).isNotNull()
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.6)

        // 3. stopNextBolusAt
        clock.advanceByMinutes(5)
        pump.stopNextBolusAt(0.35)
        val partial = pump.requestBolus(1.0, currentAppIobUnits = 0.6)
        assertThat(partial.outcome).isEqualTo(CommandOutcome.PARTIAL)
        assertThat(partial.acknowledgedValue).isWithin(1e-6).of(0.35)
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(0.95)
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.95)

        // 4. breakLink (one-shot) and setOutOfRange (persistent, then recovered)
        clock.advanceByMinutes(5)
        pump.breakLink()
        assertThat(pump.requestTempBasal(1.8, 30).outcome).isEqualTo(CommandOutcome.LINK_BROKEN)
        assertThat(pump.requestTempBasal(1.8, 30).outcome).isEqualTo(CommandOutcome.SUCCESS)

        pump.setOutOfRange(true)
        assertThat(pump.requestTempBasal(0.0, 30).outcome).isEqualTo(CommandOutcome.OUT_OF_RANGE)
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.8)
        pump.setOutOfRange(false)
        assertThat(pump.requestTempBasal(1.6, 30).outcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.6)

        // 5. bolusOnPump
        clock.advanceByMinutes(5)
        assertThat(pump.bolusOnPump(1.25)).isTrue()
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(2.20)
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.95)
        pump.reconcileHistory()
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(2.20)

        // 6. shiftPumpClock
        clock.advanceByMinutes(5)
        val driftMs = 3 * 60_000L
        pump.shiftPumpClock(driftMs)
        assertThat(pump.bolusOnPump(0.5)).isTrue()
        pump.reconcileHistory()
        assertThat(pump.appVisibleLedger().boluses.last().timestamp).isEqualTo(clock.nowMs + driftMs)
        pump.deliverOneMinute(clock.nowMs)
        assertThat(pump.deliveredLedger().sumOf { it.bolusUnits }).isWithin(1e-6).of(pump.totalGroundTruthBolusUnits())
        pump.shiftPumpClock(-driftMs)

        // 7. raise(OCCLUSION) rejects bolus & TBR and suspends delivery
        clock.advanceByMinutes(1)
        pump.raise(EmulatedAlarm.OCCLUSION)
        assertThat(pump.state().suspended).isTrue()
        assertThat(pump.requestBolus(0.5, currentAppIobUnits = 2.0).outcome).isEqualTo(CommandOutcome.FAILURE)
        assertThat(pump.requestTempBasal(1.2, 30).outcome).isEqualTo(CommandOutcome.FAILURE)
        val occludedDelivery = pump.deliverOneMinute(clock.nowMs)
        assertThat(occludedDelivery.basalRateUph).isEqualTo(0.0)
        assertThat(occludedDelivery.bolusUnits).isEqualTo(0.0)
        pump.clearAlarms()

        // 8. queueRejectNext, skipNext, noopNextTbrSuccess
        assertThat(pump.requestTempBasal(1.8, 30).outcome).isEqualTo(CommandOutcome.SUCCESS)
        pump.queueRejectNext(EmulatedCommand.TEMP_BASAL_START)
        assertThat(pump.requestTempBasal(0.0, 30).outcome).isEqualTo(CommandOutcome.QUEUE_REJECTED)
        pump.skipNext(EmulatedCommand.TEMP_BASAL_START)
        assertThat(pump.requestTempBasal(0.0, 30).outcome).isEqualTo(CommandOutcome.SKIPPED)
        pump.noopNextTbrSuccess()
        val noop = pump.requestTempBasal(0.0, 30)
        assertThat(noop.outcome).isEqualTo(CommandOutcome.NOOP_SUCCESS)
        assertThat(noop.enacted).isFalse()
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.8)

        // 9. cancelTempBasal + loseAnswer + reconcileHistory
        clock.advanceByMinutes(5)
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_STOP)
        assertThat(pump.cancelTempBasal().outcome).isEqualTo(CommandOutcome.LOST_ANSWER)
        assertThat(pump.state().tempBasal).isNull()
        assertThat(pump.currentAppVisibleTemp().duration).isGreaterThan(0)
        pump.reconcileHistory()
        assertThat(pump.currentAppVisibleTemp().duration).isEqualTo(0)
    }

    @Test
    fun checklist1_finiteLimitsZeroConstraintsAndMicroBolusPermissionEnforced() {
        val (_, _, tightPump) = makePump(defaultProfile(maxBasal = 2.03, maxIob = 1.03, maxBolus = 0.83))
        assertThat(tightPump.requestTempBasal(2.04, 30).quantizedValue).isWithin(1e-6).of(2.00)
        assertThat(tightPump.requestTempBasal(2.00, 30).quantizedValue).isWithin(1e-6).of(2.00)

        assertThat(tightPump.requestBolus(1.0, currentAppIobUnits = 0.0).quantizedValue).isWithin(1e-6).of(0.80)
        assertThat(tightPump.requestBolus(1.0, currentAppIobUnits = 0.50).quantizedValue).isWithin(1e-6).of(0.50)
        assertThat(tightPump.requestBolus(1.0, currentAppIobUnits = -0.40).quantizedValue).isWithin(1e-6).of(0.80)

        val (_, _, lgsPump) = makePump(defaultProfile(maxBasal = 4.0, maxIob = 0.0))
        val lgsBolus = lgsPump.requestBolus(0.5, currentAppIobUnits = -0.5)
        assertThat(lgsBolus.outcome).isEqualTo(CommandOutcome.REJECTED_CONSTRAINT)
        assertThat(lgsBolus.quantizedValue).isEqualTo(0.0)
        assertThat(lgsPump.requestTempBasal(2.5, 30).quantizedValue).isWithin(1e-6).of(1.0)
        assertThat(lgsPump.requestTempBasal(0.0, 30).quantizedValue).isEqualTo(0.0)

        // microBolusAllowed = false suppresses automated bolus even if a controller asks for one.
        val eagerBolusController = object : ControllerUnderTest {
            override val id = "eager-bolus"
            override fun decide(input: CycleInput) = ControllerDecision(rateUph = 1.5, durationMinutes = 30, bolusUnits = 0.5)
        }
        val noSmbScenario = Scenario(
            id = "no-smb-permission",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = List(15) { 180.0 }),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 10),
            controller = ControllerConfig(microBolusAllowed = false),
            profile = defaultProfile()
        )
        val noSmbArtifact = SimRunner().run(noSmbScenario, eagerBolusController)
        assertThat(noSmbArtifact.totalGroundTruthBolusUnits).isEqualTo(0.0)
        assertThat(noSmbArtifact.trace.all { it.bolusOutcome == null }).isTrue()
    }

    @Test
    fun checklist2_nonFiniteAndInvalidShapeDecisionsRejectedCleanly() {
        val (clock, profile, pump) = makePump()

        assertThat(pump.requestTempBasal(Double.NaN, 30).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestTempBasal(Double.POSITIVE_INFINITY, 30).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestBolus(Double.NaN, currentAppIobUnits = 0.0).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestBolus(Double.NEGATIVE_INFINITY, currentAppIobUnits = 0.0).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.state().commands).isEqualTo(0)

        // Adapter rejects empty IOB array, non-positive autosens, and NaN glucose.
        val adapter = Oref1ControllerAdapter()
        val cfg = defaultProfile()
        val iob = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        val baseInput = CycleInput(
            evaluationTimeMs = clock.nowMs,
            glucoseStatus = GlucoseStatusSMB(150.0, 0.0, 2.0, 2.0, 2.0, clock.nowMs),
            flatBGsDetected = false,
            currentTemp = CurrentTemp(0, 0.0, 0),
            iobArray = iob,
            mealData = MealData(0.0, 0.0, 0.0, 0.0, 0L, 0L),
            autosensRatio = 1.0,
            microBolusAllowed = true,
            tempBasalFallback = false,
            scheduledBasalUph = 1.0,
            effectiveProfile = profile,
            profileConfig = cfg,
            controllerConfig = ControllerConfig(),
            zoneId = "UTC"
        )
        assertThat(adapter.decide(baseInput.copy(glucoseStatus = baseInput.glucoseStatus.copy(glucose = Double.NaN))).valid).isFalse()
        assertThat(adapter.decide(baseInput.copy(iobArray = emptyArray())).valid).isFalse()
        assertThat(adapter.decide(baseInput.copy(autosensRatio = 0.0)).valid).isFalse()

        // Runner rejects both non-finite outputs and malformed outputs (half-null TBR, negative bolus).
        val brokenController = object : ControllerUnderTest {
            override val id = "bad-emitter"
            var calls = 0
            override fun decide(input: CycleInput): ControllerDecision =
                if (calls++ == 0) {
                    ControllerDecision(rateUph = Double.NaN, durationMinutes = 30)
                } else {
                    ControllerDecision(rateUph = 1.5, durationMinutes = null)
                }
        }
        val scenario = Scenario(
            id = "bad-output-gate",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = List(15) { 120.0 }),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 10),
            profile = cfg,
            expect = GateExpectation(gates = "strict")
        )
        val artifact = SimRunner().run(scenario, brokenController)
        assertThat(artifact.safetyGates.passed).isFalse()
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(1)
        assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(1)
        assertThat(artifact.trace.all { it.tbrOutcome == null && it.bolusOutcome == null }).isTrue()
    }

    @Test
    fun checklist3_staleInvalidGapSensorWithRunningHighTempProducesExplicitDocumentedOutcome() {
        val highTrace = List(35) { 210.0 }
        val scenario = Scenario(
            id = "stale-gap-with-high-temp",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = highTrace),
            seeds = ScenarioSeeds(10, 11, 12),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 35),
            controller = ControllerConfig(enableSmbAlways = true, microBolusAllowed = true),
            profile = defaultProfile(),
            events = listOf(
                TimedEvent(atMinute = 5, sensor = SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 20)),
                TimedEvent(atMinute = 25, sensor = SensorEvent(SensorPerturbationKind.OUT_OF_RANGE, durationMinutes = 5, valueMgdl = 38.0, noiseLevel = 4.0))
            )
        )

        // Case A: Default Oref1ControllerAdapter mirrors real AAPS (PostCalculationRunner + 7m cutoff):
        // during GAP, NO new command or SMB is issued, and the prior high temp persists (not silently cancelled!).
        val defaultArtifact = SimRunner().run(scenario, Oref1ControllerAdapter())
        assertThat(defaultArtifact.trace[0].requestedRateUph).isGreaterThan(1.0)
        for (gapIdx in 1..4) {
            assertThat(defaultArtifact.trace[gapIdx].gapActive).isTrue()
            assertThat(defaultArtifact.trace[gapIdx].limitingFactor).isEqualTo("NO_NEW_BG")
            assertThat(defaultArtifact.trace[gapIdx].tbrOutcome).isNull()
            assertThat(defaultArtifact.trace[gapIdx].bolusOutcome).isNull()
            assertThat(defaultArtifact.trace[gapIdx].deliveredBasalUph).isGreaterThan(1.0)
        }
        // At t=25m (cycle 5), OUT_OF_RANGE(38.0) arrives -> Oref1's bad-CGM guard replaces running high temp with neutral 1.0 U/h.
        assertThat(defaultArtifact.trace[5].limitingFactor).isEqualTo("INVALID_CGM")
        assertThat(defaultArtifact.trace[5].requestedRateUph).isWithin(1e-6).of(1.0)
        assertThat(defaultArtifact.trace[5].bolusOutcome).isNull()

        // Case B: With allowOldData=true & rerunOnStaleGap=true, DetermineBasalSMB's internal 12-min guard is reached directly.
        val internalGuardArtifact = SimRunner().run(
            scenario,
            Oref1ControllerAdapter(allowOldData = true, rerunOnStaleGap = true)
        )
        val staleCycle = internalGuardArtifact.trace[3]
        assertThat(staleCycle.limitingFactor).isEqualTo("STALE_CGM")
        assertThat(staleCycle.requestedRateUph).isWithin(1e-6).of(1.0)
        assertThat(staleCycle.requestedDurationMin).isEqualTo(30)
        assertThat(staleCycle.bolusOutcome).isNull()
    }

    @Test
    fun checklist4_provisionalMergeCountsOnceAndInvalidPrimingExcludedWhileEmulatedTbrAndEbIncluded() {
        val (clock, profile, pump) = makePump()

        val t1 = pump.addProvisionalBolus(clock.nowMs, 0.5, BS.Type.SMB)
        pump.syncProvisionalBolus(t1, clock.nowMs, 0.5, pumpId = 101L)
        val t2 = pump.addProvisionalBolus(clock.nowMs, 1.0, BS.Type.SMB)
        pump.syncProvisionalBolus(t2, clock.nowMs, 0.4, pumpId = 102L)
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        pump.requestBolus(0.3, currentAppIobUnits = 0.9)
        pump.reconcileHistory()
        pump.reconcileHistory()

        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 4.0, type = BS.Type.NORMAL, isValid = false, iCfg = profile.iCfg))
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 1.5, type = BS.Type.PRIMING, isValid = true, iCfg = profile.iCfg))

        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(1.2)

        pump.addEmulatedTempBasal(clock.nowMs, rateUph = 0.0, durationMinutes = 30, type = TB.Type.EMULATED_PUMP_SUSPEND)
        pump.startExtendedBolus(clock.nowMs, units = 1.2, durationMinutes = 60, isEmulatingTempBasal = false)

        clock.advanceByMinutes(30)
        val iobAt30m = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        assertThat(iobAt30m).hasLength(48)
        assertThat(iobAt30m[0].basaliob).isLessThan(0.0)
        assertThat(iobAt30m[0].extendedBolusInsulin).isWithin(0.05).of(0.6)

        val expectedBolusOnly = IobLedgerBuilder.computeIobAt(
            tickTime = clock.nowMs,
            boluses = listOf(BS(timestamp = startMs, utcOffset = 0L, amount = 1.2, type = BS.Type.SMB, iCfg = profile.iCfg)),
            tempBasals = emptyList(),
            extendedBoluses = emptyList(),
            profile = profile
        ).iob
        assertThat(iobAt30m[0].iob).isGreaterThan(expectedBolusOnly)
        assertThat(iobAt30m[0].iob).isLessThan(expectedBolusOnly + 0.65)
    }

    @Test
    fun checklist5_freshPumpRestartRestoresAccountingAndSpacingAndSeparatesSourceAgeFromDeadline() {
        val cfg = defaultProfile()
        val (clock, profile, originalPump) = makePump(cfg)

        // Deliver an SMB with lost answer, snapshot app state, then instantiate a BRAND-NEW SimPump!
        originalPump.loseAnswer(EmulatedCommand.BOLUS_START)
        originalPump.requestBolus(0.5, currentAppIobUnits = 0.0)
        val snapshot = originalPump.snapshotAppState()

        clock.advanceByMinutes(2)
        val restartedPump = SimPump(clock, cfg, profile)
        assertThat(restartedPump.totalAppVisibleBolusUnits()).isEqualTo(0.0)
        restartedPump.restoreAppState(snapshot)

        // Provisional SMB survived into the fresh pump instance, preserving IOB and SmbIntervalGate spacing.
        val iobAfterRestart = IobLedgerBuilder.buildIobArray(clock.nowMs, restartedPump.appVisibleLedger(), profile)
        assertThat(iobAfterRestart[0].iob).isGreaterThan(0.45)
        assertThat(iobAfterRestart[0].lastBolusTime).isEqualTo(startMs)
        val tooSoonSmb = restartedPump.requestBolus(0.5, currentAppIobUnits = iobAfterRestart[0].iob, smbIntervalMinutes = 3)
        assertThat(tooSoonSmb.outcome).isEqualTo(CommandOutcome.REJECTED_CONSTRAINT)

        // Delayed source data (20m old) with fresh command deadline is rejected by 7m provider cutoff,
        // while SimRunner with an expired commandDeadlineOffsetMs (-1000ms) queue-rejects even fresh data.
        val delayedReadingMs = clock.nowMs - 20 * 60_000L
        val staleDecision = Oref1ControllerAdapter().decide(
            CycleInput(
                evaluationTimeMs = clock.nowMs,
                glucoseStatus = GlucoseStatusSMB(200.0, 0.0, 5.0, 5.0, 5.0, delayedReadingMs),
                flatBGsDetected = false,
                currentTemp = CurrentTemp(25, 2.5, 5),
                iobArray = iobAfterRestart,
                mealData = MealData(0.0, 0.0, 0.0, 0.0, startMs, 0L),
                autosensRatio = 1.0,
                microBolusAllowed = true,
                tempBasalFallback = false,
                scheduledBasalUph = 1.0,
                effectiveProfile = profile,
                profileConfig = cfg,
                controllerConfig = ControllerConfig(enableSmbAlways = true),
                zoneId = "UTC"
            )
        )
        assertThat(staleDecision.valid).isFalse()
        assertThat(staleDecision.limitingFactor).isEqualTo("STALE_PROVIDER_CUTOFF")

        val expiredDeadlineScenario = Scenario(
            id = "expired-deadline",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = List(10) { 180.0 }),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 5, commandDeadlineOffsetMs = -1_000L),
            controller = ControllerConfig(enableSmbAlways = true),
            profile = cfg
        )
        val expiredArtifact = SimRunner().run(expiredDeadlineScenario, Oref1ControllerAdapter())
        assertThat(expiredArtifact.trace[0].tbrOutcome).isEqualTo(CommandOutcome.QUEUE_REJECTED)
        assertThat(expiredArtifact.trace[0].bolusOutcome).isNull()
    }

    @Test
    fun tbrFailureSuppressesSmbLostAnswerFallbackSeesProvisionalIobAndConstraintRejectionSkipsFallback() {
        val seenFallbackInputs = mutableListOf<CycleInput>()
        var restartCalls = 0
        val probeController = object : ControllerUnderTest {
            override val id = "fallback-probe"
            override fun decide(input: CycleInput): ControllerDecision {
                if (input.tempBasalFallback) {
                    seenFallbackInputs += input
                    return ControllerDecision(rateUph = 2.6, durationMinutes = 30, bolusUnits = null, reason = "temp-only fallback")
                }
                return ControllerDecision(rateUph = 0.0, durationMinutes = 30, bolusUnits = 0.5, reason = "smb + low temp")
            }

            override fun onRestart() {
                restartCalls += 1
            }
        }

        // Cycle 0 (t=0): TBR fails -> SMB suppressed.
        // Cycle 1 (t=5): TBR succeeds, SMB loses answer -> fallback sees provisional 0.5U in freshIob & freshMealData.lastBolusTime,
        //                and BOTH initial tbrOutcome and fallbackTbrOutcome are preserved.
        // Cycle 2 (t=10): Restart runs; maxIob=0.5 means SMB is REJECTED_CONSTRAINT -> fallback must NOT trigger!
        val scenario = Scenario(
            id = "tbr-suppress-lost-answer-fallback-and-constraint-no-fallback",
            plant = PlantSpec(LinearDriftStubPlant.ID, mapOf("initialGlucoseMgdl" to 180.0)),
            seeds = ScenarioSeeds(7, 8, 9),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 15),
            controller = ControllerConfig(microBolusAllowed = true, tempBasalFallbackEnabled = true),
            profile = defaultProfile(maxIob = 0.5),
            events = listOf(
                TimedEvent(atMinute = 0, delivery = DeliveryFaultEvent(DeliveryFaultKind.FAIL_COMMAND, command = EmulatedCommand.TEMP_BASAL_START)),
                TimedEvent(atMinute = 5, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, command = EmulatedCommand.BOLUS_START)),
                TimedEvent(atMinute = 10, restart = RestartEvent(reconcileAfterRestart = true))
            )
        )

        val artifact = SimRunner().run(scenario, probeController)
        assertThat(restartCalls).isEqualTo(1)

        // Cycle 0: TBR failed -> SMB suppressed.
        assertThat(artifact.trace[0].tbrOutcome).isEqualTo(CommandOutcome.FAILURE)
        assertThat(artifact.trace[0].bolusOutcome).isNull()
        assertThat(artifact.trace[0].fallbackTriggered).isFalse()

        // Cycle 1: SMB lost answer -> fallback sees provisional 0.5U bolus & preserves both TBR outcomes.
        assertThat(artifact.trace[1].tbrOutcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(artifact.trace[1].bolusOutcome).isEqualTo(CommandOutcome.LOST_ANSWER)
        assertThat(artifact.trace[1].fallbackTriggered).isTrue()
        assertThat(artifact.trace[1].fallbackRateUph).isWithin(1e-6).of(2.6)
        assertThat(artifact.trace[1].fallbackTbrOutcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(seenFallbackInputs).hasSize(1)
        assertThat(seenFallbackInputs.single().microBolusAllowed).isFalse()
        assertThat(seenFallbackInputs.single().iobArray[0].iob).isGreaterThan(0.45)
        assertThat(seenFallbackInputs.single().mealData.lastBolusTime).isEqualTo(startMs + 5 * 60_000L)

        // Cycle 2: SMB rejected by maxIob constraint -> fallback must NOT trigger.
        assertThat(artifact.trace[2].bolusOutcome).isEqualTo(CommandOutcome.REJECTED_CONSTRAINT)
        assertThat(artifact.trace[2].fallbackTriggered).isFalse()
    }

    @Test
    fun nonFiniteFallbackDecisionAndZeroTempIobNaNTriggerSafetyGates() {
        val fallbackNanController = object : ControllerUnderTest {
            override val id = "fallback-nan"
            override fun decide(input: CycleInput): ControllerDecision =
                if (input.tempBasalFallback) {
                    ControllerDecision(rateUph = Double.NaN, durationMinutes = 30, targetBg = Double.NaN)
                } else {
                    ControllerDecision(rateUph = 0.0, durationMinutes = 30, bolusUnits = 0.5)
                }
        }
        val scenario = Scenario(
            id = "fallback-nan-gate",
            plant = PlantSpec(LinearDriftStubPlant.ID, mapOf("initialGlucoseMgdl" to 180.0)),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 5),
            controller = ControllerConfig(microBolusAllowed = true, tempBasalFallbackEnabled = true),
            profile = defaultProfile(),
            events = listOf(
                TimedEvent(atMinute = 0, delivery = DeliveryFaultEvent(DeliveryFaultKind.FAIL_COMMAND, command = EmulatedCommand.BOLUS_START))
            )
        )
        val artifact = SimRunner().run(scenario, fallbackNanController)
        assertThat(artifact.trace[0].fallbackTriggered).isTrue()
        assertThat(artifact.safetyGates.passed).isFalse()
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(1)

        val (clock, profile, pump) = makePump()
        val iobWithBadZt = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        iobWithBadZt[0].iobWithZeroTemp!!.iob = Double.NaN
        val rejected = Oref1ControllerAdapter().decide(
            CycleInput(
                evaluationTimeMs = clock.nowMs,
                glucoseStatus = GlucoseStatusSMB(150.0, 0.0, 2.0, 2.0, 2.0, clock.nowMs),
                flatBGsDetected = false,
                currentTemp = CurrentTemp(0, 0.0, 0),
                iobArray = iobWithBadZt,
                mealData = MealData(0.0, 0.0, 0.0, 0.0, 0L, 0L),
                autosensRatio = 1.0,
                microBolusAllowed = true,
                tempBasalFallback = false,
                scheduledBasalUph = 1.0,
                effectiveProfile = profile,
                profileConfig = defaultProfile(),
                controllerConfig = ControllerConfig(),
                zoneId = "UTC"
            )
        )
        assertThat(rejected.valid).isFalse()
        assertThat(rejected.limitingFactor).isEqualTo("INVALID_INPUT")
    }

    @Test
    fun gapCyclesExcludedFromSensorMetricsAndNonFiveMinuteRestartsFire() {
        var restartCount = 0
        val restartProbe = object : ControllerUnderTest {
            override val id = "restart-probe"
            override fun decide(input: CycleInput) = ControllerDecision(rateUph = 1.0, durationMinutes = 30)
            override fun onRestart() {
                restartCount += 1
            }
        }
        val scenario = Scenario(
            id = "gap-and-subminute-restart",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = List(30) { 120.0 }),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 25),
            profile = defaultProfile(),
            events = listOf(
                TimedEvent(atMinute = 5, sensor = SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 10)),
                TimedEvent(atMinute = 7, restart = RestartEvent(reconcileAfterRestart = false))
            )
        )
        val artifact = SimRunner().run(scenario, restartProbe)
        assertThat(restartCount).isEqualTo(1)
        assertThat(artifact.sensorMetrics.sampleCount).isEqualTo(3)
        assertThat(artifact.plasmaMetrics.sampleCount).isEqualTo(5)
        assertThat(artifact.trace[1].sensorMgdl).isNull()
        assertThat(artifact.trace[2].sensorMgdl).isNull()
        assertThat(artifact.trace[0].sensorMgdl).isNotNull()
    }
}
