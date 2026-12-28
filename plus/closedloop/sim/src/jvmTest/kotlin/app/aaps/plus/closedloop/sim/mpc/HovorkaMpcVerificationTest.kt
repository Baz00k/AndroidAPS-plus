package app.aaps.plus.closedloop.sim.mpc

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.data.Block
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.pump.AppVisibleLedgerSnapshot
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.calibration.OrefMode
import app.aaps.plus.closedloop.sim.data.DatasetCorpus
import app.aaps.plus.closedloop.sim.data.DatasetSource
import app.aaps.plus.closedloop.sim.data.DatedProfile
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.replay.CohortController
import app.aaps.plus.closedloop.sim.replay.CohortMarkdown
import app.aaps.plus.closedloop.sim.replay.CohortReplayRunner
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory
import app.aaps.plus.closedloop.sim.replay.ReplayConfig
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultEvent
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultKind
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.MealEvent
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.RestartEvent
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class HovorkaMpcVerificationTest {

    private val runner = SimRunner()

    @Test
    fun unitBoundaryMatchesAapsConstantsExactly() {
        assertThat(HovorkaUnits.MMOLL_TO_MGDL).isEqualTo(Constants.MMOLL_TO_MGDL)
        assertThat(HovorkaUnits.M0_MMOL_PER_G).isWithin(1e-12).of(1000.0 / (10.0 * Constants.MMOLL_TO_MGDL))
    }

    @Test
    fun threeDayAnnouncedScenariosPassTier1SafetyOnReferenceAndHardSubject() {
        for (subjectIndex in listOf(0, 2, 6, 8)) {
            val subject = MismatchCohort.subjectByIndex(subjectIndex)
            val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
            for (annMode in listOf(AnnouncementMode.ANNOUNCED_WIZARD, AnnouncementMode.ANNOUNCED_SMB_ONLY)) {
                val scenario = CalibrationScenarios.buildScenario(
                    subjectIndex = subjectIndex,
                    derived = derived,
                    days = 3,
                    orefMode = OrefMode.CLASSIC_SMB,
                    announcementMode = annMode
                ).copy(
                    id = "mpc-verify-${subject.id}-${annMode.name.lowercase()}-3d",
                    expect = GateExpectation(gates = "stage3-tier1", allowPlasmaBelow54 = false, maxTbr70Pct = 1.0)
                )
                val adapter = HovorkaMpcControllerAdapter(
                    bodyWeightKg = subject.parameters.bwKg,
                    nanoTimeProvider = { 0L }
                )
                val artifact = runner.run(scenario, adapter, options = CalibrationScenarios.buildRunOptions(annMode))

                assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
                assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
                assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
                val minExpectedTir = if (subjectIndex == 8 && annMode == AnnouncementMode.ANNOUNCED_SMB_ONLY) 52.0 else 60.0
                assertThat(artifact.sensorMetrics.tirPct).isGreaterThan(minExpectedTir)
            }
        }
    }

    @Test
    fun threeDayUnannouncedUamScenariosPassTier1SafetyAndCloseGapOnReferenceAndHardSubjects() {
        for (subjectIndex in listOf(0, 5, 6, 8)) {
            val subject = MismatchCohort.subjectByIndex(subjectIndex)
            val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
            val scenario = CalibrationScenarios.buildScenario(
                subjectIndex = subjectIndex,
                derived = derived,
                days = 3,
                orefMode = OrefMode.CLASSIC_SMB,
                announcementMode = AnnouncementMode.UNANNOUNCED_UAM
            ).copy(
                id = "mpc-verify-${subject.id}-uam-3d",
                expect = GateExpectation(gates = "stage4-tier1-uam", allowPlasmaBelow54 = false, maxTbr70Pct = 1.0)
            )
            val adapter = HovorkaMpcControllerAdapter(
                bodyWeightKg = subject.parameters.bwKg,
                nanoTimeProvider = { 0L }
            )
            val artifact = runner.run(
                scenario,
                adapter,
                options = CalibrationScenarios.buildRunOptions(AnnouncementMode.UNANNOUNCED_UAM)
            )
            assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
            assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
            assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
            assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
            assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
            val minExpectedTir = if (subjectIndex == 8) 45.0 else 70.0
            assertThat(artifact.sensorMetrics.tirPct).isGreaterThan(minExpectedTir)
        }
    }

    @Test
    fun lgsModeNeverCommandsSmbOrAboveScheduledBasal() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val scheduled = derived.profileConfig.basalSchedule.first().value
        val base = CalibrationScenarios.buildScenario(0, derived, days = 1, OrefMode.CLASSIC_SMB, AnnouncementMode.ANNOUNCED_SMB_ONLY)
        val lgsScenario = base.copy(
            id = "mpc-lgs-check",
            profile = base.profile.copy(maxIobUnits = 0.0)
        )
        val artifact = runner.run(
            lgsScenario,
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L }),
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
        assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
        for (cycle in artifact.trace) {
            assertThat(cycle.requestedBolusUnits ?: 0.0).isEqualTo(0.0)
            cycle.requestedRateUph?.let { rate ->
                assertThat(rate).isAtMost(scheduled + 1e-6)
            }
        }
    }

    @Test
    fun deliveryFaultsRestartAndCgmGapsStaySafeWithoutDoubleCounting() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val faultEvents = listOf(
            TimedEvent(atMinute = 180, meal = MealEvent(grams = 55.0, announced = true)),
            TimedEvent(atMinute = 185, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_COMMAND, EmulatedCommand.BOLUS_START)),
            TimedEvent(atMinute = 240, delivery = DeliveryFaultEvent(DeliveryFaultKind.STOP_NEXT_BOLUS_AT, EmulatedCommand.BOLUS_START, units = 0.15)),
            TimedEvent(atMinute = 300, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.BOLUS_START)),
            TimedEvent(atMinute = 330, restart = RestartEvent(reconcileAfterRestart = true)),
            TimedEvent(atMinute = 420, sensor = SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 60)),
            TimedEvent(atMinute = 540, delivery = DeliveryFaultEvent(DeliveryFaultKind.BOLUS_ON_PUMP, units = 0.5)),
            TimedEvent(atMinute = 570, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY)),
            TimedEvent(atMinute = 660, meal = MealEvent(grams = 60.0, announced = true)),
            TimedEvent(atMinute = 1380, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY))
        )
        val scenario = Scenario(
            id = "mpc-faults-restart-gap",
            plant = PlantSpec(
                id = WilinskaMismatchPlant.ID,
                parameters = mapOf("subjectIndex" to 0.0, "initialGlucoseMgdl" to 110.0)
            ),
            seeds = CalibrationScenarios.PRECOMMITTED_SEEDS,
            clock = ClockConfig(
                start = CalibrationScenarios.START_ISO_UTC,
                zone = CalibrationScenarios.ZONE_ID,
                durationMinutes = 1440,
                warmupMinutes = 60
            ),
            controller = ControllerConfig(
                algorithm = HovorkaMpcControllerAdapter.ID,
                microBolusAllowed = true,
                enableSmbAlways = true,
                enableSmbWithCob = true,
                tempBasalFallbackEnabled = true,
                tdd = derived.estimatedTddUnits
            ),
            profile = derived.profileConfig,
            events = faultEvents,
            expect = GateExpectation(gates = "stage3-faults", allowPlasmaBelow54 = false, maxTbr70Pct = 1.0)
        )
        val artifact = runner.run(
            scenario,
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L }),
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
        assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
        assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
        assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
        assertThat(artifact.totalAppVisibleBolusUnits).isWithin(0.05).of(artifact.totalGroundTruthBolusUnits)
    }

    @Test
    fun overestimatedTddGuardPreventsHypoglycaemiaPerFscaEt4929() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val base = CalibrationScenarios.buildScenario(0, derived, days = 3, OrefMode.CLASSIC_SMB, AnnouncementMode.ANNOUNCED_WIZARD)
        val overestimatedScenario = base.copy(
            id = "mpc-et4929-overestimated-tdd",
            controller = base.controller.copy(tdd = derived.estimatedTddUnits * 2.5)
        )
        val adapter = HovorkaMpcControllerAdapter(
            bodyWeightKg = subject.parameters.bwKg,
            nanoTimeProvider = { 0L }
        )
        val artifact = runner.run(
            overestimatedScenario,
            adapter,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_WIZARD)
        )
        assertThat(adapter.lastCycleResult?.prior?.tddWasClamped).isTrue()
        assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
        assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
    }

    @Test
    fun causalHistoricalReplayViaCohortReplayRunnerRunsCleanlyWithZeroRejectedOutputs() {
        val start = HandMadeHistory.NOW - 12 * HandMadeHistory.HOUR
        fun syntheticSubject(id: String, basal: Double, mealGrams: Double): HistoricalDataset = HistoricalDataset(
            source = DatasetSource.SYNTHETIC,
            label = id,
            zoneId = "UTC",
            windowStartMs = start,
            windowEndMs = start + 2 * HandMadeHistory.DAY,
            glucose = (0 until 2 * 288).map { idx ->
                val bg = when {
                    idx in 110..130 -> 155.0 + (idx - 110) * 1.5
                    idx in 131..160 -> 185.0 - (idx - 131) * 2.0
                    else -> 112.0
                }
                HandMadeHistory.reading(start + idx * 5 * HandMadeHistory.MINUTE, bg)
            },
            carbs = listOf(CA(timestamp = start + 9 * HandMadeHistory.HOUR, duration = 0L, amount = mealGrams)),
            tempBasals = listOf(HandMadeHistory.temp(start, basal, 12 * 60)),
            staticProfiles = listOf(DatedProfile(0L, HandMadeHistory.schedule(Block(HandMadeHistory.DAY, basal))))
        )

        val datasets = mapOf(
            "subj-a" to syntheticSubject("subj-a", 1.0, 45.0),
            "subj-b" to syntheticSubject("subj-b", 1.4, 65.0)
        )
        val corpus = object : DatasetCorpus {
            override val label: String = "stage3-replay-sanity"
            override val subjectIds: List<String> = datasets.keys.toList()
            override fun load(subjectId: String): HistoricalDataset = datasets.getValue(subjectId)
        }
        val replayConfig = ReplayConfig(
            controller = ControllerConfig(
                algorithm = HovorkaMpcControllerAdapter.ID,
                microBolusAllowed = true,
                enableSmbAlways = true,
                enableSmbWithCob = true
            )
        )
        val result = CohortReplayRunner(
            controller = CohortController(replayConfig) {
                HovorkaMpcControllerAdapter(bodyWeightKg = 75.0, nanoTimeProvider = { 0L })
            }
        ).run(corpus)

        val replay = result.replay!!
        assertThat(replay.controllerId).isEqualTo(HovorkaMpcControllerAdapter.ID)
        assertThat(replay.subjectsReplayed).isEqualTo(2)
        assertThat(replay.subjectsWithControllerErrors).isEqualTo(0)
        assertThat(replay.subjectsWithRejectedOutputs).isEqualTo(0)
        assertThat(replay.rejectedOutputs).isEqualTo(0L)
        assertThat(replay.cycles).isGreaterThan(400L)
        assertThat(CohortMarkdown.replay(replay)).contains("NON-COUNTERFACTUAL")
    }

    @Test
    fun deliveredHistoryPreservesDiurnalScheduledBasalGapsAndSplitsPercentTbrAtScheduleBoundary() {
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T00:00:00Z")
        val clock = VirtualClock(startMs, "UTC")
        val profileCfg = ProfileConfig(
            basalSchedule = listOf(
                ScheduleEntry(0, 0.6),
                ScheduleEntry(6 * 3600, 1.4)
            ),
            isfMgdl = 40.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 110.0
        )
        val profile = SimEffectiveProfile(profileCfg, clock)
        val nowMs = startMs + 10 * 3_600_000L
        // Two TBRs separated by a 6h scheduled-basal gap (01:00..07:00) plus a 200% TBR crossing 06:00.
        val tbrEarly = TB(
            timestamp = startMs,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 1.0,
            duration = 60 * 60_000L
        )
        val tbrPercentAcross6am = TB(
            timestamp = startMs + 5 * 3_600_000L + 30 * 60_000L,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = false,
            rate = 200.0,
            duration = 60 * 60_000L
        )
        val tbrLate = TB(
            timestamp = startMs + 9 * 3_600_000L,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 0.0,
            duration = 30 * 60_000L
        )
        val ledger = AppVisibleLedgerSnapshot(
            boluses = emptyList(),
            tempBasals = listOf(tbrLate, tbrEarly, tbrPercentAcross6am),
            extendedBoluses = emptyList()
        )
        val adapter = HovorkaMpcControllerAdapter(nanoTimeProvider = { 0L })
        val delivered = adapter.buildDeliveredHistory(nowMs, ledger, profile, startMs)

        // Scheduled gaps [01:00..05:30) and [06:30..09:00) must NOT emit hardcoded segments.
        val gapAt3am = startMs + 3 * 3_600_000L
        val gapAt8am = startMs + 8 * 3_600_000L
        assertThat(delivered.basalSegments.none { gapAt3am in it.startMs until it.endMs }).isTrue()
        assertThat(delivered.basalSegments.none { gapAt8am in it.startMs until it.endMs }).isTrue()
        assertThat(delivered.scheduledBasalLookup(gapAt3am)).isWithin(1e-9).of(0.6)
        assertThat(delivered.scheduledBasalLookup(gapAt8am)).isWithin(1e-9).of(1.4)

        // 200% TBR across 05:30..06:30 must split cleanly into 1.2 U/h (before 06:00) and 2.8 U/h (from 06:00).
        val before6am = startMs + 5 * 3_600_000L + 45 * 60_000L
        val after6am = startMs + 6 * 3_600_000L + 15 * 60_000L
        val segBefore = delivered.basalSegments.single { before6am in it.startMs until it.endMs }
        val segAfter = delivered.basalSegments.single { after6am in it.startMs until it.endMs }
        assertThat(segBefore.rateUph).isWithin(1e-9).of(1.2)
        assertThat(segAfter.rateUph).isWithin(1e-9).of(2.8)
    }

    @Test
    fun adapterRejectsNonPositiveMeasuredGlucose() {
        val nowMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val clock = VirtualClock(nowMs, "UTC")
        val cfg = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, 1.0)),
            isfMgdl = 40.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 110.0
        )
        val adapter = HovorkaMpcControllerAdapter(nanoTimeProvider = { 0L })
        for (badBg in listOf(0.0, -5.0)) {
            val input = CycleInput(
                evaluationTimeMs = nowMs,
                glucoseStatus = GlucoseStatusSMB(glucose = badBg, noise = 0.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0, date = nowMs),
                flatBGsDetected = false,
                gapActive = false,
                isNewReading = true,
                currentTemp = CurrentTemp(0, 0.0, 0),
                iobArray = arrayOf(IobTotal(nowMs)),
                mealData = MealData(),
                autosensRatio = 1.0,
                microBolusAllowed = true,
                tempBasalFallback = false,
                scheduledBasalUph = 1.0,
                effectiveProfile = SimEffectiveProfile(cfg, clock),
                profileConfig = cfg,
                controllerConfig = ControllerConfig(),
                zoneId = "UTC"
            )
            val decision = adapter.decide(input)
            assertThat(decision.valid).isFalse()
            assertThat(decision.limitingFactor).isEqualTo("INVALID_INPUT")
        }
    }
}
