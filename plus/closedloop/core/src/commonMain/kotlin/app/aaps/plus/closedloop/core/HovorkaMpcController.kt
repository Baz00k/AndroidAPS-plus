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
import kotlin.math.abs

data class HovorkaControllerConfig(
    val estimator: EstimatorConfig = EstimatorConfig(),
    val mpc: MpcConfig = MpcConfig()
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
    val unknownPriorHistory: Boolean = false
)

data class HovorkaCycleResult(
    val command: ActuationCommand,
    val prior: PersonalizedHovorkaPrior? = null,
    val estimatorSnapshot: EstimatorSnapshot? = null,
    val solveResult: MpcSolveResult? = null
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
    }

    fun currentPrior(): PersonalizedHovorkaPrior? = prior

    fun lastSnapshot(): EstimatorSnapshot? = estimator?.lastSnapshot()

    fun step(request: HovorkaCycleRequest): HovorkaCycleResult {
        if (!isRequestFinite(request)) {
            return HovorkaCycleResult(
                command = ActuationCommand(
                    valid = false,
                    limitingFactor = "NON_FINITE_INPUT",
                    reason = "Rejected non-finite or invalid Hovorka MPC request"
                ),
                prior = prior
            )
        }

        val activePrior = ensurePrior(request.personalization)
        val activeEstimator = ensureEstimator(activePrior)

        val snapshot = activeEstimator.update(
            measurement = request.measurement,
            insulinHistory = request.insulinHistory,
            announcedCarbs = request.announcedCarbs
        )

        if (!snapshot.state.allFinite() || !snapshot.glucoseFluxCorrectionMmolPerMin.isFinite()) {
            return HovorkaCycleResult(
                command = ActuationCommand(
                    valid = false,
                    limitingFactor = "NON_FINITE_STATE",
                    reason = "Estimator produced non-finite state"
                ),
                prior = activePrior,
                estimatorSnapshot = snapshot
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
                smbAllowed = false
            )
        } else {
            request.constraints
        }

        val estimatedPlasmaMmol = snapshot.state.plasmaGlucoseMmol(snapshot.adaptedParameters)
        val measuredMmol = if (!request.measurement.gapActive && request.measurement.glucoseMgdl != null) {
            HovorkaUnits.mgdlToMmol(request.measurement.glucoseMgdl)
        } else {
            null
        }
        val safetyGlucoseMmol = if (measuredMmol != null && measuredMmol.isFinite() && measuredMmol > 0.0) {
            minOf(estimatedPlasmaMmol, measuredMmol)
        } else {
            estimatedPlasmaMmol
        }

        val solveResult = solver.solve(
            initialState = snapshot.state,
            params = snapshot.adaptedParameters,
            glucoseFluxCorrectionMmolPerMin = snapshot.glucoseFluxCorrectionMmolPerMin,
            targetGlucoseMmolL = targetMidMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = request.personalization.isfMgdlPerU,
            carbRatioGPerU = request.personalization.carbRatioGPerU,
            constraints = effectiveConstraints,
            nowMs = request.nowMs,
            safetyGlucoseMmolL = safetyGlucoseMmol
        )

        val command = AapsActuationMapper.map(
            solveResult = solveResult,
            currentGlucoseMmolL = safetyGlucoseMmol,
            targetGlucoseMmolL = targetMidMmol,
            constraints = effectiveConstraints,
            config = config.mpc,
            nowMs = request.nowMs
        )

        return HovorkaCycleResult(
            command = command,
            prior = activePrior,
            estimatorSnapshot = snapshot,
            solveResult = solveResult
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
        val m = r.measurement
        if (m.glucoseMgdl != null && (!m.glucoseMgdl.isFinite() || m.glucoseMgdl <= 0.0)) return false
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
