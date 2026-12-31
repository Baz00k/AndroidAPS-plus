package app.aaps.plus.closedloop.core

import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import app.aaps.plus.closedloop.core.estimator.EstimatorConfig
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.estimator.EstimatorSnapshot
import app.aaps.plus.closedloop.core.estimator.HovorkaEkfEstimator
import app.aaps.plus.closedloop.core.model.HovorkaPersonalization
import app.aaps.plus.closedloop.core.model.PersonalizedHovorkaPrior
import app.aaps.plus.closedloop.core.model.SubjectPersonalizationInput
import app.aaps.plus.closedloop.core.mpc.AapsActuationMapper
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MoveBlockedMpcSolver
import app.aaps.plus.closedloop.core.mpc.MpcConfig
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.core.mpc.MpcSolveResult
import app.aaps.plus.closedloop.core.safety.SafetyGlucoseEvidence
import app.aaps.plus.closedloop.core.safety.SafetySupervisionInput
import app.aaps.plus.closedloop.core.safety.SafetySupervisionResult
import app.aaps.plus.closedloop.core.safety.SafetySupervisor
import app.aaps.plus.closedloop.core.safety.SafetySupervisorConfig
import app.aaps.plus.closedloop.core.safety.SafetyViolation
import app.aaps.plus.closedloop.core.safety.SetFailureConfig
import app.aaps.plus.closedloop.core.safety.SetFailureDetector
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.core.safety.SetFailureStatus
import app.aaps.plus.closedloop.core.uam.UamConfig
import app.aaps.plus.closedloop.core.uam.UamDisturbanceTracker
import app.aaps.plus.closedloop.core.uam.UamPhase
import app.aaps.plus.closedloop.core.uam.UamStatus
import kotlin.math.abs

data class HovorkaControllerConfig(
    val estimator: EstimatorConfig = EstimatorConfig(),
    val mpc: MpcConfig = MpcConfig(),
    val safety: SafetySupervisorConfig = SafetySupervisorConfig(),
    val setFailure: SetFailureConfig = SetFailureConfig(),
    val uam: UamConfig = UamConfig()
)

data class HovorkaCycleRequest(
    val nowMs: Long,
    val personalization: SubjectPersonalizationInput,
    val measurement: EstimatorMeasurement,
    val insulinHistory: DeliveredInsulinHistory,
    val announcedCarbs: List<AnnouncedCarb>,
    val targetMinMgdl: Double,
    val targetMaxMgdl: Double,
    val constraints: MpcConstraints,
    val unknownPriorHistory: Boolean = false,
    val appIobActivityUPerMin: Double = 0.0
)

data class HovorkaCycleResult(
    val command: ActuationCommand,
    val prior: PersonalizedHovorkaPrior? = null,
    val estimatorSnapshot: EstimatorSnapshot? = null,
    val solveResult: MpcSolveResult? = null,
    val safetyResult: SafetySupervisionResult? = null,
    val setFailureStatus: SetFailureStatus? = null,
    val uamStatus: UamStatus? = null,
    /** The constraints the cycle really ran under, after the controller's own caps; null when none was reached. */
    val effectiveConstraints: MpcConstraints? = null
)

