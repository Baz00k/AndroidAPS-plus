package app.aaps.plus.closedloop.sim.calibration

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.LinearDriftStubPlant
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.pump.AppVisibleLedgerSnapshot
import app.aaps.plus.closedloop.sim.pump.IobLedgerBuilder
import app.aaps.plus.closedloop.sim.pump.SimPump
import app.aaps.plus.closedloop.sim.runner.AapsMealDataTracker
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.runner.MealBolusPolicy
import app.aaps.plus.closedloop.sim.runner.MealDataMode
import app.aaps.plus.closedloop.sim.runner.SimRunOptions
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultEvent
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultKind
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.MealEvent
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.RestartEvent
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScenarioSeeds
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * Fast PR calibration & MealData verification suite (< 30s).
 * Runs representative subjects (`jacobs-ref`, `adult-01`, `adult-05`) over 3 DST-crossing days
 * against both classic SMB and `dynIsfMode = true` across all three announcement modes.
 */
class Oref1CalibrationTest {

    @Test
    fun aapsMealDataTrackerComputesDeviationBasedCobAndNonZeroSlopes() {
        val tracker = AapsMealDataTracker(min5mCarbImpactMgdl = 8.0, maxCarbAbsorptionHours = 6.0)
        val start = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")

        // Simulate a 45g meal rising then peaking and falling over 90 minutes.
        val bgs = listOf(
            100.0, 102.0, 108.0, 118.0, 130.0, 144.0, 155.0, 162.0, 165.0,
            164.0, 160.0, 154.0, 147.0, 140.0, 133.0, 127.0, 122.0, 118.0
        )
        var sawPositiveMinSlope = false
        var sawNegativeMaxSlope = false
        var cobAtMeal = 0.0
        var cobAtEnd = 0.0

        for ((idx, bg) in bgs.withIndex()) {
            val now = start + idx * VirtualClock.MS_PER_FIVE_MINUTES
            val newMeals = if (idx == 0) listOf(now to 45.0) else emptyList()
            val md = tracker.onCycle(
                nowMs = now,
                bgMgdl = bg,
                gapActive = false,
                iobActivity = 0.015,
                sensMgdlPerU = 50.0,
                carbRatioGPerU = 10.0,
                newMeals = newMeals,
                lastBolusTime = start
            )
            if (idx == 0) cobAtMeal = md.mealCOB
            if (idx == bgs.lastIndex) cobAtEnd = md.mealCOB
            if (md.slopeFromMinDeviation > 0.0) sawPositiveMinSlope = true
            if (md.slopeFromMaxDeviation < 0.0) sawNegativeMaxSlope = true
        }

        assertThat(cobAtMeal).isWithin(0.01).of(45.0)
        assertThat(cobAtEnd).isLessThan(cobAtMeal - 20.0)
        assertThat(sawPositiveMinSlope).isTrue()
        assertThat(sawNegativeMaxSlope).isTrue()
    }

