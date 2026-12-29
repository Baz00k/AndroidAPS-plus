package app.aaps.plus.closedloop.core.model

import app.aaps.plus.closedloop.core.HovorkaUnits
import kotlin.math.sqrt

object HovorkaPersonalization {

    private const val REFERENCE_TDD_PER_KG: Double = 0.60
    private const val MIN_SENSITIVITY_SCALE: Double = 0.15
    private const val MAX_SENSITIVITY_SCALE: Double = 5.0

    private const val POPULATION_S_IT: Double = 18.41e-4
    private const val POPULATION_S_ID: Double = 5.05e-4
    private const val POPULATION_S_IE: Double = 0.019
    private const val POPULATION_EGP0: Double = 0.0169
    private const val POPULATION_VG_PER_KG: Double = 0.15
    private const val MIN_VG_PER_KG: Double = 0.095
    private const val MAX_VG_PER_KG: Double = 0.1875
    private const val MIN_EGP0: Double = 0.008
    private const val MAX_EGP0: Double = 0.022
    private const val PREFERRED_MIN_EGP0: Double = 0.011
    private const val PREFERRED_MAX_EGP0: Double = 0.021
    private const val MIN_AG: Double = 0.70
    private const val MAX_AG: Double = 0.88

    private const val FREE_FALL_STEP_MINUTES: Double = 5.0
    private const val FREE_FALL_STEPS: Int = 108
    private const val MEAL_BALANCE_GRAMS: Double = 50.0
    private const val MEAL_BALANCE_STEPS: Int = 84

    fun mapInsulinFormulation(formulation: InsulinFormulation): MappedInsulinKinetics {
        require(formulation.peakMinutes > 0) { "peakMinutes must be > 0: ${formulation.peakMinutes}" }
        require(formulation.diaHours.isFinite() && formulation.diaHours > 0.0) {
            "diaHours must be finite > 0: ${formulation.diaHours}"
        }
        val tMaxI = (55.0 * formulation.peakMinutes / 75.0).coerceIn(25.0, 95.0)
        val tailScale = (6.0 / formulation.diaHours.coerceIn(3.0, 12.0)).coerceIn(0.60, 1.35)
        val sqrtTail = sqrt(tailScale)
        return MappedInsulinKinetics(
            tMaxIMin = tMaxI,
            kA1PerMin = 0.006 * tailScale,
            kA2PerMin = 0.06 * sqrtTail,
            kA3PerMin = 0.03 * sqrtTail
        )
    }

    fun boundTdd(
        configuredTddUnits: Double,
        scheduledBasalUph: Double,
        carbRatioGPerU: Double,
        isfMgdlPerU: Double
    ): Pair<Double, Boolean> {
        require(configuredTddUnits.isFinite()) { "configuredTddUnits must be finite: $configuredTddUnits" }
        require(scheduledBasalUph.isFinite() && scheduledBasalUph >= 0.0) {
            "scheduledBasalUph must be finite >= 0: $scheduledBasalUph"
        }
        require(carbRatioGPerU.isFinite() && carbRatioGPerU > 0.0) {
            "carbRatioGPerU must be finite > 0: $carbRatioGPerU"
        }
        require(isfMgdlPerU.isFinite() && isfMgdlPerU > 0.0) {
            "isfMgdlPerU must be finite > 0: $isfMgdlPerU"
        }
        val profileBasalCarbsTdd = 24.0 * scheduledBasalUph + 180.0 / carbRatioGPerU
        val isfTdd = 1800.0 / isfMgdlPerU
        val cap = (1.25 * maxOf(profileBasalCarbsTdd, isfTdd))
            .coerceIn(HovorkaParameters.MIN_TDD_UNITS, HovorkaParameters.MAX_TDD_UNITS)
        val floor = (0.5 * minOf(profileBasalCarbsTdd, isfTdd))
            .coerceIn(HovorkaParameters.MIN_TDD_UNITS, HovorkaParameters.MAX_TDD_UNITS)
        val effective = configuredTddUnits.coerceIn(floor, cap)
        return effective to (effective != configuredTddUnits)
    }

