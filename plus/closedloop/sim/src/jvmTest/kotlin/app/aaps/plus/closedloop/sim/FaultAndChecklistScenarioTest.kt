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

        // 1. loseCommand: never reaches pump, ground truth unchanged, app unchanged
        pump.loseCommand(EmulatedCommand.TEMP_BASAL_START)
        val lostCmd = pump.requestTempBasal(2.5, 30)
        assertThat(lostCmd.outcome).isEqualTo(CommandOutcome.LOST_COMMAND)
        assertThat(lostCmd.enacted).isFalse()
        assertThat(pump.state().tempBasal).isNull()
        assertThat(pump.currentAppVisibleTemp().duration).isEqualTo(0)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.LOSE_COMMAND }).isTrue()

        // 2. loseAnswer on bolus: pump delivers, answer lost -> provisional kept conservatively, reconciles once
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        val lostAns = pump.requestBolus(0.6, BS.Type.SMB)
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

        // 3. stopNextBolusAt: partial delivery, provisional corrected to partial amount
        clock.advanceByMinutes(5)
        pump.stopNextBolusAt(0.35)
        val partial = pump.requestBolus(1.0, BS.Type.SMB)
        assertThat(partial.outcome).isEqualTo(CommandOutcome.PARTIAL)
        assertThat(partial.acknowledgedValue).isWithin(1e-6).of(0.35)
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(0.95)
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.95)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.STOP_NEXT_BOLUS_AT }).isTrue()

        // 4. breakLink (one-shot) and setOutOfRange (persistent until cleared)
        clock.advanceByMinutes(5)
        pump.breakLink()
        val broken = pump.requestTempBasal(1.8, 30)
        assertThat(broken.outcome).isEqualTo(CommandOutcome.LINK_BROKEN)
        assertThat(pump.state().tempBasal).isNull()
        val recovered = pump.requestTempBasal(1.8, 30)
        assertThat(recovered.outcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.8)

        pump.setOutOfRange(true)
        assertThat(pump.requestTempBasal(0.0, 30).outcome).isEqualTo(CommandOutcome.OUT_OF_RANGE)
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.8)
        pump.setOutOfRange(false)

        // 5. bolusOnPump: delivered immediately in ground truth, invisible to app until history reconcile
        clock.advanceByMinutes(5)
        assertThat(pump.bolusOnPump(1.25)).isTrue()
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(2.20)
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.95)
        pump.reconcileHistory()
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(2.20)

        // 6. shiftPumpClock: pump logs shifted timestamp on history import
        clock.advanceByMinutes(5)
        val driftMs = 3 * 60_000L
        pump.shiftPumpClock(driftMs)
        assertThat(pump.bolusOnPump(0.5)).isTrue()
        pump.reconcileHistory()
        val shiftedBolus = pump.appVisibleLedger().boluses.last()
        assertThat(shiftedBolus.timestamp).isEqualTo(clock.nowMs + driftMs)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.SHIFT_PUMP_CLOCK }).isTrue()
        pump.deliverOneMinute(clock.nowMs)
        assertThat(pump.deliveredLedger().sumOf { it.bolusUnits }).isWithin(1e-6).of(pump.totalGroundTruthBolusUnits())

        // 7. raise(OCCLUSION): suspends physical delivery to plant and rejects new boluses
        clock.advanceByMinutes(1)
        pump.raise(EmulatedAlarm.OCCLUSION)
        assertThat(pump.state().suspended).isTrue()
        assertThat(pump.requestBolus(0.5, BS.Type.SMB).outcome).isEqualTo(CommandOutcome.FAILURE)
        val occludedDelivery = pump.deliverOneMinute(clock.nowMs)
        assertThat(occludedDelivery.basalRateUph).isEqualTo(0.0)
        assertThat(occludedDelivery.bolusUnits).isEqualTo(0.0)
        pump.clearAlarms()

        // 8. queueRejectNext: rejected cleanly before reaching pump
        pump.queueRejectNext(EmulatedCommand.TEMP_BASAL_START)
        val queued = pump.requestTempBasal(0.0, 30)
        assertThat(queued.outcome).isEqualTo(CommandOutcome.QUEUE_REJECTED)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.QUEUE_REJECT }).isTrue()

        // 9. noopNextTbrSuccess: callback succeeds with enacted = false, prior high temp stays active
        pump.noopNextTbrSuccess()
        val noop = pump.requestTempBasal(0.0, 30)
        assertThat(noop.outcome).isEqualTo(CommandOutcome.NOOP_SUCCESS)
        assertThat(noop.enacted).isFalse()
        assertThat(pump.state().tempBasal?.absolute).isWithin(1e-6).of(1.8)
        assertThat(pump.firedFaults().any { it.fault == DeliveryFaultKind.NOOP_TBR_SUCCESS }).isTrue()
    }

    @Test
    fun checklist1_finiteLimitsAndZeroConstraintsEnforcedAfterQuantization() {
        // Rounding 2.04 to 0.05 step would produce 2.05 > maxBasal 2.03; harness must cap at 2.00.
        val (_, _, tightPump) = makePump(defaultProfile(maxBasal = 2.03, maxIob = 1.03, maxBolus = 0.83))
        val tbrAbove = tightPump.requestTempBasal(2.04, 30)
        assertThat(tbrAbove.outcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(tbrAbove.quantizedValue).isWithin(1e-6).of(2.00)

        // Exact boundary equality (2.00) succeeds.
        val tbrEqual = tightPump.requestTempBasal(2.00, 30)
        assertThat(tbrEqual.quantizedValue).isWithin(1e-6).of(2.00)

        // Bolus limited by both maxBolus (0.83 -> 0.80) and maxIob remaining (1.03 - 0.50 = 0.53 -> 0.50).
        val bolMaxCap = tightPump.requestBolus(1.0, BS.Type.SMB, currentAppIobUnits = 0.0)
        assertThat(bolMaxCap.quantizedValue).isWithin(1e-6).of(0.80)
        val bolExposureCap = tightPump.requestBolus(1.0, BS.Type.SMB, currentAppIobUnits = 0.50)
        assertThat(bolExposureCap.quantizedValue).isWithin(1e-6).of(0.50)

        // Negative basal-deviation IOB increases remaining exposure up to maxBolus cap.
        val bolNegIob = tightPump.requestBolus(1.0, BS.Type.SMB, currentAppIobUnits = -0.40)
        assertThat(bolNegIob.quantizedValue).isWithin(1e-6).of(0.80)

        // Zero constraint (maxIob = 0.0, LGS): no bolus allowed, and above-scheduled-basal rate capped to scheduled (1.0).
        val (_, _, lgsPump) = makePump(defaultProfile(maxBasal = 4.0, maxIob = 0.0))
        val lgsBolus = lgsPump.requestBolus(0.5, BS.Type.SMB, currentAppIobUnits = -0.5)
        assertThat(lgsBolus.outcome).isEqualTo(CommandOutcome.REJECTED_CONSTRAINT)
        assertThat(lgsBolus.quantizedValue).isEqualTo(0.0)
        val lgsHighTbr = lgsPump.requestTempBasal(2.5, 30)
        assertThat(lgsHighTbr.quantizedValue).isWithin(1e-6).of(1.0)
        val lgsZeroTbr = lgsPump.requestTempBasal(0.0, 30)
        assertThat(lgsZeroTbr.quantizedValue).isEqualTo(0.0)
    }

    @Test
    fun checklist2_nonFiniteInputsAndOutputsRejectedCleanlyAtHarnessAndAdapterBoundaries() {
        val (clock, profile, pump) = makePump()

        // Pump directly rejects NaN and +/-Infinity without sending anything to hardware.
        assertThat(pump.requestTempBasal(Double.NaN, 30).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestTempBasal(Double.POSITIVE_INFINITY, 30).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestBolus(Double.NaN, BS.Type.SMB).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.requestBolus(Double.NEGATIVE_INFINITY, BS.Type.SMB).outcome).isEqualTo(CommandOutcome.REJECTED_NON_FINITE)
        assertThat(pump.state().commands).isEqualTo(0)

        // Adapter rejects NaN glucose cleanly without calling DetermineBasalSMB.
        val adapter = Oref1ControllerAdapter()
        val cfg = defaultProfile()
        val iob = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        val badDecision = adapter.decide(
            CycleInput(
                evaluationTimeMs = clock.nowMs,
                glucoseStatus = GlucoseStatusSMB(Double.NaN, 0.0, 0.0, 0.0, 0.0, clock.nowMs),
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
        )
        assertThat(badDecision.valid).isFalse()
        assertThat(badDecision.limitingFactor).isEqualTo("INVALID_INPUT")

        // Runner rejects non-finite controller output and records it in safetyGates.
        val brokenController = object : ControllerUnderTest {
            override val id = "nan-emitter"
            override fun decide(input: CycleInput) = ControllerDecision(rateUph = Double.NaN, durationMinutes = 30)
        }
        val scenario = Scenario(
            id = "nan-output-gate",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = listOf(120.0, 120.0, 120.0, 120.0, 120.0, 120.0)),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 10),
            profile = cfg,
            expect = GateExpectation(gates = "strict")
        )
        val artifact = SimRunner().run(scenario, brokenController)
        assertThat(artifact.safetyGates.passed).isFalse()
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(2)
        assertThat(artifact.trace.all { it.tbrOutcome == null && it.bolusOutcome == null }).isTrue()
    }

    @Test
    fun checklist3_staleInvalidGapSensorWithRunningHighTempProducesExplicitDocumentedOutcome() {
        // Case A: Oref1 replaces an active high temp (> basal) with a 30m neutral temp when CGM is stale/gap/error/flat.
        val highTrace = List(35) { 210.0 }
        val scenarioOref = Scenario(
            id = "stale-gap-with-high-temp-oref1",
            plant = PlantSpec(ScriptedTraceStubPlant.ID, trace = highTrace),
            seeds = ScenarioSeeds(10, 11, 12),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 35),
            controller = ControllerConfig(enableSmbAlways = false, microBolusAllowed = false),
            profile = defaultProfile(),
            events = listOf(
                TimedEvent(atMinute = 5, sensor = SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 20)),
                TimedEvent(atMinute = 25, sensor = SensorEvent(SensorPerturbationKind.OUT_OF_RANGE, durationMinutes = 5, valueMgdl = 38.0, noiseLevel = 4.0))
            )
        )
        val orefArtifact = SimRunner().run(scenarioOref, Oref1ControllerAdapter())

        // Cycle 0 (t=0, BG=210) sets a high temp > 1.0 U/h.
        assertThat(orefArtifact.trace[0].requestedRateUph).isGreaterThan(1.0)
        // Cycle 3 (t=15m, gap active, minAgo=15 > 12) triggers Oref1 stale guard -> replaces high temp with neutral 1.0 U/h.
        val staleCycle = orefArtifact.trace[3]
        assertThat(staleCycle.gapActive).isTrue()
        assertThat(staleCycle.limitingFactor).isEqualTo("STALE_CGM")
        assertThat(staleCycle.requestedRateUph).isWithin(1e-6).of(1.0)
        assertThat(staleCycle.requestedDurationMin).isEqualTo(30)
        assertThat(staleCycle.bolusOutcome).isNull()

        // Case B: A controller returning no decision (valid=false) on stale input does NOT silently cancel the running high temp.
        val noDecisionOnStale = object : ControllerUnderTest {
            override val id = "no-decision-on-stale"
            override fun decide(input: CycleInput): ControllerDecision {
                val ageMin = (input.evaluationTimeMs - input.glucoseStatus.date) / 60_000.0
                if (ageMin > 12.0) {
                    return ControllerDecision(valid = false, limitingFactor = "STALE_NO_DECISION", reason = "Stale CGM: no decision")
                }
                return ControllerDecision(rateUph = 2.4, durationMinutes = 30, reason = "High temp")
            }
        }
        val noDecisionArtifact = SimRunner().run(scenarioOref, noDecisionOnStale)
        assertThat(noDecisionArtifact.trace[0].deliveredBasalUph).isWithin(1e-6).of(2.4)
        // At t=15m (cycle 3), controller emits no decision -> prior 2.4 U/h temp persists rather than silently canceling.
        assertThat(noDecisionArtifact.trace[3].tbrOutcome).isNull()
        assertThat(noDecisionArtifact.trace[3].deliveredBasalUph).isWithin(1e-6).of(2.4)
    }

    @Test
    fun checklist4_provisionalMergeCountsOnceAndInvalidPrimingExcludedWhileEmulatedTbrAndEbIncluded() {
        val (clock, profile, pump) = makePump()

        // 1. Provisional -> confirmed (amount unchanged)
        val t1 = pump.addProvisionalBolus(clock.nowMs, 0.5, BS.Type.SMB)
        pump.syncProvisionalBolus(t1, clock.nowMs, 0.5, pumpId = 101L)
        // 2. Provisional -> corrected (partial delivery: 1.0 -> 0.4)
        val t2 = pump.addProvisionalBolus(clock.nowMs, 1.0, BS.Type.SMB)
        pump.syncProvisionalBolus(t2, clock.nowMs, 0.4, pumpId = 102L)
        // 3. Provisional -> merged via lost answer + history reconcile (counts once)
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        pump.requestBolus(0.3, BS.Type.SMB)
        pump.reconcileHistory()
        pump.reconcileHistory() // idempotent second reconcile

        // 4. Invalid and priming records excluded
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 4.0, type = BS.Type.NORMAL, isValid = false, iCfg = profile.iCfg))
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 1.5, type = BS.Type.PRIMING, isValid = true, iCfg = profile.iCfg))

        // Valid bolus sum must be 0.5 + 0.4 + 0.3 = 1.2 U (never doubled, invalid/priming excluded).
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(1.2)

        // 5. Emulated TBR (suspend) + Extended Bolus included in IOB
        pump.addEmulatedTempBasal(clock.nowMs, rateUph = 0.0, durationMinutes = 30, type = TB.Type.EMULATED_PUMP_SUSPEND)
        pump.startExtendedBolus(clock.nowMs, units = 1.2, durationMinutes = 60, isEmulatingTempBasal = false)

        clock.advanceByMinutes(30)
        val iobAt30m = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        assertThat(iobAt30m).hasLength(48)
        assertThat(iobAt30m[0].basaliob).isLessThan(0.0)
        assertThat(iobAt30m[0].extendedBolusInsulin).isWithin(0.05).of(0.6)

        // Verify iob matches direct sum without invalid/priming boluses.
        val expectedBolusOnly = IobLedgerBuilder.computeIobAt(
            tickTime = clock.nowMs,
            boluses = listOf(BS(timestamp = startMs, utcOffset = 0L, amount = 1.2, type = BS.Type.SMB, iCfg = profile.iCfg)),
            tempBasals = emptyList(),
            extendedBoluses = emptyList(),
            profile = profile
        ).iob
        assertThat(iobAt30m[0].iob).isGreaterThan(expectedBolusOnly) // +0.6U EB outweighs -0.5U suspend slightly
        assertThat(iobAt30m[0].iob).isLessThan(expectedBolusOnly + 0.65)
    }

    @Test
    fun checklist5_restartPreservesAccountingAndSpacingAndSeparatesSourceAgeFromCommandDeadline() {
        val (clock, profile, pump) = makePump()

        // Deliver an SMB with lost answer, then simulate app restart before reconcile.
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        pump.requestBolus(0.5, BS.Type.SMB)
        val snapshot = pump.snapshotAppState()

        clock.advanceByMinutes(2)
        pump.restoreAppState(snapshot)

        // Provisional SMB survived restart, preserving both accounting and lastBolusTime spacing!
        val iobAfterRestart = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        assertThat(iobAfterRestart[0].iob).isGreaterThan(0.45)
        assertThat(iobAfterRestart[0].lastBolusTime).isEqualTo(startMs)

        // Reconciling after restart confirms the provisional record without double-counting.
        pump.reconcileHistory()
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(0.5)
        assertThat(pump.totalGroundTruthBolusUnits()).isWithin(1e-6).of(0.5)

        // Separate delayed source data age from command deadline:
        // (a) Fresh command deadline (now + 60s) with delayed source data (reading 20m old) -> controller sees stale source!
        val delayedReadingTimeMs = clock.nowMs - 20 * 60_000L
        val staleDecision = Oref1ControllerAdapter().decide(
            CycleInput(
                evaluationTimeMs = clock.nowMs,
                glucoseStatus = GlucoseStatusSMB(200.0, 0.0, 5.0, 5.0, 5.0, delayedReadingTimeMs),
                flatBGsDetected = false,
                currentTemp = CurrentTemp(25, 2.5, 5),
                iobArray = iobAfterRestart,
                mealData = MealData(0.0, 0.0, 0.0, 0.0, startMs, 0L),
                autosensRatio = 1.0,
                microBolusAllowed = true,
                tempBasalFallback = false,
                scheduledBasalUph = 1.0,
                effectiveProfile = profile,
                profileConfig = defaultProfile(),
                controllerConfig = ControllerConfig(enableSmbAlways = true),
                zoneId = "UTC"
            )
        )
        assertThat(staleDecision.limitingFactor).isEqualTo("STALE_CGM")
        assertThat(staleDecision.bolusUnits).isNull()
        // Enacting the resulting neutral-temp with a fresh deadline succeeds.
        val freshDeadlineResult = pump.requestTempBasal(
            staleDecision.rateUph!!,
            staleDecision.durationMinutes!!,
            commandDeadlineMs = clock.nowMs + 60_000L
        )
        assertThat(freshDeadlineResult.outcome).isEqualTo(CommandOutcome.SUCCESS)

        // (b) Expired command deadline (now - 1s) is queue-rejected even for valid fresh inputs.
        val expiredDeadlineResult = pump.requestTempBasal(
            rateUph = 1.5,
            durationMinutes = 30,
            commandDeadlineMs = clock.nowMs - 1_000L
        )
        assertThat(expiredDeadlineResult.outcome).isEqualTo(CommandOutcome.QUEUE_REJECTED)
    }

    @Test
    fun tbrFailureSuppressesSmbAndSmbFailureTriggersTempOnlyFallbackRecomputation() {
        val seenFallbackInputs = mutableListOf<CycleInput>()
        val probeController = object : ControllerUnderTest {
            override val id = "fallback-probe"
            override fun decide(input: CycleInput): ControllerDecision {
                if (input.tempBasalFallback) {
                    seenFallbackInputs += input
                    return ControllerDecision(rateUph = 2.6, durationMinutes = 30, bolusUnits = null, reason = "temp-only fallback")
                }
                return ControllerDecision(rateUph = 0.0, durationMinutes = 30, bolusUnits = 0.5, reason = "smb + low temp")
            }
        }

        // Cycle 0: TBR fails -> SMB must be suppressed (bolusOutcome == null).
        // Cycle 1: TBR succeeds, SMB fails -> temp-only fallback recomputes with microBolusAllowed=false & tempBasalFallback=true.
        val scenario = Scenario(
            id = "tbr-suppress-and-smb-fallback",
            plant = PlantSpec(LinearDriftStubPlant.ID, mapOf("initialGlucoseMgdl" to 180.0)),
            seeds = ScenarioSeeds(7, 8, 9),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 15),
            controller = ControllerConfig(microBolusAllowed = true, tempBasalFallbackEnabled = true),
            profile = defaultProfile(),
            events = listOf(
                TimedEvent(atMinute = 0, delivery = DeliveryFaultEvent(DeliveryFaultKind.FAIL_COMMAND, command = EmulatedCommand.TEMP_BASAL_START)),
                TimedEvent(atMinute = 5, delivery = DeliveryFaultEvent(DeliveryFaultKind.FAIL_COMMAND, command = EmulatedCommand.BOLUS_START)),
                TimedEvent(atMinute = 10, restart = RestartEvent(reconcileAfterRestart = true))
            )
        )

        val artifact = SimRunner().run(scenario, probeController)
        // Cycle 0: TBR failed -> SMB suppressed completely.
        assertThat(artifact.trace[0].tbrOutcome).isEqualTo(CommandOutcome.FAILURE)
        assertThat(artifact.trace[0].bolusOutcome).isNull()
        assertThat(artifact.trace[0].fallbackTriggered).isFalse()

        // Cycle 1: SMB failed -> fallback triggered with microBolusAllowed=false, setting higher temp-only rate 2.6 U/h.
        assertThat(artifact.trace[1].bolusOutcome).isEqualTo(CommandOutcome.FAILURE)
        assertThat(artifact.trace[1].fallbackTriggered).isTrue()
        assertThat(artifact.trace[1].requestedRateUph).isWithin(1e-6).of(2.6)
        assertThat(artifact.trace[1].tbrOutcome).isEqualTo(CommandOutcome.SUCCESS)
        assertThat(seenFallbackInputs).hasSize(1)
        assertThat(seenFallbackInputs.single().microBolusAllowed).isFalse()
        assertThat(seenFallbackInputs.single().tempBasalFallback).isTrue()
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

        // Verify Oref1ControllerAdapter rejects non-finite iobWithZeroTemp.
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
        // 5 cycles total (0, 5, 10, 15, 20); cycles at 5m and 10m are GAP -> 3 valid sensor samples.
        assertThat(artifact.sensorMetrics.sampleCount).isEqualTo(3)
        assertThat(artifact.plasmaMetrics.sampleCount).isEqualTo(5)
        assertThat(artifact.trace[1].sensorMgdl).isNull()
        assertThat(artifact.trace[2].sensorMgdl).isNull()
        assertThat(artifact.trace[0].sensorMgdl).isNotNull()
    }
}