    @Test
    fun representativeCohortCalibrationLandsInHonestBandAcrossModes() {
        val representativeIndices = listOf(0, 1, 5) // jacobs-ref, adult-01, adult-05
        val days = 3

        for (orefMode in OrefMode.entries) {
            val wizardResults = representativeIndices.map { idx ->
                CalibrationScenarios.runSubject(idx, days, orefMode, AnnouncementMode.ANNOUNCED_WIZARD)
            }
            val smbOnlyResults = representativeIndices.map { idx ->
                CalibrationScenarios.runSubject(idx, days, orefMode, AnnouncementMode.ANNOUNCED_SMB_ONLY)
            }
            val uamResults = representativeIndices.map { idx ->
                CalibrationScenarios.runSubject(idx, days, orefMode, AnnouncementMode.UNANNOUNCED_UAM)
            }

            val wizardSummary = CalibrationScenarios.summarize(orefMode, AnnouncementMode.ANNOUNCED_WIZARD, wizardResults)
            val smbOnlySummary = CalibrationScenarios.summarize(orefMode, AnnouncementMode.ANNOUNCED_SMB_ONLY, smbOnlyResults)
            val uamSummary = CalibrationScenarios.summarize(orefMode, AnnouncementMode.UNANNOUNCED_UAM, uamResults)

            // Every run must be finite with zero invalid controller outputs.
            for (res in wizardResults + smbOnlyResults + uamResults) {
                assertThat(res.artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                assertThat(res.artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                assertThat(res.artifact.safetyGates.invalidOutputCount).isEqualTo(0)
                assertThat(res.artifact.trace).hasSize(days * 288)
            }

            // Stage 2 calibration gate on primary announced wizard mode:
            // TBR < 4%, realistic TIR (no runaway hyper, no systematic severe hypo).
            assertThat(wizardSummary.sensorTbr70Median).isLessThan(4.0)
            assertThat(wizardSummary.plasmaTbr70Median).isLessThan(4.0)
            assertThat(wizardSummary.sensorTirMedian).isAtLeast(60.0)
            assertThat(wizardSummary.sensorTirMedian).isAtMost(100.0)

            // Announced wizard should outperform fully unannounced UAM on median TIR (physical feedforward advantage).
            assertThat(wizardSummary.sensorTirMedian).isGreaterThan(uamSummary.sensorTirMedian)

            // SMB-only and UAM must also remain physiologically plausible (no runaway hyper > 400 or total hypo collapse).
            assertThat(smbOnlySummary.sensorTirMedian).isAtLeast(45.0)
            assertThat(uamSummary.sensorTirMedian).isAtLeast(35.0)
            if (orefMode == OrefMode.CLASSIC_SMB) {
                assertThat(wizardSummary.plasmaTbr54Worst).isEqualTo(0.0)
                assertThat(uamSummary.plasmaTbr54Worst).isEqualTo(0.0)
            }
        }
    }

    @Test
    fun mismatchCohortProfileDerivationIsDeterministicAcrossCalls() {
        val first = MismatchCohort.allSubjects.map { MismatchCohort.derivedProfile(it.id) }
        val second = MismatchCohort.allSubjects.map { MismatchCohort.derivedProfile(it.id) }
        assertThat(first).isEqualTo(second)
        assertThat(first).hasSize(11)
    }

    @Test
    fun pruningWithLoseAnswerReconcileAndRestartNeverDoubleCountsOrResurrects() {
        val startIso = "2024-06-01T00:00:00Z"
        val profile = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, 1.0)),
            isfMgdl = 50.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 110.0,
            diaHours = 6.0,
            peakMinutes = 75,
            maxBasalUph = 4.0,
            maxIobUnits = 10.0,
            maxBolusUnits = 10.0
        )