    fun personalize(input: SubjectPersonalizationInput): PersonalizedHovorkaPrior {
        require(input.bodyWeightKg.isFinite()) { "bodyWeightKg must be finite: ${input.bodyWeightKg}" }
        require(input.targetGlucoseMgdl.isFinite() && input.targetGlucoseMgdl > 0.0) {
            "targetGlucoseMgdl must be finite > 0: ${input.targetGlucoseMgdl}"
        }
        val bodyWeightKg = input.bodyWeightKg.coerceIn(HovorkaParameters.MIN_BW_KG, HovorkaParameters.MAX_BW_KG)
        val targetMmol = HovorkaUnits.mgdlToMmol(input.targetGlucoseMgdl)
        val (effectiveTdd, tddWasClamped) = boundTdd(
            configuredTddUnits = input.configuredTddUnits,
            scheduledBasalUph = input.scheduledBasalUph,
            carbRatioGPerU = input.carbRatioGPerU,
            isfMgdlPerU = input.isfMgdlPerU
        )
        val kinetics = mapInsulinFormulation(input.insulinFormulation)

        val referenceParams = HovorkaParameters(
            bwKg = bodyWeightKg,
            tMaxIMin = kinetics.tMaxIMin,
            kA1PerMin = kinetics.kA1PerMin,
            kA2PerMin = kinetics.kA2PerMin,
            kA3PerMin = kinetics.kA3PerMin,
            sItPerMinPerMuL = POPULATION_S_IT,
            sIdPerMinPerMuL = POPULATION_S_ID,
            sIePerMuL = POPULATION_S_IE,
            vGPerKgL = POPULATION_VG_PER_KG,
            egp0PerKgMmolPerMin = POPULATION_EGP0
        )

        val tddScale = (REFERENCE_TDD_PER_KG / (effectiveTdd / bodyWeightKg))
            .coerceIn(MIN_SENSITIVITY_SCALE, MAX_SENSITIVITY_SCALE)

        fun fitBasalAndIsf(baseRef: HovorkaParameters): HovorkaParameters {
            var alignedScale = tddScale
            val minAligned = maxOf(MIN_SENSITIVITY_SCALE, tddScale * 0.30)
            val maxAligned = minOf(MAX_SENSITIVITY_SCALE, tddScale * 3.0)
            repeat(6) {
                val reqEgp = requiredEgp0PerKg(alignedScale, baseRef, targetMmol, input.scheduledBasalUph)
                    .coerceIn(PREFERRED_MIN_EGP0, PREFERRED_MAX_EGP0)
                val candidate = baseRef.withSensitivityScale(alignedScale).copy(egp0PerKgMmolPerMin = reqEgp)
                val modelDrop = oneUnitFreeFallDropMgdl(candidate, targetMmol, input.isfMgdlPerU)
                val ratio = input.isfMgdlPerU / maxOf(modelDrop, 1e-6)
                val step = sqrt(ratio).coerceIn(0.65, 1.55)
                alignedScale = (alignedScale * step).coerceIn(minAligned, maxAligned)
            }
            val requiredEgp = requiredEgp0PerKg(alignedScale, baseRef, targetMmol, input.scheduledBasalUph)
            val finalScale: Double
            val egp0: Double
            when {
                requiredEgp in MIN_EGP0..MAX_EGP0 -> {
                    finalScale = alignedScale
                    egp0 = requiredEgp
                }
                requiredEgp > MAX_EGP0 -> {
                    finalScale = solveSensitivityScaleForEgp(
                        referenceParams = baseRef,
                        targetMmol = targetMmol,
                        basalUph = input.scheduledBasalUph,
                        targetEgp = MAX_EGP0,
                        lowScale = 1e-4,
                        highScale = alignedScale
                    )
                    egp0 = MAX_EGP0
                }
                else -> {
                    if (input.scheduledBasalUph <= 0.0) {
                        finalScale = alignedScale
                        egp0 = MIN_EGP0
                    } else {
                        val insulin = HovorkaUnits.uPerHourToMuPerMin(input.scheduledBasalUph) /
                            (baseRef.kEPerMin * baseRef.vIL)
                        val maxScale = maxOf(alignedScale, (1.0 / (baseRef.sIePerMuL * insulin)) * (1.0 - 1e-12))
                        finalScale = solveSensitivityScaleForEgp(
                            referenceParams = baseRef,
                            targetMmol = targetMmol,
                            basalUph = input.scheduledBasalUph,
                            targetEgp = MIN_EGP0,
                            lowScale = alignedScale,
                            highScale = maxScale
                        )
                        egp0 = MIN_EGP0
                    }
                }
            }
            return baseRef.withSensitivityScale(finalScale).copy(egp0PerKgMmolPerMin = egp0)
        }

        // First align fasting basal and 1-U ISF; then align meal bioavailability A_G (and bisect V_G if A_G
        // saturates) so 50 g CHO paired with 50/IC U returns near target instead of falsely predicting hypo
        // or under-predicting postprandial excursions on low-V_G/kg or high-(ISF/IC) subjects.
        var effectiveParams = fitBasalAndIsf(referenceParams)
        var fittedAg = fitAgForMealBalance(effectiveParams, targetMmol, input.carbRatioGPerU)
        if (fittedAg >= MAX_AG - 1e-4 || fittedAg <= MIN_AG + 1e-4) {
            val residualAtDefault = postMealEndGlucoseMmol(
                effectiveParams.copy(aG = fittedAg),
                targetMmol,
                input.carbRatioGPerU
            ) - targetMmol
            if (residualAtDefault < -0.35) {
                var loVg = MIN_VG_PER_KG
                var hiVg = POPULATION_VG_PER_KG
                var bestParams = effectiveParams
                var bestAg = fittedAg
                var bestAbsErr = kotlin.math.abs(residualAtDefault)
                repeat(5) {
                    val midVg = 0.5 * (loVg + hiVg)
                    val candParams = fitBasalAndIsf(referenceParams.copy(vGPerKgL = midVg))
                    val err = postMealEndGlucoseMmol(
                        candParams.copy(aG = MAX_AG),
                        targetMmol,
                        input.carbRatioGPerU
                    ) - targetMmol
                    if (kotlin.math.abs(err) < bestAbsErr) {
                        bestAbsErr = kotlin.math.abs(err)
                        bestParams = candParams
                        bestAg = MAX_AG
                    }
                    // Smaller V_G raises post-meal glucose; larger V_G lowers it.
                    if (err < 0.0) hiVg = midVg else loVg = midVg
                }
                effectiveParams = bestParams
                fittedAg = fitAgForMealBalance(effectiveParams, targetMmol, input.carbRatioGPerU)
                if (kotlin.math.abs(
                        postMealEndGlucoseMmol(effectiveParams.copy(aG = fittedAg), targetMmol, input.carbRatioGPerU) - targetMmol
                    ) > bestAbsErr
                ) {
                    fittedAg = bestAg
                }
            } else if (residualAtDefault > 0.35) {
                val adjustedVg = (POPULATION_VG_PER_KG * 1.25).coerceIn(MIN_VG_PER_KG, MAX_VG_PER_KG)
                effectiveParams = fitBasalAndIsf(referenceParams.copy(vGPerKgL = adjustedVg))
                fittedAg = fitAgForMealBalance(effectiveParams, targetMmol, input.carbRatioGPerU)
            }
        }
        effectiveParams = effectiveParams.copy(aG = fittedAg)
        val steadyState = HovorkaSteadyStateSolver.solveForTargetGlucose(effectiveParams, targetMmol)
        return PersonalizedHovorkaPrior(
            baseParameters = effectiveParams,
            effectiveTddUnits = effectiveTdd,
            tddWasClamped = tddWasClamped,
            fastingSteadyState = steadyState
        )
    }

