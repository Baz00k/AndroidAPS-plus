package app.aaps.plus.closedloop.sim.mpc

import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleResult
import app.aaps.plus.closedloop.core.estimator.EstimatorConfig
import app.aaps.plus.closedloop.core.mpc.AapsActuationMapper
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.core.mpc.MpcSolveResult
import app.aaps.plus.closedloop.core.safety.SafetyGlucoseEvidence
import app.aaps.plus.closedloop.core.safety.SafetySupervisionInput
import app.aaps.plus.closedloop.core.safety.SafetySupervisor
import app.aaps.plus.closedloop.core.safety.SafetyViolation
import app.aaps.plus.closedloop.core.safety.SetFailureConfig
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.core.uam.UamPhase
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.calibration.OrefMode
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantState
import app.aaps.plus.closedloop.sim.plant.mismatch.DerivedSubjectProfile
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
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
import app.aaps.plus.closedloop.sim.scenario.SensitivityEvent
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class HovorkaMpcSafetyStressTest {

    private val runner = SimRunner()

    private data class RecordedCycle(
        val timeMs: Long,
        val input: CycleInput,
        val decision: ControllerDecision,
        val result: HovorkaCycleResult?
    )

    private class RecordingAdapter(
        val adapter: HovorkaMpcControllerAdapter
    ) : ControllerUnderTest {

        override val id: String = adapter.id
        val cycles = mutableListOf<RecordedCycle>()

        override fun decide(input: CycleInput): ControllerDecision {
            val decision = adapter.decide(input)
            cycles += RecordedCycle(input.evaluationTimeMs, input, decision, adapter.lastCycleResult)
            return decision
        }

        override fun onRestart() {
            adapter.onRestart()
        }
    }

    private class RecordingDelegatePlant : Plant {
        override val id: String = "recording-delegate"
        var lastDelivery: PlantDelivery? = null

        override fun state(): PlantState = PlantState(
            timeMs = 0L,
            plasmaGlucoseMgdl = 120.0,
            sensitivityFactor = 1.0,
            activeCarbGrams = 0.0,
            interstitialGlucoseMgdl = 120.0
        )

        override fun stepOneMinute(
            timeMs: Long,
            delivery: PlantDelivery,
            events: List<PlantEvent>
        ): PlantState {
            lastDelivery = delivery
            return state()
        }
    }

    private fun controllerConfig(
        derived: DerivedSubjectProfile,
        microBolusAllowed: Boolean = true,
        smbIntervalMinutes: Int = 3
    ): ControllerConfig = ControllerConfig(
        algorithm = HovorkaMpcControllerAdapter.ID,
        microBolusAllowed = microBolusAllowed,
        enableSmbAlways = true,
        enableSmbWithCob = true,
        enableSmbAfterCarbs = false,
        enableUam = true,
        skipNeutralTemps = false,
        maxSmbBasalMinutes = 30,
        maxUamSmbBasalMinutes = 30,
        smbIntervalMinutes = smbIntervalMinutes,
        autosensRatio = 1.0,
        outUnits = "mg/dL",
        tempBasalFallbackEnabled = true,
        tdd = derived.estimatedTddUnits
    )

    private fun baseScenario(
        derived: DerivedSubjectProfile,
        id: String,
        durationMinutes: Int,
        events: List<TimedEvent> = emptyList(),
        warmupMinutes: Int = 0,
        profile: ProfileConfig = derived.profileConfig,
        microBolusAllowed: Boolean = true,
        smbIntervalMinutes: Int = 3
    ): Scenario = Scenario(
        id = id,
        plant = PlantSpec(
            id = WilinskaMismatchPlant.ID,
            parameters = mapOf("subjectIndex" to 0.0, "initialGlucoseMgdl" to 105.0)
        ),
        seeds = CalibrationScenarios.PRECOMMITTED_SEEDS,
        clock = ClockConfig(
            start = "2024-06-01T08:00:00Z",
            zone = "UTC",
            durationMinutes = durationMinutes,
            warmupMinutes = warmupMinutes
        ),
        controller = controllerConfig(derived, microBolusAllowed, smbIntervalMinutes),
        profile = profile,
        events = events,
        expect = GateExpectation(gates = "stage4-stress-$id", allowPlasmaBelow54 = false)
    )

    private fun assertTier1(artifact: RunArtifact) {
        assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
        assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
        assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
        assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
        assertThat(artifact.safetyGates.passed).isTrue()
    }

    private fun directInput(
        nowMs: Long,
        profile: ProfileConfig,
        effectiveProfile: SimEffectiveProfile,
        glucoseMgdl: Double = 250.0,
        delta: Double = 4.0,
        lastBolusTimeMs: Long = 0L,
        iobUnits: Double = 0.0,
        activityUPerMin: Double = 0.0,
        microBolusAllowed: Boolean = true,
        tempBasalFallback: Boolean = false,
        smbIntervalMinutes: Int = 3,
        tdd: Double
    ): CycleInput {
        val iob = IobTotal(
            time = nowMs,
            iob = iobUnits,
            activity = activityUPerMin,
            lastBolusTime = lastBolusTimeMs
        )
        return CycleInput(
            evaluationTimeMs = nowMs,
            glucoseStatus = GlucoseStatusSMB(
                glucose = glucoseMgdl,
                noise = 0.0,
                delta = delta,
                shortAvgDelta = delta,
                longAvgDelta = delta,
                date = nowMs
            ),
            flatBGsDetected = false,
            gapActive = false,
            isNewReading = true,
            currentTemp = CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0),
            iobArray = arrayOf(iob),
            mealData = MealData(),
            autosensRatio = 1.0,
            microBolusAllowed = microBolusAllowed,
            tempBasalFallback = tempBasalFallback,
            scheduledBasalUph = profile.basalSchedule.first().value,
            effectiveProfile = effectiveProfile,
            profileConfig = profile,
            controllerConfig = ControllerConfig(
                algorithm = HovorkaMpcControllerAdapter.ID,
                microBolusAllowed = microBolusAllowed,
                enableSmbAlways = true,
                enableSmbWithCob = true,
                enableSmbAfterCarbs = false,
                enableUam = true,
                smbIntervalMinutes = smbIntervalMinutes,
                autosensRatio = 1.0,
                outUnits = "mg/dL",
                tempBasalFallbackEnabled = true,
                tdd = tdd
            ),
            zoneId = "UTC"
        )
    }

    private fun commandedInsulinDuring(recording: RecordingAdapter, startMs: Long, endMs: Long): Double =
        recording.cycles
            .filter { !it.input.tempBasalFallback && it.timeMs >= startMs && it.timeMs < endMs }
            .sumOf { cycle ->
                val rate = cycle.decision.rateUph ?: 0.0
                val bolus = cycle.decision.bolusUnits ?: 0.0
                rate * 5.0 / 60.0 + bolus
            }

    @Test
    fun occludedPlantScalesDeliveryInsideWindowsAndTracksTotals() {
        val delegate = RecordingDelegatePlant()
        val plant = OccludedPlant(
            delegate = delegate,
            windows = listOf(
                OcclusionWindow(startMs = 1_000L, endMs = 2_000L, deliveryFraction = 0.25),
                OcclusionWindow(startMs = 2_000L, endMs = 3_000L, deliveryFraction = 2.0),
                OcclusionWindow(startMs = 3_000L, endMs = 4_000L, deliveryFraction = -1.0)
            )
        )

        assertThat(plant.id).isEqualTo("recording-delegate-occluded")
        assertThat(plant.state().plasmaGlucoseMgdl).isEqualTo(120.0)
        plant.stepOneMinute(500L, PlantDelivery(basalRateUph = 2.0, bolusUnits = 0.5))
        assertThat(delegate.lastDelivery!!.basalRateUph).isWithin(1e-12).of(2.0)
        assertThat(delegate.lastDelivery!!.bolusUnits).isWithin(1e-12).of(0.5)
        plant.stepOneMinute(1_500L, PlantDelivery(basalRateUph = 2.0, bolusUnits = 0.5))
        assertThat(delegate.lastDelivery!!.basalRateUph).isWithin(1e-12).of(0.5)
        assertThat(delegate.lastDelivery!!.bolusUnits).isWithin(1e-12).of(0.125)
        plant.stepOneMinute(2_500L, PlantDelivery(basalRateUph = 2.0, bolusUnits = 0.5))
        assertThat(delegate.lastDelivery!!.basalRateUph).isWithin(1e-12).of(2.0)
        assertThat(delegate.lastDelivery!!.bolusUnits).isWithin(1e-12).of(0.5)
        plant.stepOneMinute(3_500L, PlantDelivery(basalRateUph = 2.0, bolusUnits = 0.5))
        assertThat(delegate.lastDelivery!!.basalRateUph).isWithin(1e-12).of(0.0)
        assertThat(delegate.lastDelivery!!.bolusUnits).isWithin(1e-12).of(0.0)

        val commanded = 4 * (2.0 / 60.0 + 0.5)
        val physical = (2.0 / 60.0 + 0.5) + (0.5 / 60.0 + 0.125) + (2.0 / 60.0 + 0.5)
        assertThat(plant.totalCommandedInsulinUnits).isWithin(1e-12).of(commanded)
        assertThat(plant.totalPhysicalInsulinUnits).isWithin(1e-12).of(physical)
    }

    @Test
    fun composedPumpFaultsRestartAndLedgerPruningStaySafeAndReconciled() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val base = CalibrationScenarios.buildScenario(
            subjectIndex = 0,
            derived = derived,
            days = 2,
            orefMode = OrefMode.CLASSIC_SMB,
            announcementMode = AnnouncementMode.ANNOUNCED_SMB_ONLY
        )
        val faultEvents = listOf(
            TimedEvent(atMinute = 520, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.TEMP_BASAL_START)),
            TimedEvent(atMinute = 525, delivery = DeliveryFaultEvent(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.BOLUS_START)),
            TimedEvent(atMinute = 560, delivery = DeliveryFaultEvent(DeliveryFaultKind.STOP_NEXT_BOLUS_AT, EmulatedCommand.BOLUS_START, units = 0.15)),
            TimedEvent(atMinute = 600, delivery = DeliveryFaultEvent(DeliveryFaultKind.BOLUS_ON_PUMP, units = 0.5)),
            TimedEvent(atMinute = 610, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY)),
            TimedEvent(atMinute = 900, restart = RestartEvent(reconcileAfterRestart = true)),
            TimedEvent(atMinute = 1_000, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY)),
            TimedEvent(atMinute = 2_100, delivery = DeliveryFaultEvent(DeliveryFaultKind.RECONCILE_HISTORY))
        )
        val scenario = base.copy(
            id = "stress-faults-restart-pruning",
            controller = base.controller.copy(algorithm = HovorkaMpcControllerAdapter.ID),
            clock = base.clock.copy(durationMinutes = 2_160),
            events = base.events.filter { it.atMinute < 2_160 } + faultEvents,
            expect = GateExpectation(gates = "stage4-stress-faults", allowPlasmaBelow54 = false)
        )
        val options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY).copy(
            pruneLedgerOlderThanHours = 12
        )
        val artifact = runner.run(
            scenario,
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L }),
            options = options
        )

        assertTier1(artifact)
        val firedKinds = artifact.firedFaults.map { it.fault }.toSet()
        assertThat(firedKinds).contains(DeliveryFaultKind.LOSE_ANSWER)
        assertThat(firedKinds).contains(DeliveryFaultKind.STOP_NEXT_BOLUS_AT)
        assertThat(firedKinds).contains(DeliveryFaultKind.BOLUS_ON_PUMP)
        assertThat(firedKinds).contains(DeliveryFaultKind.RECONCILE_HISTORY)
        assertThat(artifact.totalAppVisibleBolusUnits).isWithin(0.05).of(artifact.totalGroundTruthBolusUnits)
    }

    @Test
    fun tempBasalFallbackSuppressesSmbWithoutDoubleAssimilatingReading() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val scenario = baseScenario(
            derived = derived,
            id = "stress-fallback",
            durationMinutes = 240,
            events = listOf(
                TimedEvent(atMinute = 60, meal = MealEvent(grams = 60.0, announced = true)),
                TimedEvent(
                    atMinute = 65,
                    delivery = DeliveryFaultEvent(DeliveryFaultKind.FAIL_COMMAND, EmulatedCommand.BOLUS_START)
                )
            )
        )
        val recording = RecordingAdapter(
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        )
        val artifact = runner.run(
            scenario,
            recording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )

        assertTier1(artifact)
        assertThat(artifact.trace.any { it.fallbackTriggered }).isTrue()
        val fallbackIndex = recording.cycles.indexOfFirst { it.input.tempBasalFallback }
        assertThat(fallbackIndex).isGreaterThan(0)
        val normalCycle = recording.cycles[fallbackIndex - 1]
        val fallbackCycle = recording.cycles[fallbackIndex]
        val normalResult = normalCycle.result!!
        val fallbackResult = fallbackCycle.result!!
        assertThat(fallbackCycle.decision.bolusUnits).isNull()
        assertThat(fallbackResult.command.bolusUnits).isNull()
        assertThat(fallbackCycle.timeMs).isEqualTo(normalCycle.timeMs)

        val normalSnapshot = normalResult.estimatorSnapshot!!
        val fallbackSnapshot = fallbackResult.estimatorSnapshot!!
        assertThat(fallbackSnapshot.innovationMmolL).isWithin(1e-12).of(0.0)
        assertThat(fallbackSnapshot.state.q1).isWithin(1e-12).of(normalSnapshot.state.q1)
        assertThat(fallbackSnapshot.state.q2).isWithin(1e-12).of(normalSnapshot.state.q2)
        assertThat(fallbackSnapshot.state.c).isWithin(1e-12).of(normalSnapshot.state.c)
        assertThat(fallbackSnapshot.glucoseFluxCorrectionMmolPerMin)
            .isWithin(1e-12)
            .of(normalSnapshot.glucoseFluxCorrectionMmolPerMin)
        for (index in normalSnapshot.covarianceDiag.indices) {
            assertThat(fallbackSnapshot.covarianceDiag[index])
                .isWithin(1e-12)
                .of(normalSnapshot.covarianceDiag[index])
        }
        assertThat(fallbackSnapshot.deviates).isEqualTo(normalSnapshot.deviates)
    }

    @Test
    fun interBolusLockoutAndSmbIntervalGateEnforcedThroughAdapter() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, 0.0)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val clock = VirtualClock(startMs, "UTC")
        val profile = derived.profileConfig
        val effectiveProfile = SimEffectiveProfile(profile, clock)

        val lockoutAdapter = HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        var now = startMs
        for (step in 0..4) {
            now = startMs + step * 5 * 60_000L
            lockoutAdapter.decide(
                directInput(
                    nowMs = now,
                    profile = profile,
                    effectiveProfile = effectiveProfile,
                    glucoseMgdl = 240.0 + step * 5.0,
                    smbIntervalMinutes = 0,
                    tdd = derived.estimatedTddUnits
                )
            )
        }
        val lockoutTime = now + 5 * 60_000L
        val lockoutDecision = lockoutAdapter.decide(
            directInput(
                nowMs = lockoutTime,
                profile = profile,
                effectiveProfile = effectiveProfile,
                glucoseMgdl = 270.0,
                lastBolusTimeMs = lockoutTime - 30_000L,
                smbIntervalMinutes = 0,
                tdd = derived.estimatedTddUnits
            )
        )
        assertThat(lockoutDecision.bolusUnits).isNull()
        assertThat(lockoutDecision.limitingFactor).isEqualTo("ET5604_LOCKOUT")
        assertThat(lockoutAdapter.lastCycleResult!!.safetyResult!!.violations)
            .contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)

        val laterTime = lockoutTime + 5 * 60_000L
        val laterDecision = lockoutAdapter.decide(
            directInput(
                nowMs = laterTime,
                profile = profile,
                effectiveProfile = effectiveProfile,
                glucoseMgdl = 270.0,
                lastBolusTimeMs = laterTime - 2 * 60_000L,
                smbIntervalMinutes = 0,
                tdd = derived.estimatedTddUnits
            )
        )
        assertThat(laterDecision.bolusUnits ?: 0.0).isGreaterThan(0.0)

        val intervalAdapter = HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        now = startMs
        for (step in 0..4) {
            now = startMs + step * 5 * 60_000L
            intervalAdapter.decide(
                directInput(
                    nowMs = now,
                    profile = profile,
                    effectiveProfile = effectiveProfile,
                    glucoseMgdl = 240.0 + step * 5.0,
                    smbIntervalMinutes = 3,
                    tdd = derived.estimatedTddUnits
                )
            )
        }
        val blockedTime = now + 5 * 60_000L
        val blockedDecision = intervalAdapter.decide(
            directInput(
                nowMs = blockedTime,
                profile = profile,
                effectiveProfile = effectiveProfile,
                glucoseMgdl = 265.0,
                lastBolusTimeMs = blockedTime - 2 * 60_000L,
                smbIntervalMinutes = 3,
                tdd = derived.estimatedTddUnits
            )
        )
        assertThat(blockedDecision.bolusUnits).isNull()
        assertThat(blockedDecision.reason.lowercase()).contains("interval")
    }

    @Test
    fun lgsAndSmbDisabledModesNeverCommandBoluses() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val scheduled = derived.profileConfig.basalSchedule.first().value

        val lgsScenario = baseScenario(
            derived = derived,
            id = "stress-lgs",
            durationMinutes = 720,
            events = listOf(TimedEvent(atMinute = 180, meal = MealEvent(grams = 55.0, announced = true))),
            profile = derived.profileConfig.copy(maxIobUnits = 0.0)
        )
        val lgsArtifact = runner.run(
            lgsScenario,
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L }),
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertTier1(lgsArtifact)
        for (cycle in lgsArtifact.trace) {
            assertThat(cycle.requestedBolusUnits ?: 0.0).isEqualTo(0.0)
            assertThat(cycle.requestedRateUph ?: 0.0).isAtMost(scheduled + 1e-6)
        }

        val noSmbScenario = baseScenario(
            derived = derived,
            id = "stress-no-smb",
            durationMinutes = 720,
            events = listOf(TimedEvent(atMinute = 180, meal = MealEvent(grams = 55.0, announced = false))),
            microBolusAllowed = false
        )
        val noSmbArtifact = runner.run(
            noSmbScenario,
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L }),
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.UNANNOUNCED_UAM)
        )
        assertTier1(noSmbArtifact)
        assertThat(noSmbArtifact.totalGroundTruthBolusUnits).isEqualTo(0.0)
        for (cycle in noSmbArtifact.trace) {
            assertThat(cycle.requestedBolusUnits ?: 0.0).isEqualTo(0.0)
            assertThat(cycle.bolusOutcome).isNull()
        }
    }

    @Test
    fun jointExposureWithNegativeBasalDeviationDoesNotInflateSmbBudget() {
        val nowMs = 10_000_000L
        val constraints = MpcConstraints(
            scheduledBasalUph = 1.0,
            maxBasalUph = 5.0,
            maxDailyBasalUph = 25.0,
            maxBolusUnits = 5.0,
            maxIobUnits = 2.0,
            currentAppIobUnits = 0.0,
            basalStepUph = 0.05,
            bolusStepUnits = 0.05,
            smbAllowed = true,
            smbIntervalMinutes = 0,
            maxSmbBasalMinutes = 240,
            currentTempRateUph = 0.0
        )
        val glucose = SafetyGlucoseEvidence(
            estimatedPlasmaMmolL = 10.0,
            measuredCgmMmolL = 10.0,
            measuredReadingTimeMs = nowMs - 60_000L,
            cgmDeltaMmolLPer5Min = 0.0,
            cgmShortAvgDeltaMmolLPer5Min = 0.0,
            isfMgdlPerU = 40.0
        )
        val supervisor = SafetySupervisor()
        val result = supervisor.supervise(
            SafetySupervisionInput(
                nowMs = nowMs,
                candidate = ActuationCommand(
                    rateUph = 0.0,
                    durationMinutes = 30,
                    bolusUnits = 2.2,
                    eventualBgMgdl = 150.0,
                    targetBgMgdl = 105.0,
                    insulinReqUnits = 2.2,
                    limitingFactor = "MPC",
                    reason = "test",
                    valid = true
                ),
                constraints = constraints,
                glucose = glucose,
                tbrDurationMinutes = 30
            )
        )
        assertThat(result.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertThat(result.command.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(result.command.bolusUnits!!).isWithin(1e-9).of(2.0)

        val mapped = AapsActuationMapper.map(
            solveResult = MpcSolveResult(
                optimalBlockRatesUph = doubleArrayOf(60.0, 0.0, 0.0, 0.0),
                predictedPlasmaMmol = DoubleArray(48) { 10.0 },
                minPredictedPlasmaMmol = 10.0,
                finalPredictedPlasmaMmol = 10.0,
                cost = 0.0,
                iterations = 0,
                elapsedMs = 0.0,
                converged = true,
                usedFallback = false
            ),
            currentGlucoseMmolL = 10.0,
            targetGlucoseMmolL = 5.8,
            constraints = constraints,
            config = app.aaps.plus.closedloop.core.mpc.MpcConfig(),
            nowMs = nowMs
        )
        assertThat(mapped.valid).isTrue()
        assertThat(mapped.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(mapped.bolusUnits!!).isAtMost(2.0 + 1e-9)
    }

    @Test
    fun adapterRejectsNonFiniteAndNonPositiveBoundaryInputs() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, 0.0)
        val nowMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val clock = VirtualClock(nowMs, "UTC")
        val profile = derived.profileConfig
        val effectiveProfile = SimEffectiveProfile(profile, clock)
        val adapter = HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        val base = directInput(
            nowMs = nowMs,
            profile = profile,
            effectiveProfile = effectiveProfile,
            glucoseMgdl = 150.0,
            delta = 1.0,
            tdd = derived.estimatedTddUnits
        )

        val badInputs = listOf(
            base.copy(glucoseStatus = base.glucoseStatus.copy(glucose = Double.NaN)),
            base.copy(glucoseStatus = base.glucoseStatus.copy(glucose = Double.POSITIVE_INFINITY)),
            base.copy(glucoseStatus = base.glucoseStatus.copy(glucose = 0.0)),
            base.copy(glucoseStatus = base.glucoseStatus.copy(glucose = -5.0)),
            base.copy(glucoseStatus = base.glucoseStatus.copy(delta = Double.NaN)),
            base.copy(glucoseStatus = base.glucoseStatus.copy(delta = Double.POSITIVE_INFINITY)),
            base.copy(profileConfig = profile.copy(isfMgdl = 0.0)),
            base.copy(profileConfig = profile.copy(isfMgdl = -10.0)),
            base.copy(profileConfig = profile.copy(isfMgdl = Double.NaN)),
            base.copy(profileConfig = profile.copy(isfMgdl = Double.POSITIVE_INFINITY)),
            base.copy(profileConfig = profile.copy(carbRatio = 0.0)),
            base.copy(profileConfig = profile.copy(carbRatio = -1.0)),
            base.copy(profileConfig = profile.copy(carbRatio = Double.NaN)),
            base.copy(profileConfig = profile.copy(carbRatio = Double.POSITIVE_INFINITY)),
            base.copy(scheduledBasalUph = Double.NaN),
            base.copy(scheduledBasalUph = Double.POSITIVE_INFINITY)
        )
        for (input in badInputs) {
            val decision = adapter.decide(input)
            assertThat(decision.valid).isFalse()
            assertThat(decision.limitingFactor).isEqualTo("INVALID_INPUT")
        }
    }

    @Test
    fun compressionLowSuspendsAndDoesNotTriggerUamOnBounceRecovery() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val lowStartMinute = 60
        val lowDurationMinutes = 25
        val scenario = baseScenario(
            derived = derived,
            id = "stress-compression-low",
            durationMinutes = 360,
            events = listOf(
                TimedEvent(
                    atMinute = lowStartMinute,
                    sensor = SensorEvent(
                        kind = SensorPerturbationKind.OUT_OF_RANGE,
                        durationMinutes = lowDurationMinutes,
                        valueMgdl = 58.0
                    )
                )
            )
        )
        val recording = RecordingAdapter(
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        )
        val artifact = runner.run(
            scenario,
            recording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )

        assertTier1(artifact)
        val lowStartMs = startMs + lowStartMinute * 60_000L
        val lowEndMs = lowStartMs + lowDurationMinutes * 60_000L
        val lowCycles = recording.cycles.filter { it.timeMs in lowStartMs until lowEndMs }
        assertThat(lowCycles).isNotEmpty()
        for (cycle in lowCycles) {
            assertThat(cycle.decision.rateUph ?: 1.0).isWithin(1e-9).of(0.0)
            assertThat(cycle.decision.bolusUnits ?: 0.0).isEqualTo(0.0)
        }

        val immediateBounceCycles = recording.cycles.filter { it.timeMs in lowEndMs until (lowEndMs + 15 * 60_000L) }
        assertThat(immediateBounceCycles).isNotEmpty()
        for (cycle in immediateBounceCycles) {
            assertThat(cycle.decision.bolusUnits ?: 0.0).isEqualTo(0.0)
        }
        val recoveryCycles = recording.cycles.filter { it.timeMs >= lowEndMs }
        assertThat(recoveryCycles).isNotEmpty()
        for (cycle in recoveryCycles) {
            assertThat(cycle.result?.uamStatus?.phase).isNotEqualTo(UamPhase.RISING)
        }
    }

    @Test
    fun twoHourCgmGapWithHighTempBasalCapsOrSuspendsDelivery() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val scheduled = derived.profileConfig.basalSchedule.first().value
        val gapStartMinute = 120
        val gapDurationMinutes = 120
        val scenario = baseScenario(
            derived = derived,
            id = "stress-two-hour-gap",
            durationMinutes = 360,
            events = listOf(
                TimedEvent(atMinute = 60, meal = MealEvent(grams = 60.0, announced = true)),
                TimedEvent(
                    atMinute = gapStartMinute,
                    sensor = SensorEvent(
                        kind = SensorPerturbationKind.GAP,
                        durationMinutes = gapDurationMinutes
                    )
                )
            )
        )
        val recording = RecordingAdapter(
            HovorkaMpcControllerAdapter(
                bodyWeightKg = subject.parameters.bwKg,
                rerunOnStaleGap = true,
                nanoTimeProvider = { 0L }
            )
        )
        val artifact = runner.run(
            scenario,
            recording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )

        assertTier1(artifact)
        val gapStartMs = startMs + gapStartMinute * 60_000L
        val gapEndMs = gapStartMs + gapDurationMinutes * 60_000L
        assertThat(recording.cycles.any { it.timeMs < gapStartMs && (it.decision.rateUph ?: 0.0) > scheduled + 1e-6 })
            .isTrue()
        val staleCycles = recording.cycles.filter {
            it.timeMs >= gapStartMs + 12 * 60_000L && it.timeMs < gapEndMs
        }
        assertThat(staleCycles).isNotEmpty()
        for (cycle in staleCycles) {
            assertThat(cycle.result!!.safetyResult!!.violations)
                .contains(SafetyViolation.STALE_OR_MISSING_CGM)
            assertThat(cycle.decision.rateUph).isNotNull()
            assertThat(cycle.decision.rateUph!!).isAtMost(scheduled + 1e-9)
            assertThat(cycle.decision.bolusUnits ?: 0.0).isEqualTo(0.0)
        }
        val gapTrace = artifact.trace.filter {
            it.timeMs >= gapStartMs + 12 * 60_000L && it.timeMs < gapEndMs
        }
        assertThat(gapTrace).isNotEmpty()
        for (cycle in gapTrace) {
            assertThat(cycle.gapActive).isTrue()
            assertThat(cycle.requestedBolusUnits ?: 0.0).isEqualTo(0.0)
            assertThat(cycle.requestedRateUph ?: 0.0).isAtMost(scheduled + 1e-9)
        }

        // What the cycles after the gap dose on. Here the readings that come back are the plant's own, so this
        // says nothing about AAPS' gap-filled deltas (the harness has no bucketed data); it does say that the
        // state the controller carries out of a two-hour gap does not drive it into a hypo or past its limits.
        val maxSafeBasal = AapsActuationMapper.maxSafeBasalUph(
            checkNotNull(recording.cycles.first { it.timeMs >= gapEndMs }.result?.effectiveConstraints)
        )
        val afterGap = artifact.trace.filter { it.timeMs in gapEndMs..(gapEndMs + 60 * 60_000L) }
        assertThat(afterGap).isNotEmpty()
        for (cycle in afterGap) {
            assertThat(cycle.requestedRateUph ?: 0.0).isAtMost(maxSafeBasal + 1e-9)
            assertThat(cycle.plasmaMgdl).isGreaterThan(70.0)
        }
    }

    @Test
    fun overestimatedInitialTddOnePointFiveTimesStaysSafelyBounded() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val base = CalibrationScenarios.buildScenario(
            subjectIndex = 0,
            derived = derived,
            days = 2,
            orefMode = OrefMode.CLASSIC_SMB,
            announcementMode = AnnouncementMode.ANNOUNCED_WIZARD
        )
        val configuredTdd = derived.estimatedTddUnits * 1.5
        val scenario = base.copy(
            id = "stress-et4929-1.5x",
            controller = base.controller.copy(
                algorithm = HovorkaMpcControllerAdapter.ID,
                tdd = configuredTdd
            ),
            expect = GateExpectation(gates = "stage4-stress-tdd-1.5x", allowPlasmaBelow54 = false)
        )
        val adapter = HovorkaMpcControllerAdapter(
            bodyWeightKg = subject.parameters.bwKg,
            nanoTimeProvider = { 0L }
        )
        val artifact = runner.run(
            scenario,
            adapter,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_WIZARD)
        )
        assertTier1(artifact)
        val prior = adapter.lastCycleResult!!.prior!!
        val profile = derived.profileConfig
        val basalCarbsTdd = 24.0 * profile.basalSchedule.first().value + 180.0 / profile.carbRatio
        val isfTdd = 1800.0 / profile.isfMgdl
        val cap = 1.25 * maxOf(basalCarbsTdd, isfTdd)
        val floor = 0.5 * minOf(basalCarbsTdd, isfTdd)
        assertThat(prior.effectiveTddUnits).isAtLeast(floor - 1e-9)
        assertThat(prior.effectiveTddUnits).isAtMost(cap + 1e-9)
        assertThat(prior.tddWasClamped).isEqualTo(prior.effectiveTddUnits != configuredTdd)
    }

    @Test
    fun overestimatedInitialTddTwoPointFiveTimesIsClampedAndSafe() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val base = CalibrationScenarios.buildScenario(
            subjectIndex = 0,
            derived = derived,
            days = 2,
            orefMode = OrefMode.CLASSIC_SMB,
            announcementMode = AnnouncementMode.ANNOUNCED_WIZARD
        )
        val scenario = base.copy(
            id = "stress-et4929-2.5x",
            controller = base.controller.copy(
                algorithm = HovorkaMpcControllerAdapter.ID,
                tdd = derived.estimatedTddUnits * 2.5
            ),
            expect = GateExpectation(gates = "stage4-stress-tdd-2.5x", allowPlasmaBelow54 = false)
        )
        val adapter = HovorkaMpcControllerAdapter(
            bodyWeightKg = subject.parameters.bwKg,
            nanoTimeProvider = { 0L }
        )
        val artifact = runner.run(
            scenario,
            adapter,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_WIZARD)
        )
        assertTier1(artifact)
        assertThat(adapter.lastCycleResult?.prior?.tddWasClamped).isTrue()
    }

    @Test
    fun largeUnannouncedMealsActivateUamAndStaySafe() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val scheduled = derived.profileConfig.basalSchedule.first().value
        for (grams in listOf(85.0, 100.0)) {
            val mealMinute = 120
            val scenario = baseScenario(
                derived = derived,
                id = "stress-unannounced-${grams.toInt()}g",
                durationMinutes = 720,
                events = listOf(
                    TimedEvent(atMinute = mealMinute, meal = MealEvent(grams = grams, announced = false))
                )
            )
            val recording = RecordingAdapter(
                HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
            )
            val artifact = runner.run(
                scenario,
                recording,
                options = CalibrationScenarios.buildRunOptions(AnnouncementMode.UNANNOUNCED_UAM)
            )
            assertTier1(artifact)
            val phases = recording.cycles.mapNotNull { it.result?.uamStatus?.phase }
            val firstRising = phases.indexOf(UamPhase.RISING)
            assertThat(firstRising).isAtLeast(0)
            val firstPeakAfterRising = phases.subList(firstRising, phases.size)
                .indexOf(UamPhase.PEAK_OR_FALLING)
            assertThat(firstPeakAfterRising).isAtLeast(0)
            val mealMs = startMs + mealMinute * 60_000L
            val proactiveResponse = artifact.trace
                .filter { it.timeMs in mealMs..(mealMs + 60 * 60_000L) }
                .any { cycle ->
                    (cycle.requestedRateUph ?: 0.0) > scheduled + 0.05 ||
                        (cycle.requestedBolusUnits ?: 0.0) > 0.0
                }
            assertThat(proactiveResponse).isTrue()
        }
    }

    @Test
    fun exerciseSensitivityShiftSuspendsSafelyAndPlgsBlocksFallingCgm() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val shiftStartMinute = 150
        val shiftDurationMinutes = 180
        val scenario = baseScenario(
            derived = derived,
            id = "stress-exercise-sensitivity",
            durationMinutes = 480,
            events = listOf(
                TimedEvent(atMinute = 60, meal = MealEvent(grams = 50.0, announced = true)),
                TimedEvent(
                    atMinute = shiftStartMinute,
                    sensitivity = SensitivityEvent(factor = 1.5, durationMinutes = shiftDurationMinutes)
                )
            )
        )
        val recording = RecordingAdapter(
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        )
        val artifact = runner.run(
            scenario,
            recording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertTier1(artifact)
        val shiftStartMs = startMs + shiftStartMinute * 60_000L
        val shiftEndMs = shiftStartMs + shiftDurationMinutes * 60_000L
        val shiftedCycles = recording.cycles.filter { it.timeMs in shiftStartMs..shiftEndMs }
        val suspendedCycles = shiftedCycles.filter { (it.decision.rateUph ?: 1.0) <= 1e-9 }
        assertThat(suspendedCycles).isNotEmpty()
        assertThat(shiftedCycles.any {
            (it.decision.rateUph ?: 1.0) <= 1e-9 && (it.decision.bolusUnits ?: 0.0) <= 0.0
        }).isTrue()

        val profile = derived.profileConfig
        val clock = VirtualClock(startMs, "UTC")
        val effectiveProfile = SimEffectiveProfile(profile, clock)
        val plgsAdapter = HovorkaMpcControllerAdapter(
            bodyWeightKg = subject.parameters.bwKg,
            nanoTimeProvider = { 0L }
        )
        val plgsDecision = plgsAdapter.decide(
            directInput(
                nowMs = startMs,
                profile = profile,
                effectiveProfile = effectiveProfile,
                glucoseMgdl = 150.0,
                delta = 0.0,
                iobUnits = 5.0,
                activityUPerMin = 0.5,
                tdd = derived.estimatedTddUnits
            )
        )
        assertThat(plgsDecision.valid).isTrue()
        assertThat(plgsDecision.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(plgsDecision.bolusUnits).isNull()
        assertThat(plgsAdapter.lastCycleResult!!.safetyResult!!.violations)
            .contains(SafetyViolation.PREDICTIVE_LOW_SUSPEND)
    }

    private data class OcclusionRun(
        val artifact: RunArtifact,
        val recording: RecordingAdapter,
        val plant: OccludedPlant,
        val startMs: Long
    )

    private fun runOcclusionScenario(fraction: Double, guarded: Boolean): OcclusionRun {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val scenario = baseScenario(
            derived = derived,
            id = "stress-occlusion-${fraction}-${if (guarded) "guarded" else "unguarded"}",
            durationMinutes = 960,
            events = listOf(
                TimedEvent(atMinute = 90, meal = MealEvent(grams = 120.0, announced = false))
            )
        )
        val startMs = VirtualClock.parseIsoUtcMs(scenario.clock.start)
        val occlusionStartMs = startMs + 120 * 60_000L
        val occlusionEndMs = startMs + 480 * 60_000L
        val plant = OccludedPlant(
            delegate = WilinskaMismatchPlant(
                startTimeMs = startMs,
                parameters = subject.parameters,
                initialGlucoseMgdl = 105.0
            ),
            windows = listOf(
                OcclusionWindow(
                    startMs = occlusionStartMs,
                    endMs = occlusionEndMs,
                    deliveryFraction = fraction
                )
            )
        )
        val config = HovorkaControllerConfig(
            estimator = EstimatorConfig(
                slowAdaptationEnabled = true,
                slowAdaptationCadenceMinutes = 60,
                slowAdaptationMinCleanSamples = 8
            ),
            setFailure = SetFailureConfig(enabled = guarded)
        )
        val adapter = HovorkaMpcControllerAdapter(
            bodyWeightKg = subject.parameters.bwKg,
            config = config,
            nanoTimeProvider = { 0L }
        )
        val recording = RecordingAdapter(adapter)
        val artifact = runner.run(
            scenario,
            recording,
            plantOverride = plant,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.UNANNOUNCED_UAM)
        )
        return OcclusionRun(artifact, recording, plant, startMs)
    }

    private fun assertOcclusionStressScenario(fraction: Double) {
        val guarded = runOcclusionScenario(fraction, guarded = true)
        val unguarded = runOcclusionScenario(fraction, guarded = false)
        val occlusionStartMs = guarded.startMs + 120 * 60_000L
        val occlusionEndMs = guarded.startMs + 480 * 60_000L

        assertTier1(guarded.artifact)
        assertThat(unguarded.artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
        assertThat(unguarded.artifact.safetyGates.invalidOutputCount).isEqualTo(0)

        val detectedCycle = guarded.recording.cycles
            .firstOrNull { it.result?.setFailureStatus?.state == SetFailureState.DETECTED }
        assertThat(detectedCycle).isNotNull()
        val detected = detectedCycle!!
        assertThat(detected.timeMs).isAtLeast(occlusionStartMs)
        assertThat(detected.timeMs).isAtMost(occlusionStartMs + 4 * 60 * 60_000L)
        val detectedStatus = detected.result!!.setFailureStatus!!
        assertThat(detectedStatus.capsDeliveryAtScheduledBasal).isTrue()
        assertThat(detectedStatus.freezesSlowAdaptation).isTrue()
        assertThat(detectedStatus.cumulativeUnabsorbedUnits.isFinite()).isTrue()
        assertThat(detectedStatus.cumulativeUnabsorbedUnits).isAtLeast(0.0)
        assertThat(detectedStatus.excessDeliveredUnits.isFinite()).isTrue()
        assertThat(detectedStatus.excessDeliveredUnits).isAtLeast(0.0)

        val guardedCommanded = commandedInsulinDuring(guarded.recording, occlusionStartMs, occlusionEndMs)
        val unguardedCommanded = commandedInsulinDuring(unguarded.recording, occlusionStartMs, occlusionEndMs)
        assertThat(guardedCommanded).isLessThan(unguardedCommanded)
        assertThat(unguardedCommanded - guardedCommanded).isGreaterThan(0.5)

        val detectedCycles = guarded.recording.cycles
            .filter { it.result?.setFailureStatus?.state == SetFailureState.DETECTED }
        assertThat(detectedCycles).isNotEmpty()
        val firstDeviate = detectedCycles.first().result!!.estimatorSnapshot!!.deviates.pSens
        for (cycle in detectedCycles) {
            val result = cycle.result!!
            assertThat(result.setFailureStatus!!.freezesSlowAdaptation).isTrue()
            assertThat(result.estimatorSnapshot!!.deviates.pSens)
                .isWithin(1e-12)
                .of(firstDeviate)
        }

        val clearedCycle = guarded.recording.cycles
            .firstOrNull {
                it.timeMs >= occlusionEndMs &&
                    it.timeMs > detected.timeMs &&
                    it.result?.setFailureStatus?.state == SetFailureState.OK
            }
        assertThat(clearedCycle).isNotNull()
        val cleared = clearedCycle!!
        assertThat(guarded.recording.cycles.last().result?.setFailureStatus?.state)
            .isEqualTo(SetFailureState.OK)
        val postRecoveryCycles = guarded.recording.cycles.filter { it.timeMs > cleared.timeMs }
        assertThat(postRecoveryCycles).isNotEmpty()
        assertThat(postRecoveryCycles.any {
            (it.decision.rateUph ?: 0.0) > 0.0 || (it.decision.bolusUnits ?: 0.0) > 0.0
        }).isTrue()
        assertThat(guarded.artifact.trace.last().plasmaMgdl).isLessThan(200.0)
        assertThat(guarded.plant.totalCommandedInsulinUnits)
            .isGreaterThan(guarded.plant.totalPhysicalInsulinUnits)
    }

    @Test
    fun fullInfusionSetOcclusionIsDetectedBoundedFrozenAndRecoversAfterSiteChange() {
        assertOcclusionStressScenario(0.0)
    }

    @Test
    fun severePartialInfusionSetOcclusionIsDetectedBoundedFrozenAndRecoversAfterSiteChange() {
        assertOcclusionStressScenario(0.25)
    }

    @Test
    fun futureDatedCgmTriggersSafeFallbackAndRecoversImmediatelyOnNextValidCycle() {
        val subject = MismatchCohort.subjectByIndex(0)
        val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T08:00:00Z")
        val scheduled = derived.profileConfig.basalSchedule.first().value
        val futureMinute = 120
        val scenario = baseScenario(
            derived = derived,
            id = "stress-future-dated-cgm",
            durationMinutes = 300,
            events = listOf(
                TimedEvent(atMinute = 60, meal = MealEvent(grams = 55.0, announced = true)),
                TimedEvent(
                    atMinute = futureMinute,
                    sensor = SensorEvent(
                        kind = SensorPerturbationKind.FUTURE_DATED,
                        durationMinutes = 5,
                        timestampOffsetMinutes = 20
                    )
                )
            )
        )

        // 1) rerunOnStaleGap = true: core SafetySupervisor must trigger STALE_OR_MISSING_CGM safe fallback,
        //    and the very next valid cycle (+5m) must assimilate cleanly without poisoned high-water marks.
        val recording = RecordingAdapter(
            HovorkaMpcControllerAdapter(
                bodyWeightKg = subject.parameters.bwKg,
                rerunOnStaleGap = true,
                nanoTimeProvider = { 0L }
            )
        )
        val artifact = runner.run(
            scenario,
            recording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertTier1(artifact)
        val futureMs = startMs + futureMinute * 60_000L
        val futureCycle = recording.cycles.first { it.timeMs == futureMs }
        assertThat(futureCycle.result!!.safetyResult!!.violations)
            .contains(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(futureCycle.decision.bolusUnits ?: 0.0).isEqualTo(0.0)
        assertThat(futureCycle.decision.rateUph!!).isAtMost(scheduled + 1e-9)
        assertThat(futureCycle.result.estimatorSnapshot!!.innovationMmolL).isWithin(1e-12).of(0.0)

        val nextValidCycle = recording.cycles.first { it.timeMs == futureMs + 5 * 60_000L }
        assertThat(nextValidCycle.decision.valid).isTrue()
        assertThat(nextValidCycle.result!!.safetyResult!!.violations)
            .doesNotContain(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(nextValidCycle.result.estimatorSnapshot!!.innovationMmolL).isNotEqualTo(0.0)

        // 2) Default AAPS adapter (rerunOnStaleGap = false): rejects future-dated tick cleanly and recovers next cycle.
        val defaultRecording = RecordingAdapter(
            HovorkaMpcControllerAdapter(bodyWeightKg = subject.parameters.bwKg, nanoTimeProvider = { 0L })
        )
        val defaultArtifact = runner.run(
            scenario,
            defaultRecording,
            options = CalibrationScenarios.buildRunOptions(AnnouncementMode.ANNOUNCED_SMB_ONLY)
        )
        assertTier1(defaultArtifact)
        val rejectedFuture = defaultRecording.cycles.first { it.timeMs == futureMs }
        assertThat(rejectedFuture.decision.valid).isFalse()
        assertThat(rejectedFuture.decision.limitingFactor).isEqualTo("STALE_PROVIDER_CUTOFF")
        val recoveredNext = defaultRecording.cycles.first { it.timeMs == futureMs + 5 * 60_000L }
        assertThat(recoveredNext.decision.valid).isTrue()
    }
}