        // Guard rejects unsafe pruneHours < ceil(maxDia) + 2 (= 8h for 6h DIA).
        val shortScenario = Scenario(
            id = "unsafe-prune-guard",
            plant = PlantSpec(LinearDriftStubPlant.ID),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 60),
            profile = profile
        )
        assertThrows(IllegalArgumentException::class.java) {
            SimRunner().run(shortScenario, Oref1ControllerAdapter(), options = SimRunOptions(pruneLedgerOlderThanHours = 6))
        }

        // 30-hour run with pruning at 12h + early LOSE_ANSWER bolus + BOLUS_ON_PUMP + multiple reconciles + restart.
        val scenario = Scenario(
            id = "prune-reconcile-restart-regression",
            plant = PlantSpec(LinearDriftStubPlant.ID, mapOf("initialGlucoseMgdl" to 160.0)),
            seeds = ScenarioSeeds(11, 12, 13),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 30 * 60),
            controller = ControllerConfig(enableSmbAlways = true, enableSmbWithCob = true, enableUam = true),
            profile = profile,
            events = listOf(
                TimedEvent(atMinute = 10, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, command = EmulatedCommand.BOLUS_START)),
                TimedEvent(atMinute = 20, delivery = DeliveryFaultEvent(DeliveryFaultKind.BOLUS_ON_PUMP, units = 1.5)),
                TimedEvent(atMinute = 40, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY)),
                // After >12h pruning has removed the early confirmed boluses & TBs:
                TimedEvent(atMinute = 16 * 60, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, command = EmulatedCommand.BOLUS_START)),
                TimedEvent(atMinute = 18 * 60, restart = RestartEvent(reconcileAfterRestart = true)),
                TimedEvent(atMinute = 24 * 60, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY)),
                TimedEvent(atMinute = 28 * 60, restart = RestartEvent(reconcileAfterRestart = true))
            ),
            expect = GateExpectation(gates = "prune-regression", allowPlasmaBelow54 = true)
        )
        val artifact = SimRunner().run(
            scenario = scenario,
            controller = Oref1ControllerAdapter(),
            options = SimRunOptions(
                mealDataMode = MealDataMode.AAPS_DEVIATION_BASED,
                initialReservoirUnits = 300.0,
                autoRefillReservoir = true,
                pruneLedgerOlderThanHours = 12
            )
        )
        assertThat(artifact.totalAppVisibleBolusUnits).isWithin(1e-3).of(artifact.totalGroundTruthBolusUnits)
        assertThat(artifact.totalGroundTruthBolusUnits).isGreaterThan(1.5)

        // Direct unit check on SimPump: unconfirmed provisional bolus survives pruning, and pruned TBs are never resurrected.
        val clock = VirtualClock(VirtualClock.parseIsoUtcMs(startIso), "UTC")
        val effProfile = SimEffectiveProfile(profile, clock)
        val pump = SimPump(clock, profile, effProfile, initialReservoirUnits = 300.0)
        pump.requestTempBasal(1.8, 30)
        pump.requestBolus(1.0, currentAppIobUnits = 0.0, type = BS.Type.SMB)
        clock.advanceByMinutes(5)
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        pump.requestBolus(0.5, currentAppIobUnits = 1.0, type = BS.Type.SMB) // unconfirmed provisional
        clock.advanceByMinutes(15 * 60)
        pump.requestBolus(0.4, currentAppIobUnits = 0.0, type = BS.Type.SMB) // newest valid bolus
        pump.pruneAppLedgerOlderThan(clock.nowMs - 12L * 3_600_000L)

        // Provisional 0.5U bolus (pumpId == null) must remain in appBoluses until reconciled; pruned TB must stay gone.
        assertThat(pump.appVisibleLedger().boluses.any { it.ids.pumpId == null && it.amount == 0.5 }).isTrue()
        assertThat(pump.appVisibleLedger().tempBasals).isEmpty()

        val snap = pump.snapshotAppState()
        pump.restoreAppState(snap)
        pump.reconcileHistory()
        assertThat(pump.appVisibleLedger().tempBasals).isEmpty()
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(pump.totalGroundTruthBolusUnits())
        assertThat(pump.totalAppVisibleBolusUnits()).isWithin(1e-6).of(1.9)
    }

    @Test
    fun jitteredMealOnOffFiveMinuteBoundaryIsStrictlyCausalWithNonNegativeCarbAge() {
        val startIso = "2024-06-01T08:00:00Z"
        val startMs = VirtualClock.parseIsoUtcMs(startIso)
        val seenInputs = mutableListOf<CycleInput>()
        val probe = object : ControllerUnderTest {
            override val id = "causality-probe"
            override fun decide(input: CycleInput): ControllerDecision {
                seenInputs += input
                return ControllerDecision(rateUph = 1.0, durationMinutes = 30)
            }
        }
        val profile = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, 1.0)),
            isfMgdl = 50.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 110.0,
            maxIobUnits = 2.0, // smaller than 5.0 U meal bolus to also test manual wizard maxBolus cap!
            maxBolusUnits = 10.0
        )
        // Meal lands strictly at minute 33 (33 % 5 == 3 != 0).
        val scenario = Scenario(
            id = "causal-offgrid-meal",
            plant = PlantSpec(LinearDriftStubPlant.ID, mapOf("initialGlucoseMgdl" to 110.0)),
            seeds = ScenarioSeeds(1, 2, 3),
            clock = ClockConfig(startIso, "UTC", durationMinutes = 60),
            profile = profile,
            events = listOf(
                TimedEvent(atMinute = 33, meal = MealEvent(grams = 50.0, announced = true, jitterMaxMinutes = 0))
            )
        )
        val artifact = SimRunner().run(
            scenario = scenario,
            controller = probe,
            options = SimRunOptions(
                mealDataMode = MealDataMode.AAPS_DEVIATION_BASED,
                mealBolusPolicy = MealBolusPolicy(enabled = true, carbCoverFraction = 1.0)
            )
        )

        // Every cycle must satisfy lastCarbTime <= evaluationTimeMs (no negative lastCarbAge!).
        for (input in seenInputs) {
            assertThat(input.mealData.lastCarbTime).isAtMost(input.evaluationTimeMs)
        }
        // Cycle #6 (t = 30m): meal at t = 33m has NOT happened yet -> zero COB and zero bolus before 30m!
        val c30 = seenInputs[6]
        assertThat(c30.evaluationTimeMs).isEqualTo(startMs + 30 * VirtualClock.MS_PER_MINUTE)
        assertThat(c30.mealData.mealCOB).isEqualTo(0.0)
        assertThat(c30.mealData.lastCarbTime).isEqualTo(0L)
        assertThat(c30.iobArray[0].iob).isWithin(1e-6).of(0.0)

        // During [30m, 35m), manual wizard bolus (5.0 U, capped by maxBolus=10 not maxIob=2) fires at exact t=33m!
        assertThat(artifact.trace[6].deliveredBolusUnits).isWithin(1e-3).of(5.0)

        // Cycle #7 (t = 35m): meal at t = 33m is now visible with exact timestamp 33m (age = +2m) and ~5.0 U IOB.
        val c35 = seenInputs[7]
        assertThat(c35.evaluationTimeMs).isEqualTo(startMs + 35 * VirtualClock.MS_PER_MINUTE)
        assertThat(c35.mealData.lastCarbTime).isEqualTo(startMs + 33 * VirtualClock.MS_PER_MINUTE)
        assertThat(c35.mealData.mealCOB).isGreaterThan(40.0)
        assertThat(c35.iobArray[0].iob).isGreaterThan(4.8)
    }

    @Test
    fun iobLedgerBuilderPreservesNineHourDiaBolusAfterSwitchToFiveHourProfile() {
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T00:00:00Z")
        val nowMs = startMs + 7 * 3_600_000L // 7 hours after bolus: > 5h profile DIA, < 9h bolus DIA
        val clock = VirtualClock(nowMs, "UTC")
        val fiveHourProfile = SimEffectiveProfile(
            ProfileConfig(
                basalSchedule = listOf(ScheduleEntry(0, 1.0)),
                isfMgdl = 50.0,
                carbRatio = 10.0,
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                diaHours = 5.0,
                peakMinutes = 75
            ),
            clock
        )
        val nineHourICfg = ICfg("LongInsulin", peak = 95, dia = 9.0, concentration = 1.0)
        val longDiaBolus = BS(timestamp = startMs, amount = 10.0, type = BS.Type.NORMAL, iCfg = nineHourICfg)

        val iobArray = IobLedgerBuilder.buildIobArray(
            nowMs = nowMs,
            ledger = AppVisibleLedgerSnapshot(boluses = listOf(longDiaBolus), tempBasals = emptyList(), extendedBoluses = emptyList()),
            profile = fiveHourProfile
        )
        val direct = longDiaBolus.iCfg.iobCalcForTreatment(longDiaBolus, nowMs)
        assertThat(direct.iobContrib).isGreaterThan(0.1)
        assertThat(iobArray[0].iob).isWithin(0.01).of(direct.iobContrib)
    }

    @Test
    fun aapsMealDataTrackerDoesNotInjectSyntheticDeviationAfterCgmGap() {
        val tracker = AapsMealDataTracker(min5mCarbImpactMgdl = 8.0, maxCarbAbsorptionHours = 6.0)
        val start = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")

        // Two steady readings at t=0, t=5m (deviation = 0, bgi = 0)
        tracker.onCycle(start, 110.0, gapActive = false, iobActivity = 0.0, sensMgdlPerU = 50.0, carbRatioGPerU = 10.0, newMeals = emptyList(), lastBolusTime = 0L)
        tracker.onCycle(start + 5 * 60_000L, 110.0, gapActive = false, iobActivity = 0.0, sensMgdlPerU = 50.0, carbRatioGPerU = 10.0, newMeals = emptyList(), lastBolusTime = 0L)

        // 20-minute CGM gap (t=10..25m)
        for (m in listOf(10, 15, 20, 25)) {
            tracker.onCycle(start + m * 60_000L, Double.NaN, gapActive = true, iobActivity = 0.05, sensMgdlPerU = 50.0, carbRatioGPerU = 10.0, newMeals = emptyList(), lastBolusTime = 0L)
        }

        // First recovery sample at t=30m with high active insulin (bgi = -12.5): must NOT record synthetic +12.5 deviation!
        val recovery = tracker.onCycle(start + 30 * 60_000L, 100.0, gapActive = false, iobActivity = 0.05, sensMgdlPerU = 50.0, carbRatioGPerU = 10.0, newMeals = emptyList(), lastBolusTime = 0L)
        assertThat(recovery.slopeFromMaxDeviation).isEqualTo(0.0)
        assertThat(recovery.slopeFromMinDeviation).isEqualTo(0.0)

        // Next sample at t=35m: BG drops by -12.5 matching bgi = -12.5 (true deviation = 0).
        // If recovery at t=30m had injected a bogus +12.5 avgDeviation, slopeFromMaxDeviation would be -12.5!
        val next = tracker.onCycle(start + 35 * 60_000L, 87.5, gapActive = false, iobActivity = 0.05, sensMgdlPerU = 50.0, carbRatioGPerU = 10.0, newMeals = emptyList(), lastBolusTime = 0L)
        assertThat(next.slopeFromMaxDeviation).isWithin(1e-6).of(0.0)
    }
}