    private fun HovorkaParameters.withSensitivityScale(scale: Double): HovorkaParameters = copy(
        sItPerMinPerMuL = POPULATION_S_IT * scale,
        sIdPerMinPerMuL = POPULATION_S_ID * scale,
        sIePerMuL = POPULATION_S_IE * scale
    )

    private fun requiredEgp0PerKg(
        scale: Double,
        params: HovorkaParameters,
        targetMmol: Double,
        basalUph: Double
    ): Double {
        val insulin = HovorkaUnits.uPerHourToMuPerMin(basalUph) / (params.kEPerMin * params.vIL)
        val x1 = scale * params.sItPerMinPerMuL * insulin
        val x2 = scale * params.sIdPerMinPerMuL * insulin
        val x3 = scale * params.sIePerMuL * insulin
        val q1 = params.vGL * targetMmol
        val q2 = x1 * q1 / (params.k12PerMin + x2)
        val disposal = x1 * q1 - params.k12PerMin * q2
        val fixedFlux = HovorkaModel.insulinIndependentFlux(targetMmol, params) +
            HovorkaModel.renalClearance(targetMmol, params)
        val egpFactor = 1.0 - x3
        if (egpFactor <= 0.0) return Double.POSITIVE_INFINITY
        return (fixedFlux + disposal) / (params.bwKg * egpFactor)
    }