class HovorkaMpcController(
    private val config: HovorkaControllerConfig = HovorkaControllerConfig(),
    nanoTimeProvider: () -> Long = { System.nanoTime() }
) {

    private var prior: PersonalizedHovorkaPrior? = null
    private var lastIdentityKey: IdentityKey? = null
    private var lastProfileKey: ProfileKey? = null
    private var estimator: HovorkaEkfEstimator? = null
    private val solver = MoveBlockedMpcSolver(config.mpc, nanoTimeProvider)
    private val safetySupervisor = SafetySupervisor(config.safety)
    private val setFailureDetector = SetFailureDetector(config.setFailure)
    private val uamTracker = UamDisturbanceTracker(config.uam, config.estimator, config.mpc)

    private var lastKnownCgmMmolL: Double? = null
    private var lastKnownCgmDeltaMmolLPer5Min: Double? = null
    private var lastKnownCgmTimeMs: Long = Long.MIN_VALUE

    private data class IdentityKey(
        val bwKg: Double,
        val configuredTdd: Double,
        val peakMinutes: Int,
        val diaHours: Double,
        val concentration: Double
    )

    private data class ProfileKey(
        val scheduledBasalUph: Double,
        val isfMgdl: Double,
        val carbRatio: Double,
        val targetGlucoseMgdl: Double
    )

    fun onRestart() {
        estimator?.onRestart()
        solver.reset()
        setFailureDetector.onRestart()
        uamTracker.onRestart()
        lastKnownCgmMmolL = null
        lastKnownCgmDeltaMmolLPer5Min = null
        lastKnownCgmTimeMs = Long.MIN_VALUE
    }

    fun onInfusionSetChanged() {
        setFailureDetector.onSiteChanged()
        uamTracker.deactivate()
        estimator?.onInfusionSetChanged()
    }

    fun lastSnapshot(): EstimatorSnapshot? = estimator?.lastSnapshot()

    fun currentSetFailureStatus(): SetFailureStatus = setFailureDetector.currentStatus()

    fun currentUamStatus(): UamStatus = uamTracker.currentStatus()

    fun step(request: HovorkaCycleRequest): HovorkaCycleResult {
        if (!isRequestFinite(request)) {
            val rejected = ActuationCommand(
                valid = false,
                limitingFactor = "NON_FINITE_INPUT",
                reason = "Rejected non-finite or invalid Hovorka MPC request"
            )
            return HovorkaCycleResult(
                command = rejected,
                prior = prior,
                safetyResult = SafetySupervisionResult(
                    command = rejected,
                    violations = listOf(SafetyViolation.NON_FINITE_OR_INVALID_INPUT),
                    overridden = true,
                    reason = rejected.reason
                ),
                setFailureStatus = setFailureDetector.currentStatus(),
                uamStatus = uamTracker.currentStatus()
            )
        }

        val activePrior = ensurePrior(request.personalization)
        val activeEstimator = ensureEstimator(activePrior)

        val setFailureStatus = setFailureDetector.update(
            nowMs = request.nowMs,
            measurement = request.measurement,
            insulinHistory = request.insulinHistory,
            announcedCarbs = request.announcedCarbs,
            isfMgdlPerU = request.personalization.isfMgdlPerU,
            carbRatioGPerU = request.personalization.carbRatioGPerU,
            boundedTddUnits = activePrior.effectiveTddUnits
        )

        val priorGutMmol = activeEstimator.lastSnapshot()?.let { it.state.d1 + it.state.d2 } ?: 0.0
        val preUamHint = uamTracker.observePreEstimator(
            nowMs = request.nowMs,
            measurement = request.measurement,
            priorAnnouncedGutMmol = priorGutMmol
        )

        val suppressUamForOcclusion = setFailureStatus.capsDeliveryAtScheduledBasal
        val suppressPersistentFlux = setFailureStatus.state != SetFailureState.OK
        val effectiveFcQMult = if (suppressUamForOcclusion) 1.0 else preUamHint.processNoiseFcMultiplier
        val effectiveFcMaxPerKg = if (suppressUamForOcclusion) null else preUamHint.effectiveFcMaxPerKgMmolPerMin
        val freezeSlowAdaptation = setFailureStatus.freezesSlowAdaptation ||
            setFailureStatus.state != SetFailureState.OK ||
            uamTracker.currentStatus().suppressesSlowAdaptation ||
            effectiveFcQMult > 1.0
        val allowElevatedPlateauAdaptation = !freezeSlowAdaptation &&
            setFailureStatus.state == SetFailureState.OK

        val freezePersistentFluxUpward = effectiveFcQMult > 1.0 ||
            uamTracker.currentStatus().phase != UamPhase.INACTIVE

        val snapshot = activeEstimator.update(
            measurement = request.measurement,
            insulinHistory = request.insulinHistory,
            announcedCarbs = request.announcedCarbs,
            processNoiseFcMultiplier = effectiveFcQMult,
            fcMaxPerKgOverride = effectiveFcMaxPerKg,
            freezeSlowAdaptation = freezeSlowAdaptation,
            allowElevatedPlateauAdaptation = allowElevatedPlateauAdaptation,
            suppressPersistentFlux = suppressPersistentFlux,
            freezePersistentFluxUpward = freezePersistentFluxUpward
        )

        if (!snapshot.state.allFinite() || !snapshot.glucoseFluxCorrectionMmolPerMin.isFinite()) {
            val rejected = ActuationCommand(
                valid = false,
                limitingFactor = "NON_FINITE_STATE",
                reason = "Estimator produced non-finite state"
            )
            return HovorkaCycleResult(
                command = rejected,
                prior = activePrior,
                estimatorSnapshot = snapshot,
                safetyResult = SafetySupervisionResult(
                    command = rejected,
                    violations = listOf(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND),
                    overridden = true,
                    reason = rejected.reason
                ),
                setFailureStatus = setFailureStatus,
                uamStatus = uamTracker.currentStatus()
            )
        }

        val uamStatus = if (suppressUamForOcclusion) {
            uamTracker.deactivate()
            uamTracker.currentStatus()
        } else {
            uamTracker.evaluatePostEstimator(
                announcedGutMmol = snapshot.state.d1 + snapshot.state.d2,
                fcMmolPerMin = snapshot.glucoseFluxCorrectionMmolPerMin,
                bwKg = snapshot.adaptedParameters.bwKg,
                aG = snapshot.adaptedParameters.aG,
                carbRatioGPerU = request.personalization.carbRatioGPerU,
                gapActive = request.measurement.gapActive,
                vGL = snapshot.adaptedParameters.vGL,
                appIobActivityUPerMin = request.appIobActivityUPerMin,
                isfMgdlPerU = request.personalization.isfMgdlPerU
            )
        }

        val targetMidMgdl = 0.5 * (request.targetMinMgdl + request.targetMaxMgdl)
        val targetMidMmol = HovorkaUnits.mgdlToMmol(targetMidMgdl)
        val targetHighMmol = HovorkaUnits.mgdlToMmol(request.targetMaxMgdl)

        // During cold start with unknown prior history, prevent above-basal delivery until insulin history matures.
        val effectiveConstraints = if (request.unknownPriorHistory &&
            snapshot.historyCoverageMinutes < config.estimator.coldStartWindowMinutes.toDouble()
        ) {
            request.constraints.copy(
                maxIobUnits = 0.0,
                smbAllowed = false,
                basalHoldLabel = request.constraints.basalHoldLabel ?: "COLD_START"
            )
        } else {
            request.constraints
        }

        val estimatedPlasmaMmol = snapshot.state.plasmaGlucoseMmol(snapshot.adaptedParameters)
        // A reading is kept for the safety evidence even while a gap is running: the estimator does not
        // assimilate it then, but the hypo floor and the hard suspend must still see the newest measurement.
        val measuredMmol = request.measurement.glucoseMgdl?.let { HovorkaUnits.mgdlToMmol(it) }
        val measuredReadingTimeMs = if (measuredMmol != null) {
            request.measurement.readingTimeMs ?: request.nowMs
        } else {
            request.measurement.readingTimeMs
        }
        val isFutureDatedReading = measuredReadingTimeMs != null &&
            measuredReadingTimeMs > request.nowMs + config.safety.maxFutureSkewMs
        val isStaleReading = measuredReadingTimeMs == null ||
            measuredReadingTimeMs <= 0L ||
            (request.nowMs - measuredReadingTimeMs) > config.safety.staleCgmCutoffMinutes.toLong() * 60_000L
        if (lastKnownCgmTimeMs != Long.MIN_VALUE && request.nowMs < lastKnownCgmTimeMs) {
            lastKnownCgmMmolL = null
            lastKnownCgmDeltaMmolLPer5Min = null
            lastKnownCgmTimeMs = Long.MIN_VALUE
        }
        var derivedDeltaMmol: Double? = null
        if (measuredMmol != null &&
            measuredMmol.isFinite() &&
            measuredMmol > 0.0 &&
            measuredReadingTimeMs != null &&
            !isFutureDatedReading &&
            !isStaleReading
        ) {
            val clampedReadingTimeMs = minOf(measuredReadingTimeMs, request.nowMs)
            val prevBg = lastKnownCgmMmolL
            val prevT = lastKnownCgmTimeMs
            if (prevBg != null && prevT != Long.MIN_VALUE && clampedReadingTimeMs > prevT) {
                val dtMin = (clampedReadingTimeMs - prevT) / 60_000.0
                if (dtMin in 1.0..15.0) {
                    derivedDeltaMmol = (measuredMmol - prevBg) / (dtMin / 5.0)
                }
            }
            val explicitDelta = request.measurement.deltaMgdlPer5Min?.let { HovorkaUnits.mgdlToMmol(it) }
            val effectiveDelta = explicitDelta ?: derivedDeltaMmol
            if (clampedReadingTimeMs >= lastKnownCgmTimeMs) {
                lastKnownCgmMmolL = measuredMmol
                if (effectiveDelta != null && effectiveDelta.isFinite()) {
                    lastKnownCgmDeltaMmolLPer5Min = effectiveDelta
                }
                lastKnownCgmTimeMs = clampedReadingTimeMs
            }
        }

        val safetyGlucoseMmol = if (measuredMmol != null &&
            measuredMmol.isFinite() &&
            measuredMmol > 0.0 &&
            !isFutureDatedReading &&
            !isStaleReading
        ) {
            minOf(estimatedPlasmaMmol, measuredMmol)
        } else {
            estimatedPlasmaMmol
        }

        val cgmDeltaMmol = request.measurement.deltaMgdlPer5Min?.let { HovorkaUnits.mgdlToMmol(it) }
            ?: derivedDeltaMmol
        val cgmShortAvgDeltaMmol = request.measurement.shortAvgDeltaMgdlPer5Min?.let { HovorkaUnits.mgdlToMmol(it) }
            ?: cgmDeltaMmol

        val effectiveSolverFluxMmolPerMin = if (uamStatus.phase == UamPhase.RISING) {
            maxOf(snapshot.glucoseFluxCorrectionMmolPerMin, uamStatus.projectedUamFluxMmolPerMin)
        } else {
            snapshot.glucoseFluxCorrectionMmolPerMin
        }
        val measuredFallingFast = (cgmShortAvgDeltaMmol ?: cgmDeltaMmol ?: 0.0) <= -0.06
        val effectivePersistentFluxMmolPerMin = if (suppressPersistentFlux ||
            measuredFallingFast ||
            uamStatus.phase == UamPhase.RISING ||
            (uamStatus.phase == UamPhase.PEAK_OR_FALLING && estimatedPlasmaMmol < 9.0)
        ) {
            0.0
        } else {
            minOf(maxOf(0.0, effectiveSolverFluxMmolPerMin), snapshot.persistentPositiveFcMmolPerMin)
        }

        val solveResult = solver.solve(
            initialState = snapshot.state,
            params = snapshot.adaptedParameters,
            glucoseFluxCorrectionMmolPerMin = effectiveSolverFluxMmolPerMin,
            targetGlucoseMmolL = targetMidMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = request.personalization.isfMgdlPerU,
            carbRatioGPerU = request.personalization.carbRatioGPerU,
            constraints = effectiveConstraints,
            nowMs = request.nowMs,
            safetyGlucoseMmolL = safetyGlucoseMmol,
            uamStatus = uamStatus,
            persistentPositiveFluxMmolPerMin = effectivePersistentFluxMmolPerMin
        )

        val candidateCommand = AapsActuationMapper.map(
            solveResult = solveResult,
            currentGlucoseMmolL = safetyGlucoseMmol,
            targetGlucoseMmolL = targetMidMmol,
            constraints = effectiveConstraints,
            config = config.mpc,
            nowMs = request.nowMs
        )

        // Independent modular safety supervisor (Patek/Kovatchev 2012): mandatory final verification stage.
        val safetyResult = safetySupervisor.supervise(
            SafetySupervisionInput(
                nowMs = request.nowMs,
                candidate = candidateCommand,
                constraints = effectiveConstraints,
                glucose = SafetyGlucoseEvidence(
                    estimatedPlasmaMmolL = estimatedPlasmaMmol,
                    measuredCgmMmolL = measuredMmol,
                    measuredReadingTimeMs = measuredReadingTimeMs,
                    cgmDeltaMmolLPer5Min = cgmDeltaMmol,
                    cgmShortAvgDeltaMmolLPer5Min = cgmShortAvgDeltaMmol,
                    gapActive = request.measurement.gapActive,
                    lastKnownCgmMmolL = lastKnownCgmMmolL,
                    lastKnownCgmDeltaMmolLPer5Min = lastKnownCgmDeltaMmolLPer5Min,
                    appIobActivityUPerMin = request.appIobActivityUPerMin,
                    isfMgdlPerU = request.personalization.isfMgdlPerU
                ),
                solverUsedFallback = solveResult.usedFallback,
                setFailureStatus = setFailureStatus,
                tbrDurationMinutes = config.mpc.tbrDurationMinutes
            )
        )

        return HovorkaCycleResult(
            command = safetyResult.command,
            prior = activePrior,
            estimatorSnapshot = snapshot,
            solveResult = solveResult,
            safetyResult = safetyResult,
            setFailureStatus = setFailureStatus,
            uamStatus = uamStatus,
            effectiveConstraints = effectiveConstraints
        )
    }

    private fun ensurePrior(input: SubjectPersonalizationInput): PersonalizedHovorkaPrior {
        val identity = IdentityKey(
            bwKg = input.bodyWeightKg,
            configuredTdd = input.configuredTddUnits,
            peakMinutes = input.insulinFormulation.peakMinutes,
            diaHours = input.insulinFormulation.diaHours,
            concentration = input.insulinFormulation.concentration
        )
        val profile = ProfileKey(
            scheduledBasalUph = input.scheduledBasalUph,
            isfMgdl = input.isfMgdlPerU,
            carbRatio = input.carbRatioGPerU,
            targetGlucoseMgdl = input.targetGlucoseMgdl
        )
        val existing = prior
        val prevIdentity = lastIdentityKey
        val prevProfile = lastProfileKey
        val sameIdentity = existing != null && prevIdentity != null &&
            abs(prevIdentity.bwKg - identity.bwKg) < 1e-6 &&
            abs(prevIdentity.configuredTdd - identity.configuredTdd) < 1e-6 &&
            prevIdentity.peakMinutes == identity.peakMinutes &&
            abs(prevIdentity.diaHours - identity.diaHours) < 1e-6 &&
            abs(prevIdentity.concentration - identity.concentration) < 1e-6
        val sameProfile = prevProfile != null &&
            abs(prevProfile.scheduledBasalUph - profile.scheduledBasalUph) < 1e-6 &&
            abs(prevProfile.isfMgdl - profile.isfMgdl) < 1e-6 &&
            abs(prevProfile.carbRatio - profile.carbRatio) < 1e-6 &&
            abs(prevProfile.targetGlucoseMgdl - profile.targetGlucoseMgdl) < 1e-6
        if (sameIdentity && sameProfile) {
            return existing
        }
        val created = HovorkaPersonalization.personalize(input)
        prior = created
        lastIdentityKey = identity
        lastProfileKey = profile
        if (sameIdentity && estimator != null) {
            // Diurnal schedule or target shift: update base parameters in-place without wiping EKF or slow adaptation.
            estimator!!.updateBaseParameters(created.baseParameters)
        } else {
            estimator = HovorkaEkfEstimator(created.baseParameters, config.estimator)
            solver.reset()
            if (existing != null) {
                setFailureDetector.onRestart()
                uamTracker.onRestart()
                lastKnownCgmMmolL = null
                lastKnownCgmDeltaMmolLPer5Min = null
                lastKnownCgmTimeMs = Long.MIN_VALUE
            }
        }
        return created
    }

    private fun ensureEstimator(activePrior: PersonalizedHovorkaPrior): HovorkaEkfEstimator =
        estimator ?: HovorkaEkfEstimator(activePrior.baseParameters, config.estimator).also { estimator = it }

    private fun isRequestFinite(r: HovorkaCycleRequest): Boolean {
        val p = r.personalization
        if (!p.bodyWeightKg.isFinite() || p.bodyWeightKg <= 0.0) return false
        if (!p.configuredTddUnits.isFinite() || p.configuredTddUnits <= 0.0) return false
        if (!p.scheduledBasalUph.isFinite() || p.scheduledBasalUph < 0.0) return false
        if (!p.isfMgdlPerU.isFinite() || p.isfMgdlPerU <= 0.0) return false
        if (!p.carbRatioGPerU.isFinite() || p.carbRatioGPerU <= 0.0) return false
        if (!p.targetGlucoseMgdl.isFinite() || p.targetGlucoseMgdl <= 0.0) return false
        if (!p.insulinFormulation.diaHours.isFinite() || p.insulinFormulation.diaHours <= 0.0) return false
        if (p.insulinFormulation.peakMinutes <= 0) return false
        if (!p.insulinFormulation.concentration.isFinite() || p.insulinFormulation.concentration <= 0.0) return false
        if (!r.targetMinMgdl.isFinite() || !r.targetMaxMgdl.isFinite() || r.targetMinMgdl <= 0.0 || r.targetMaxMgdl < r.targetMinMgdl) {
            return false
        }
        if (!r.appIobActivityUPerMin.isFinite()) return false
        val m = r.measurement
        if (m.glucoseMgdl != null && (!m.glucoseMgdl.isFinite() || m.glucoseMgdl <= 0.0)) return false
        if (m.deltaMgdlPer5Min != null && !m.deltaMgdlPer5Min.isFinite()) return false
        if (m.shortAvgDeltaMgdlPer5Min != null && !m.shortAvgDeltaMgdlPer5Min.isFinite()) return false
        val c = r.constraints
        if (!c.scheduledBasalUph.isFinite() || c.scheduledBasalUph < 0.0) return false
        if (!c.maxBasalUph.isFinite() || c.maxBasalUph < 0.0) return false
        if (!c.maxDailyBasalUph.isFinite() || c.maxDailyBasalUph < 0.0) return false
        if (!c.maxDailySafetyMultiplier.isFinite() || c.maxDailySafetyMultiplier <= 0.0) return false
        if (!c.currentBasalSafetyMultiplier.isFinite() || c.currentBasalSafetyMultiplier <= 0.0) return false
        if (!c.maxBolusUnits.isFinite() || c.maxBolusUnits < 0.0) return false
        if (!c.maxIobUnits.isFinite()) return false
        if (!c.currentAppIobUnits.isFinite()) return false
        if (!c.basalStepUph.isFinite() || c.basalStepUph < 0.0) return false
        if (!c.bolusStepUnits.isFinite() || c.bolusStepUnits < 0.0) return false
        if (!c.currentTempRateUph.isFinite() || c.currentTempRateUph < 0.0) return false
        return true
    }
}
