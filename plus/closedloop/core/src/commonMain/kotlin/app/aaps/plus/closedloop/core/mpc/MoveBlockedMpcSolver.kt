package app.aaps.plus.closedloop.core.mpc

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.model.HovorkaIntegrator
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaState
import app.aaps.plus.closedloop.core.model.Rk4Scratch
import app.aaps.plus.closedloop.core.uam.UamPhase
import app.aaps.plus.closedloop.core.uam.UamStatus
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

class MoveBlockedMpcSolver(
    private val config: MpcConfig = MpcConfig(),
    private val nanoTimeProvider: () -> Long = { System.nanoTime() }
) {

    private val scratch = Rk4Scratch()
    private val rolloutState = DoubleArray(HovorkaState.STATE_DIM)
    private var lastOptimalBlockRates: DoubleArray? = null
    private var conservativeWorkPred: DoubleArray = DoubleArray(0)
    private val conservativeRates = DoubleArray(4)
    private var announcedGuardActive = false
    private var announcedGuardInitialState: HovorkaState? = null
    private var announcedGuardFlux = 0.0

    fun reset() {
        lastOptimalBlockRates = null
    }

    fun solve(
        initialState: HovorkaState,
        params: HovorkaParameters,
        glucoseFluxCorrectionMmolPerMin: Double,
        targetGlucoseMmolL: Double,
        targetHighMmolL: Double,
        isfMgdlPerU: Double,
        carbRatioGPerU: Double,
        constraints: MpcConstraints,
        nowMs: Long,
        safetyGlucoseMmolL: Double? = null,
        uamStatus: UamStatus? = null,
        persistentPositiveFluxMmolPerMin: Double = 0.0
    ): MpcSolveResult {
        val startNano = nanoTimeProvider()
        if (!isInputFinite(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                targetGlucoseMmolL, targetHighMmolL, isfMgdlPerU, carbRatioGPerU, constraints
            ) || (safetyGlucoseMmolL != null && !safetyGlucoseMmolL.isFinite()) ||
            !persistentPositiveFluxMmolPerMin.isFinite()
        ) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "NON_FINITE_INPUT", 0.0, safetyGlucoseMmolL
            )
        }
        if (!isConfigUsable()) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "NON_FINITE_CONFIG", 0.0, safetyGlucoseMmolL
            )
        }
        if (isTimedOut(startNano)) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "TIMEOUT", elapsedMs(startNano), safetyGlucoseMmolL
            )
        }

        val steps = config.predictionSteps
        val stepMinutes = config.stepMinutes
        val scheduled = constraints.scheduledBasalUph
        val lgs = constraints.maxIobUnits <= 0.0
        val maxSafeBasal = AapsActuationMapper.maxSafeBasalUph(constraints)
        if (!maxSafeBasal.isFinite()) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "NON_FINITE_INPUT", elapsedMs(startNano)
            )
        }

        val effectiveFcTau = uamStatus?.effectiveFcPredictionTauMinutes
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: config.fcPredictionTauMinutes
        val uamRising = uamStatus?.phase == UamPhase.RISING &&
            effectiveFcTau > config.fcPredictionTauMinutes + 1e-6
        val conservativeFluxMmolPerMin = if (uamRising) {
            min(glucoseFluxCorrectionMmolPerMin, CONSERVATIVE_GUARD_FC_PER_KG * params.bwKg)
        } else {
            glucoseFluxCorrectionMmolPerMin
        }
        val uamMealInsulinRoom = uamStatus?.estimatedRemainingMealInsulinUnits
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: 0.0
        val uamUpperWeightMult = uamStatus?.upperWeightMultiplier
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: 1.0
        val uamHyperZoneShift = uamStatus?.hyperZoneShiftMmolL
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: 0.0
        val uamFallingBoost = uamStatus?.fallingAttenuationBoost
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: 0.0

        val currentGlucose = initialState.plasmaGlucoseMmol(params)
        val clampedPersistentFlux = if (glucoseFluxCorrectionMmolPerMin > 0.0 && persistentPositiveFluxMmolPerMin > 0.0) {
            min(glucoseFluxCorrectionMmolPerMin, persistentPositiveFluxMmolPerMin)
        } else {
            0.0
        }
        val trajectory = TargetTrajectory.build(currentGlucose, targetGlucoseMmolL, steps, stepMinutes)

        val exposureRoom = if (lgs) {
            0.0
        } else {
            val remainingIobRoom = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
            val gutInsulinUnits = (initialState.d1 + initialState.d2) /
                (params.aG * HovorkaUnits.M0_MMOL_PER_G * max(1.0, carbRatioGPerU))
            // Ellingsen (2009) dynamic IOB ceiling: remaining meal insulin (announced or bounded UAM
            // rising-limb estimate) plus DIA-aware correction insulin, bounded persistent-resistance
            // disturbance offset, and half-hour basal headroom.
            val currentMgdl = HovorkaUnits.mmolToMgdl(currentGlucose)
            val targetMgdl = HovorkaUnits.mmolToMgdl(targetGlucoseMmolL)
            val correctionRoom = max(
                0.0,
                (currentMgdl - targetMgdl) / max(1.0, isfMgdlPerU)
            )
            val basalHeadroom = 0.5 * max(0.0, scheduled)
            val diaTailFactor = (REFERENCE_KA1_PER_MIN / max(1e-4, params.kA1PerMin)).coerceIn(1.0, 1.50)
            val postMealOrSevereHyper = (currentGlucose >= 9.5 && initialState.d1 + initialState.d2 < 12.0) ||
                (currentGlucose >= 11.0 && glucoseFluxCorrectionMmolPerMin > 0.0)
            val correctionScale = if (uamRising || postMealOrSevereHyper) {
                diaTailFactor
            } else {
                1.0
            }
            val uamMealRoom = if (uamRising) uamMealInsulinRoom * (0.75 + 0.35 * (diaTailFactor - 1.0) / 0.50) else 0.0
            val disturbanceRoom = if (clampedPersistentFlux > 0.0 && currentGlucose > targetHighMmolL + 1.0) {
                val distMgdl = HovorkaUnits.mmolToMgdl(
                    (clampedPersistentFlux * config.persistentFcPredictionTauMinutes) / params.vGL
                )
                val rawRoom = distMgdl / max(1.0, isfMgdlPerU)
                min(rawRoom, min(2.0 * max(0.0, scheduled), 0.25 * constraints.maxIobUnits))
            } else {
                0.0
            }
            val wizardBolusCoveringMealAtTarget = gutInsulinUnits > 0.0 &&
                constraints.currentAppIobUnits >= gutInsulinUnits * 0.85 &&
                correctionRoom < basalHeadroom
            val ceilingHeadroom = if (wizardBolusCoveringMealAtTarget) 0.0 else basalHeadroom
            val dynamicCeiling = min(
                constraints.maxIobUnits,
                max(
                    basalHeadroom,
                    correctionScale * correctionRoom + gutInsulinUnits + uamMealRoom + disturbanceRoom + ceilingHeadroom
                )
            )
            val effectiveIobRoom = max(0.0, dynamicCeiling - constraints.currentAppIobUnits)
            min(remainingIobRoom, effectiveIobRoom)
        }

        val upper = DoubleArray(4)
        if (lgs) {
            val cap = max(0.0, min(maxSafeBasal, scheduled))
            for (i in 0 until 4) upper[i] = cap
        } else {
            upper[0] = if (constraints.smbAllowed && !constraints.tempBasalFallback) {
                val maxSmbFromBasal = if (constraints.maxSmbBasalMinutes > 0) {
                    max(0.0, scheduled) * constraints.maxSmbBasalMinutes.toDouble() / 60.0
                } else {
                    max(0.0, constraints.maxBolusUnits)
                }
                val smbCap = min(max(0.0, constraints.maxBolusUnits), maxSmbFromBasal)
                val frac = config.smbDoseFraction.coerceAtLeast(0.25)
                maxSafeBasal + (smbCap / frac) * (60.0 / stepMinutes.toDouble())
            } else {
                maxSafeBasal
            }
            upper[1] = maxSafeBasal
            upper[2] = maxSafeBasal
            upper[3] = maxSafeBasal
        }
        for (i in 0 until 4) {
            if (!upper[i].isFinite() || upper[i] < 0.0) {
                return fallbackResult(
                    initialState, params, glucoseFluxCorrectionMmolPerMin,
                    constraints, "NON_FINITE_CONFIG", elapsedMs(startNano), safetyGlucoseMmolL
                )
            }
        }

        val previousRate = lastOptimalBlockRates?.get(1) ?: scheduled

        // Precompute cycle-invariant announced-meal hypo guard state once per solve.
        val gutTotalMmol = initialState.d1 + initialState.d2
        val currentBgMmol = initialState.plasmaGlucoseMmol(params)
        val announcedGuardMinIobU = min(
            ANNOUNCED_GUARD_MIN_IOB_U,
            ANNOUNCED_GUARD_MIN_IOB_DROP_MGDL / max(1.0, isfMgdlPerU)
        )
        val negativeFluxUnconfirmed = glucoseFluxCorrectionMmolPerMin < -ANNOUNCED_GUARD_NEG_FC_PER_KG * params.bwKg &&
            currentBgMmol < ANNOUNCED_GUARD_MAX_BG_MMOL_L
        val preRisePostBolus = currentBgMmol < ANNOUNCED_GUARD_PRERISE_BG_MMOL_L &&
            glucoseFluxCorrectionMmolPerMin <= 0.0
        announcedGuardActive = !uamRising &&
            gutTotalMmol > ANNOUNCED_GUARD_MIN_GUT_MMOL &&
            constraints.currentAppIobUnits > announcedGuardMinIobU &&
            (negativeFluxUnconfirmed || preRisePostBolus)
        if (announcedGuardActive) {
            val expectedGutFlux = gutTotalMmol / max(1.0, 2.0 * params.tMaxGMin)
            val deficitFraction = if (glucoseFluxCorrectionMmolPerMin < 0.0 && expectedGutFlux > 1e-6) {
                (-glucoseFluxCorrectionMmolPerMin / expectedGutFlux).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val carbScale = (ANNOUNCED_GUARD_BASE_CARB_SCALE * (1.0 - deficitFraction)).coerceIn(0.0, 1.0)
            announcedGuardInitialState = initialState.copy(
                d1 = initialState.d1 * carbScale,
                d2 = initialState.d2 * carbScale
            )
            announcedGuardFlux = min(0.0, glucoseFluxCorrectionMmolPerMin) * (1.0 - 0.5 * deficitFraction)
        } else {
            announcedGuardInitialState = null
            announcedGuardFlux = 0.0
        }

        val candidateSource = DoubleArray(4)
        val projected = DoubleArray(4)
        val bestRates = DoubleArray(4)
        val workPred = DoubleArray(steps)
        val bestPred = DoubleArray(steps)
        var bestCost = Double.POSITIVE_INFINITY
        var found = false

        for (candidate in 0 until 4) {
            if (isTimedOut(startNano)) {
                return fallbackResult(
                    initialState, params, glucoseFluxCorrectionMmolPerMin,
                    constraints, "TIMEOUT", elapsedMs(startNano), safetyGlucoseMmolL
                )
            }
            when (candidate) {
                0 -> {
                    val previous = lastOptimalBlockRates
                    if (previous != null && previous.size >= 4) {
                        previous.copyInto(candidateSource, endIndex = 4)
                    } else {
                        candidateSource.fill(scheduled)
                    }
                }
                1 -> candidateSource.fill(scheduled)
                2 -> candidateSource.fill(0.0)
                else -> {
                    candidateSource[0] = upper[0] * 0.6
                    candidateSource[1] = max(scheduled, maxSafeBasal * 0.5)
                    candidateSource[2] = scheduled
                    candidateSource[3] = scheduled
                }
            }
            project(candidateSource, projected, upper, scheduled, exposureRoom, lgs)
            val cost = evaluateCandidate(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                trajectory, projected, previousRate, constraints, targetGlucoseMmolL, targetHighMmolL, workPred,
                effectiveFcTau, uamUpperWeightMult, uamHyperZoneShift, uamFallingBoost,
                isfMgdlPerU, clampedPersistentFlux
            )
            if (cost.isFinite() && cost < bestCost) {
                bestCost = cost
                projected.copyInto(bestRates)
                workPred.copyInto(bestPred)
                found = true
            }
        }
        if (!found) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "NON_FINITE_ROLLOUT", elapsedMs(startNano), safetyGlucoseMmolL
            )
        }

        if (isTimedOut(startNano)) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "TIMEOUT", elapsedMs(startNano), safetyGlucoseMmolL
            )
        }

        val precond = doubleArrayOf(8.0, 2.0, 1.0, 0.7)
        val fdSteps = doubleArrayOf(2e-2, 2e-3, 1e-3, 1e-3)
        val grad = DoubleArray(4)
        val prevGrad = DoubleArray(4)
        val prevV = DoubleArray(4)
        val perturbed = DoubleArray(4)
        val trial = DoubleArray(4)
        var havePrev = false
        var iterations = 0
        var converged = false
        var timedOut = false

        optimize@ while (iterations < config.maxIterations) {
            if (isTimedOut(startNano)) {
                timedOut = true
                break
            }
            for (i in 0 until 4) {
                if (isTimedOut(startNano)) {
                    timedOut = true
                    break@optimize
                }
                if (upper[i] <= 1e-12) {
                    grad[i] = 0.0
                    continue
                }
                val vi = bestRates[i]
                val eps = fdSteps[i]
                val h = when {
                    vi + eps <= upper[i] -> eps
                    vi - eps >= 0.0 -> -eps
                    vi < upper[i] -> upper[i] - vi
                    else -> -vi
                }
                if (abs(h) < 1e-12) {
                    grad[i] = 0.0
                    continue
                }
                bestRates.copyInto(perturbed)
                perturbed[i] = (vi + h).coerceIn(0.0, upper[i])
                val delta = perturbed[i] - vi
                if (abs(delta) < 1e-12) {
                    grad[i] = 0.0
                    continue
                }
                val perturbedCost = evaluateCandidate(
                    initialState, params, glucoseFluxCorrectionMmolPerMin,
                    trajectory, perturbed, previousRate, constraints, targetGlucoseMmolL, targetHighMmolL, workPred,
                    effectiveFcTau, uamUpperWeightMult, uamHyperZoneShift, uamFallingBoost,
                    isfMgdlPerU, clampedPersistentFlux
                )
                grad[i] = if (perturbedCost.isFinite()) (perturbedCost - bestCost) / delta else 0.0
                if (!grad[i].isFinite()) grad[i] = 0.0
            }

            var gradNormSq = 0.0
            var maxScaledGrad = 0.0
            for (i in 0 until 4) {
                gradNormSq += grad[i] * grad[i]
                maxScaledGrad = max(maxScaledGrad, abs(precond[i] * grad[i]))
            }
            if (gradNormSq <= 1e-16) {
                converged = true
                break
            }

            var alpha = if (havePrev) {
                var sDotS = 0.0
                var sDotY = 0.0
                for (i in 0 until 4) {
                    val s = (bestRates[i] - prevV[i]) / precond[i]
                    val y = grad[i] - prevGrad[i]
                    sDotS += s * s * precond[i]
                    sDotY += s * y * precond[i]
                }
                if (sDotY > 1e-12 && sDotS > 1e-16) sDotS / sDotY else 0.5 / max(maxScaledGrad, 1e-6)
            } else {
                0.5 / max(maxScaledGrad, 1e-6)
            }
            alpha = if (alpha.isFinite()) alpha.coerceIn(1e-8, 1e3) else 1e-3

            var acceptedThisIteration = false
            for (backtrack in 0 until 10) {
                if (isTimedOut(startNano)) {
                    timedOut = true
                    break@optimize
                }
                for (i in 0 until 4) {
                    trial[i] = bestRates[i] - alpha * precond[i] * grad[i]
                }
                project(trial, projected, upper, scheduled, exposureRoom, lgs)
                var directionalDerivative = 0.0
                var maxStep = 0.0
                for (i in 0 until 4) {
                    val d = projected[i] - bestRates[i]
                    directionalDerivative += grad[i] * d
                    maxStep = max(maxStep, abs(d))
                }
                if (maxStep <= 1e-6) {
                    converged = true
                    break
                }
                if (directionalDerivative >= -1e-12) {
                    converged = true
                    break
                }
                val trialCost = evaluateCandidate(
                    initialState, params, glucoseFluxCorrectionMmolPerMin,
                    trajectory, projected, previousRate, constraints, targetGlucoseMmolL, targetHighMmolL, workPred,
                    effectiveFcTau, uamUpperWeightMult, uamHyperZoneShift, uamFallingBoost,
                    isfMgdlPerU, clampedPersistentFlux
                )
                if (trialCost.isFinite() && trialCost <= bestCost + 1e-4 * directionalDerivative) {
                    bestRates.copyInto(prevV)
                    grad.copyInto(prevGrad)
                    havePrev = true
                    projected.copyInto(bestRates)
                    workPred.copyInto(bestPred)
                    bestCost = trialCost
                    acceptedThisIteration = true
                    if (maxStep <= 1e-4) converged = true
                    break
                }
                alpha *= 0.5
                if (alpha < 1e-9) break
            }

            iterations++
            if (timedOut) break
            if (converged) break
            if (!acceptedThisIteration) break
        }

        if (timedOut) {
            return fallbackResult(
                initialState, params, glucoseFluxCorrectionMmolPerMin,
                constraints, "TIMEOUT", elapsedMs(startNano), safetyGlucoseMmolL
            )
        }

        var bestMinPredicted = Double.POSITIVE_INFINITY
        for (g in bestPred) {
            if (g < bestMinPredicted) bestMinPredicted = g
        }
        // When clearly hyperglycaemic, do not let hypothetical future above-basal blocks (v2, v3)
        // at t = 30..240 min falsely trigger HYPO_SUSPEND on THIS cycle's immediate SMB: evaluate the
        // safety floor of the committed (v0, v1) command with scheduled-capped future blocks.
        if (bestMinPredicted < config.smbMinPredictedGlucoseMmolL &&
            currentGlucose > config.smbMinGlucoseMmolL + 1.0
        ) {
            val tailCap = if (currentGlucose >= 11.5) 0.0 else scheduled
            if (bestRates[2] > tailCap + 1e-6 || bestRates[3] > tailCap + 1e-6) {
                if (conservativeWorkPred.size != steps) conservativeWorkPred = DoubleArray(steps)
                conservativeRates[0] = bestRates[0]
                conservativeRates[1] = bestRates[1]
                conservativeRates[2] = min(bestRates[2], tailCap)
                conservativeRates[3] = min(bestRates[3], tailCap)
                if (rollout(
                        initialState,
                        params,
                        glucoseFluxCorrectionMmolPerMin,
                        conservativeRates,
                        conservativeWorkPred,
                        effectiveFcTau,
                        clampedPersistentFlux
                    )
                ) {
                    var committedMin = Double.POSITIVE_INFINITY
                    for (g in conservativeWorkPred) {
                        if (g < committedMin) committedMin = g
                    }
                    if (committedMin.isFinite()) {
                        bestMinPredicted = max(bestMinPredicted, committedMin)
                    }
                }
            }
        }
        if (uamRising) {
            if (conservativeWorkPred.size != steps) conservativeWorkPred = DoubleArray(steps)
            val guardTau = max(config.fcPredictionTauMinutes, 0.55 * effectiveFcTau)
            val activeGuardSevere = if (currentGlucose >= 11.5) 3.50 else CONSERVATIVE_GUARD_SEVERE_MMOL_L
            // Zero-temp tail (v2=0, v3=0) tests safety of THIS cycle's committed (v0, v1) command
            // without assuming future cycles blindly keep pumping high basal if the meal ends early.
            conservativeRates[0] = bestRates[0]
            conservativeRates[1] = bestRates[1]
            conservativeRates[2] = 0.0
            conservativeRates[3] = 0.0
            if (rollout(initialState, params, conservativeFluxMmolPerMin, conservativeRates, conservativeWorkPred, guardTau)) {
                var guardMin = Double.POSITIVE_INFINITY
                for (g in conservativeWorkPred) {
                    if (g < guardMin) guardMin = g
                }
                if (guardMin < activeGuardSevere) {
                    bestMinPredicted = min(bestMinPredicted, guardMin)
                }
            }
        }
        if (announcedGuardActive) {
            val guardState = announcedGuardInitialState
            if (guardState != null) {
                if (conservativeWorkPred.size != steps) conservativeWorkPred = DoubleArray(steps)
                conservativeRates[0] = bestRates[0]
                conservativeRates[1] = bestRates[1]
                conservativeRates[2] = 0.0
                conservativeRates[3] = 0.0
                if (rollout(guardState, params, announcedGuardFlux, conservativeRates, conservativeWorkPred, effectiveFcTau)) {
                    var guardMin = Double.POSITIVE_INFINITY
                    for (g in conservativeWorkPred) {
                        if (g < guardMin) guardMin = g
                    }
                    if (guardMin < ANNOUNCED_GUARD_SEVERE_MMOL_L) {
                        bestMinPredicted = min(bestMinPredicted, guardMin)
                    }
                }
            }
        }
        val result = MpcSolveResult(
            optimalBlockRatesUph = bestRates.copyOf(),
            predictedPlasmaMmol = bestPred.copyOf(),
            minPredictedPlasmaMmol = bestMinPredicted,
            finalPredictedPlasmaMmol = bestPred[steps - 1],
            cost = bestCost,
            iterations = iterations,
            elapsedMs = elapsedMs(startNano),
            converged = converged && !timedOut,
            usedFallback = false,
            fallbackReason = null
        )
        lastOptimalBlockRates = result.optimalBlockRatesUph.copyOf()
        return result
    }

    private fun evaluateCandidate(
        initialState: HovorkaState,
        params: HovorkaParameters,
        glucoseFluxCorrectionMmolPerMin: Double,
        trajectory: DoubleArray,
        rates: DoubleArray,
        previousRateUph: Double,
        constraints: MpcConstraints,
        targetGlucoseMmolL: Double,
        targetHighMmolL: Double,
        predictionOut: DoubleArray,
        fcPredictionTauMinutes: Double = config.fcPredictionTauMinutes,
        upperWeightMultiplier: Double = 1.0,
        hyperZoneShiftMmolL: Double = 0.0,
        fallingAttenuationBoost: Double = 0.0,
        isfMgdlPerU: Double = 36.0,
        persistentPositiveFluxMmolPerMin: Double = 0.0
    ): Double {
        if (!rollout(
                initialState,
                params,
                glucoseFluxCorrectionMmolPerMin,
                rates,
                predictionOut,
                fcPredictionTauMinutes,
                persistentPositiveFluxMmolPerMin
            )
        ) {
            return Double.NaN
        }
        var cost = TargetTrajectory.evaluateCost(
            predictedPlasmaMmol = predictionOut,
            targetTrajectoryMmol = trajectory,
            blockRatesUph = rates,
            previousRateUph = previousRateUph,
            scheduledBasalUph = constraints.scheduledBasalUph,
            currentAppIobUnits = constraints.currentAppIobUnits,
            targetHighMmolL = targetHighMmolL,
            config = config,
            steadyTargetMmolL = targetGlucoseMmolL,
            upperWeightMultiplier = upperWeightMultiplier,
            hyperZoneShiftMmolL = hyperZoneShiftMmolL,
            fallingAttenuationBoost = fallingAttenuationBoost,
            isfMgdlPerU = isfMgdlPerU
        )
        // Dual-trajectory UAM hypo guard: evaluate hypoglycaemia barriers for THIS cycle's committed
        // (v0, v1) command with zero-temp tail (v2=0, v3=0) under fast-gut decay (0.55 * tau),
        // matching receding-horizon suspension capability if an unannounced meal finishes early.
        if (cost.isFinite() && fcPredictionTauMinutes > config.fcPredictionTauMinutes + 1e-6) {
            if (conservativeWorkPred.size != predictionOut.size) {
                conservativeWorkPred = DoubleArray(predictionOut.size)
            }
            val conservativeFlux = min(glucoseFluxCorrectionMmolPerMin, CONSERVATIVE_GUARD_FC_PER_KG * params.bwKg)
            val guardTau = max(config.fcPredictionTauMinutes, 0.55 * fcPredictionTauMinutes)
            conservativeRates[0] = rates[0]
            conservativeRates[1] = rates[1]
            conservativeRates[2] = 0.0
            conservativeRates[3] = 0.0
            if (rollout(initialState, params, conservativeFlux, conservativeRates, conservativeWorkPred, guardTau)) {
                val initG = initialState.plasmaGlucoseMmol(params)
                val guardFloor = if (initG >= 11.5) 3.70 else CONSERVATIVE_GUARD_FLOOR_MMOL_L
                val guardSevere = if (initG >= 11.5) 3.50 else CONSERVATIVE_GUARD_SEVERE_MMOL_L
                for (g in conservativeWorkPred) {
                    if (g < guardFloor) {
                        val d = guardFloor - g
                        cost += config.weightHypoFloor * d * d
                    }
                    if (g < guardSevere) {
                        val d = guardSevere - g
                        cost += config.weightSevereHypo * d * d
                    }
                }
            }
        }
        if (cost.isFinite() && announcedGuardActive) {
            val guardState = announcedGuardInitialState
            if (guardState != null) {
                if (conservativeWorkPred.size != predictionOut.size) {
                    conservativeWorkPred = DoubleArray(predictionOut.size)
                }
                conservativeRates[0] = rates[0]
                conservativeRates[1] = rates[1]
                conservativeRates[2] = 0.0
                conservativeRates[3] = 0.0
                if (rollout(guardState, params, announcedGuardFlux, conservativeRates, conservativeWorkPred, fcPredictionTauMinutes)) {
                    for (g in conservativeWorkPred) {
                        if (g < ANNOUNCED_GUARD_FLOOR_MMOL_L) {
                            val d = ANNOUNCED_GUARD_FLOOR_MMOL_L - g
                            cost += config.weightHypoFloor * d * d
                        }
                        if (g < ANNOUNCED_GUARD_SEVERE_MMOL_L) {
                            val d = ANNOUNCED_GUARD_SEVERE_MMOL_L - g
                            cost += config.weightSevereHypo * d * d
                        }
                    }
                }
            }
        }
        return if (cost.isFinite()) cost else Double.NaN
    }

    private fun rollout(
        initialState: HovorkaState,
        params: HovorkaParameters,
        glucoseFluxCorrectionMmolPerMin: Double,
        rates: DoubleArray,
        predictionOut: DoubleArray,
        fcPredictionTauMinutes: Double = config.fcPredictionTauMinutes,
        persistentPositiveFluxMmolPerMin: Double = 0.0
    ): Boolean {
        initialState.toDoubleArray(rolloutState)
        val stepMinutes = config.stepMinutes.toDouble()
        val effectiveTau = if (glucoseFluxCorrectionMmolPerMin < 0.0) {
            max(fcPredictionTauMinutes, config.negativeFcPredictionTauMinutes)
        } else {
            fcPredictionTauMinutes
        }
        val fastDecay = exp(-stepMinutes / effectiveTau)
        var persistentFlux = if (glucoseFluxCorrectionMmolPerMin > 0.0 && persistentPositiveFluxMmolPerMin > 0.0) {
            min(glucoseFluxCorrectionMmolPerMin, persistentPositiveFluxMmolPerMin)
        } else {
            0.0
        }
        var transientFlux = glucoseFluxCorrectionMmolPerMin - persistentFlux
        val slowTau = max(effectiveTau, config.persistentFcPredictionTauMinutes)
        val slowDecay = exp(-stepMinutes / slowTau)
        for (k in predictionOut.indices) {
            val rate = when {
                k == 0 -> rates[0]
                k < 6 -> rates[1]
                k < 18 -> rates[2]
                else -> rates[3]
            }
            val flux = transientFlux + persistentFlux
            if (!rate.isFinite() || !flux.isFinite()) return false
            try {
                HovorkaIntegrator.stepInPlace(
                    state = rolloutState,
                    params = params,
                    durationMinutes = stepMinutes,
                    uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(rate),
                    glucoseFluxCorrectionMmolPerMin = flux,
                    subSteps = config.rk4SubStepsPerCycle,
                    scratch = scratch
                )
            } catch (e: RuntimeException) {
                return false
            }
            val g = rolloutState[HovorkaState.IDX_Q1] / params.vGL
            if (!g.isFinite()) return false
            predictionOut[k] = g
            transientFlux *= fastDecay
            persistentFlux *= slowDecay
        }
        return true
    }

    private fun project(
        source: DoubleArray,
        destination: DoubleArray,
        upper: DoubleArray,
        scheduled: Double,
        exposureRoom: Double,
        lgs: Boolean
    ) {
        for (i in 0 until 4) {
            val cap = max(0.0, upper[i])
            destination[i] = if (source[i].isFinite()) source[i].coerceIn(0.0, cap) else 0.0
        }
        if (lgs) return
        val base = max(0.0, scheduled)
        val e0 = max(0.0, destination[0] - scheduled)
        val e1 = max(0.0, destination[1] - scheduled)
        val w0 = config.stepMinutes / 60.0
        val w1 = 5.0 * config.stepMinutes / 60.0
        val exposure = w0 * e0 + w1 * e1
        if (exposure > exposureRoom + 1e-12 && exposure > 0.0) {
            val scale = max(0.0, exposureRoom) / exposure
            if (destination[0] > scheduled) {
                destination[0] = (base + e0 * scale).coerceIn(0.0, max(0.0, upper[0]))
            }
            if (destination[1] > scheduled) {
                destination[1] = (base + e1 * scale).coerceIn(0.0, max(0.0, upper[1]))
            }
        }
    }

    private fun fallbackResult(
        initialState: HovorkaState,
        params: HovorkaParameters,
        glucoseFluxCorrectionMmolPerMin: Double,
        constraints: MpcConstraints,
        reason: String,
        elapsedMs: Double,
        safetyGlucoseMmolL: Double? = null
    ): MpcSolveResult {
        val steps = config.predictionSteps.coerceAtLeast(1)
        val predictions = DoubleArray(steps)
        val estimatedGlucose = if (initialState.allFinite()) {
            val g = initialState.plasmaGlucoseMmol(params)
            if (g.isFinite()) g else Double.NaN
        } else {
            Double.NaN
        }
        val currentGlucose = when {
            estimatedGlucose.isFinite() && safetyGlucoseMmolL != null && safetyGlucoseMmolL.isFinite() ->
                min(estimatedGlucose, safetyGlucoseMmolL)
            safetyGlucoseMmolL != null && safetyGlucoseMmolL.isFinite() -> safetyGlucoseMmolL
            else -> estimatedGlucose
        }
        var rate = 0.0
        var rolledOut = false
        val maxSafe = AapsActuationMapper.maxSafeBasalUph(constraints)
        val currentUsable = currentGlucose.isFinite() &&
            maxSafe.isFinite() &&
            constraints.scheduledBasalUph.isFinite() &&
            config.fallbackSuspendGlucoseMmolL.isFinite()
        val modelUsable = initialState.allFinite() &&
            params.vGL.isFinite() && params.vGL > 0.0 &&
            params.aG.isFinite() && params.aG > 0.0 &&
            glucoseFluxCorrectionMmolPerMin.isFinite() &&
            config.predictionSteps > 0 &&
            config.stepMinutes > 0 &&
            config.rk4SubStepsPerCycle > 0 &&
            config.fcPredictionTauMinutes.isFinite() && config.fcPredictionTauMinutes > 0.0 &&
            config.negativeFcPredictionTauMinutes.isFinite() && config.negativeFcPredictionTauMinutes > 0.0 &&
            config.persistentFcPredictionTauMinutes.isFinite() && config.persistentFcPredictionTauMinutes > 0.0

        if (currentUsable) {
            if (currentGlucose <= config.fallbackSuspendGlucoseMmolL) {
                rate = 0.0
            } else {
                val proposed = max(0.0, min(constraints.scheduledBasalUph, maxSafe))
                if (modelUsable) {
                    val rates = doubleArrayOf(proposed, proposed, proposed, proposed)
                    rolledOut = rollout(initialState, params, glucoseFluxCorrectionMmolPerMin, rates, predictions)
                    if (rolledOut) {
                        var minPredicted = Double.POSITIVE_INFINITY
                        for (g in predictions) {
                            if (g < minPredicted) minPredicted = g
                        }
                        rate = if (minPredicted <= config.fallbackSuspendGlucoseMmolL) 0.0 else proposed
                    } else {
                        rate = proposed
                    }
                } else {
                    rate = proposed
                }
            }
        }
        if (!rolledOut) {
            val fill = if (currentGlucose.isFinite()) currentGlucose else 0.0
            predictions.fill(fill)
        }
        var minPredicted = Double.POSITIVE_INFINITY
        for (g in predictions) {
            if (g < minPredicted) minPredicted = g
        }
        val safeRate = if (rate.isFinite()) max(0.0, rate) else 0.0
        return MpcSolveResult(
            optimalBlockRatesUph = doubleArrayOf(safeRate, safeRate, safeRate, safeRate),
            predictedPlasmaMmol = predictions,
            minPredictedPlasmaMmol = if (minPredicted.isFinite()) minPredicted else 0.0,
            finalPredictedPlasmaMmol = predictions[steps - 1],
            cost = 0.0,
            iterations = 0,
            elapsedMs = if (elapsedMs.isFinite()) max(0.0, elapsedMs) else 0.0,
            converged = false,
            usedFallback = true,
            fallbackReason = reason
        )
    }

    private fun isInputFinite(
        initialState: HovorkaState,
        params: HovorkaParameters,
        glucoseFluxCorrectionMmolPerMin: Double,
        targetGlucoseMmolL: Double,
        targetHighMmolL: Double,
        isfMgdlPerU: Double,
        carbRatioGPerU: Double,
        constraints: MpcConstraints
    ): Boolean {
        if (!initialState.allFinite()) return false
        if (!glucoseFluxCorrectionMmolPerMin.isFinite()) return false
        if (!targetGlucoseMmolL.isFinite() || !targetHighMmolL.isFinite()) return false
        if (!isfMgdlPerU.isFinite() || !carbRatioGPerU.isFinite()) return false
        if (!params.vGL.isFinite() || params.vGL <= 0.0 || !params.aG.isFinite() || params.aG <= 0.0) return false
        val c = constraints
        if (!c.scheduledBasalUph.isFinite() ||
            !c.maxBasalUph.isFinite() ||
            !c.maxDailyBasalUph.isFinite() ||
            !c.maxDailySafetyMultiplier.isFinite() ||
            !c.currentBasalSafetyMultiplier.isFinite() ||
            !c.maxBolusUnits.isFinite() ||
            !c.maxIobUnits.isFinite() ||
            !c.currentAppIobUnits.isFinite() ||
            !c.basalStepUph.isFinite() ||
            !c.bolusStepUnits.isFinite() ||
            !c.currentTempRateUph.isFinite()
        ) {
            return false
        }
        return true
    }

    private fun isConfigUsable(): Boolean {
        val cfg = config
        if (cfg.predictionSteps <= 0 || cfg.stepMinutes <= 0 || cfg.rk4SubStepsPerCycle <= 0) return false
        val values = doubleArrayOf(
            cfg.kAgr, cfg.weightAboveTarget, cfg.weightBelowTarget,
            cfg.hypoFloorMmolL, cfg.weightHypoFloor,
            cfg.severeHypoFloorMmolL, cfg.weightSevereHypo,
            cfg.fallbackSuspendGlucoseMmolL, cfg.smbMinGlucoseMmolL,
            cfg.smbMinPredictedGlucoseMmolL, cfg.smbDoseFraction,
            cfg.fcPredictionTauMinutes, cfg.negativeFcPredictionTauMinutes,
            cfg.persistentFcPredictionTauMinutes,
            cfg.rocFallingAttenuation, cfg.lowIobHyperBoost, cfg.stickyHyperBoost
        )
        for (v in values) {
            if (!v.isFinite()) return false
        }
        if (cfg.fcPredictionTauMinutes <= 0.0 ||
            cfg.negativeFcPredictionTauMinutes <= 0.0 ||
            cfg.persistentFcPredictionTauMinutes <= 0.0
        ) return false
        if (cfg.maxIterations < 0) return false
        return true
    }

    private fun isTimedOut(startNano: Long): Boolean {
        if (config.maxWallClockMs <= 0L) return true
        val elapsed = (nanoTimeProvider() - startNano).toDouble() / 1_000_000.0
        return elapsed >= config.maxWallClockMs.toDouble()
    }

    private fun elapsedMs(startNano: Long): Double {
        val elapsed = (nanoTimeProvider() - startNano).toDouble() / 1_000_000.0
        return if (elapsed.isFinite()) max(0.0, elapsed) else 0.0
    }

    private companion object {
        const val REFERENCE_KA1_PER_MIN = 0.006
        const val CONSERVATIVE_GUARD_FC_PER_KG = 0.036
        const val CONSERVATIVE_GUARD_FLOOR_MMOL_L = 4.25
        const val CONSERVATIVE_GUARD_SEVERE_MMOL_L = 4.05
        const val ANNOUNCED_GUARD_MIN_GUT_MMOL = 5.0
        const val ANNOUNCED_GUARD_MIN_IOB_U = 1.5
        const val ANNOUNCED_GUARD_MIN_IOB_DROP_MGDL = 45.0
        const val ANNOUNCED_GUARD_NEG_FC_PER_KG = 0.001
        const val ANNOUNCED_GUARD_MAX_BG_MMOL_L = 8.5
        const val ANNOUNCED_GUARD_PRERISE_BG_MMOL_L = 7.2
        const val ANNOUNCED_GUARD_BASE_CARB_SCALE = 0.50
        const val ANNOUNCED_GUARD_FLOOR_MMOL_L = 4.35
        const val ANNOUNCED_GUARD_SEVERE_MMOL_L = 3.95
    }
}