    private fun solveSensitivityScaleForEgp(
        referenceParams: HovorkaParameters,
        targetMmol: Double,
        basalUph: Double,
        targetEgp: Double,
        lowScale: Double,
        highScale: Double
    ): Double {
        var low = lowScale
        var high = highScale
        var iterations = 0
        while (iterations < 200) {
            val mid = 0.5 * (low + high)
            if (mid == low || mid == high) break
            val required = requiredEgp0PerKg(mid, referenceParams, targetMmol, basalUph)
            if (required < targetEgp) low = mid else high = mid
            iterations++
        }
        return 0.5 * (low + high)
    }

    // Control-subtracted free-fall drop scaled so high-ISF lean subjects stay above the 4.5 mmol/L
    // F01c-floor compression zone and below the renal threshold.
    private fun oneUnitFreeFallDropMgdl(
        params: HovorkaParameters,
        targetMmol: Double,
        targetIsfMgdlPerU: Double
    ): Double {
        val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
        val basal = steady.basalMuPerMin
        val startMmol = minOf(params.renalThresholdMmolL - 0.3, maxOf(targetMmol + 2.5, 8.5))
        val probeUnits = (45.0 / maxOf(1.0, targetIsfMgdlPerU)).coerceIn(0.10, 1.0)
        val initCtrl = HovorkaSteadyStateSolver.solveEquilibriumForBasalAndGlucose(params, steady.basalUph, startMmol)
            .toDoubleArray()
        val initTreated = initCtrl.copyOf()
        initTreated[HovorkaState.IDX_S1] += HovorkaUnits.bolusUnitsToMu(probeUnits)
        val scratch = Rk4Scratch()
        var maxDropMmol = 0.0
        repeat(FREE_FALL_STEPS) {
            HovorkaIntegrator.stepInPlace(initCtrl, params, FREE_FALL_STEP_MINUTES, basal, 0.0, 1, scratch)
            HovorkaIntegrator.stepInPlace(initTreated, params, FREE_FALL_STEP_MINUTES, basal, 0.0, 1, scratch)
            val diff = (initCtrl[HovorkaState.IDX_Q1] - initTreated[HovorkaState.IDX_Q1]) / params.vGL
            if (diff > maxDropMmol) maxDropMmol = diff
        }
        return (maxDropMmol * HovorkaUnits.MMOLL_TO_MGDL) / probeUnits
    }

    private fun postMealEndGlucoseMmol(params: HovorkaParameters, targetMmol: Double, carbRatioGPerU: Double): Double {
        val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
        val basal = steady.basalMuPerMin
        val y = steady.state.toDoubleArray()
        y[HovorkaState.IDX_S1] += HovorkaUnits.bolusUnitsToMu(MEAL_BALANCE_GRAMS / carbRatioGPerU)
        y[HovorkaState.IDX_D1] += params.aG * HovorkaUnits.gramsToMmol(MEAL_BALANCE_GRAMS)
        val scratch = Rk4Scratch()
        repeat(MEAL_BALANCE_STEPS) {
            HovorkaIntegrator.stepInPlace(y, params, FREE_FALL_STEP_MINUTES, basal, 0.0, 1, scratch)
        }
        return y[HovorkaState.IDX_Q1] / params.vGL
    }

    private fun fitAgForMealBalance(params: HovorkaParameters, targetMmol: Double, carbRatioGPerU: Double): Double {
        val lowEnd = postMealEndGlucoseMmol(params.copy(aG = MIN_AG), targetMmol, carbRatioGPerU)
        if (lowEnd >= targetMmol) return MIN_AG
        val highEnd = postMealEndGlucoseMmol(params.copy(aG = MAX_AG), targetMmol, carbRatioGPerU)
        if (highEnd <= targetMmol) return MAX_AG
        var lo = MIN_AG
        var hi = MAX_AG
        repeat(10) {
            val mid = 0.5 * (lo + hi)
            if (postMealEndGlucoseMmol(params.copy(aG = mid), targetMmol, carbRatioGPerU) < targetMmol) {
                lo = mid
            } else {
                hi = mid
            }
        }
        return 0.5 * (lo + hi)
    }
}
