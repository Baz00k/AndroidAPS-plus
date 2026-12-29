package app.aaps.plus.closedloop.core.mpc

import app.aaps.plus.closedloop.core.HovorkaUnits
import kotlin.math.pow

object TargetTrajectory {

    fun build(
        startGlucoseMmol: Double,
        targetGlucoseMmol: Double,
        steps: Int,
        stepMinutes: Int = 5
    ): DoubleArray {
        if (steps <= 0) return DoubleArray(0)
        val trajectory = DoubleArray(steps)
        var g = startGlucoseMmol
        val stepHours = stepMinutes / 60.0
        val halfTimeFactor = 2.0.pow(-stepMinutes / 15.0)
        for (i in 0 until steps) {
            g = when {
                g > targetGlucoseMmol + 2.0 ->
                    maxOf(targetGlucoseMmol + 2.0, g - 2.0 * stepHours)
                g > targetGlucoseMmol ->
                    maxOf(targetGlucoseMmol, g - 1.0 * stepHours)
                g < targetGlucoseMmol ->
                    targetGlucoseMmol - (targetGlucoseMmol - g) * halfTimeFactor
                else -> targetGlucoseMmol
            }
            trajectory[i] = g
        }
        return trajectory
    }

    fun evaluateCost(
        predictedPlasmaMmol: DoubleArray,
        targetTrajectoryMmol: DoubleArray,
        blockRatesUph: DoubleArray,
        previousRateUph: Double,
        scheduledBasalUph: Double,
        currentAppIobUnits: Double,
        targetHighMmolL: Double,
        config: MpcConfig,
        steadyTargetMmolL: Double = targetTrajectoryMmol.lastOrNull() ?: 6.0,
        upperWeightMultiplier: Double = 1.0,
        hyperZoneShiftMmolL: Double = 0.0,
        fallingAttenuationBoost: Double = 0.0,
        isfMgdlPerU: Double = 36.0
    ): Double {
        var cost = 0.0
        var gPrev = predictedPlasmaMmol.getOrNull(0) ?: 0.0
        val effectiveFallingAttenuation = (config.rocFallingAttenuation + fallingAttenuationBoost).coerceIn(0.0, 0.90)
        val safeIsf = maxOf(1.0, isfMgdlPerU)
        val isfMmolPerU = safeIsf / HovorkaUnits.MMOLL_TO_MGDL
        val iobRefUnits = maxOf(1.5, minOf(55.0 / safeIsf, maxOf(1.5, scheduledBasalUph)))
        val iobDropMmol = maxOf(0.0, currentAppIobUnits) * isfMmolPerU
        for (k in predictedPlasmaMmol.indices) {
            val g = predictedPlasmaMmol[k]
            val rocMmolPer5m = g - gPrev
            gPrev = g
            val ref = targetTrajectoryMmol[k]
            if (g >= steadyTargetMmolL) {
                val rocFactor = if (rocMmolPer5m < 0.0) {
                    1.0 - effectiveFallingAttenuation * ((-rocMmolPer5m) / 0.35).coerceIn(0.0, 1.0)
                } else {
                    1.0
                }
                val lowIobBoost = if (g > targetHighMmolL && rocMmolPer5m >= -0.05 && currentAppIobUnits < iobRefUnits) {
                    1.0 + config.lowIobHyperBoost * (1.0 - (currentAppIobUnits / iobRefUnits).coerceIn(0.0, 1.0))
                } else {
                    1.0
                }
                val stickyDeficitMmol = (g - steadyTargetMmolL) - 0.85 * iobDropMmol
                val stickyHyperBoost = if (g > STICKY_HYPER_THRESHOLD_MMOL_L &&
                    rocMmolPer5m >= -0.02 &&
                    stickyDeficitMmol > 1.0
                ) {
                    1.0 + config.stickyHyperBoost * ((g - STICKY_HYPER_THRESHOLD_MMOL_L) / 3.5).coerceIn(0.0, 1.0)
                } else {
                    1.0
                }
                val errSteady = g - steadyTargetMmolL
                val errRef = maxOf(0.0, g - ref)
                val baseHyperZoneStart = maxOf(targetHighMmolL + 1.2, steadyTargetMmolL + 1.7)
                val hyperZoneStart = maxOf(steadyTargetMmolL + 0.5, baseHyperZoneStart - hyperZoneShiftMmolL)
                val hyperExcess = maxOf(0.0, g - hyperZoneStart)
                // Gentle inside the normal postprandial zone so full wizard boluses are not stacked on;
                // strong above hyperZoneStart (~136 mg/dL) to resolve real hyperglycaemic excursions promptly.
                val highErrSq = 0.15 * errSteady * errSteady +
                    0.25 * errRef * errRef +
                    2.8 * hyperExcess * hyperExcess
                cost += config.weightAboveTarget * upperWeightMultiplier * rocFactor * lowIobBoost * stickyHyperBoost * highErrSq
            } else {
                val errLow = steadyTargetMmolL - g
                cost += config.weightBelowTarget * errLow * errLow
            }
            if (g < config.hypoFloorMmolL) {
                val d = config.hypoFloorMmolL - g
                cost += config.weightHypoFloor * d * d
            }
            if (g < config.severeHypoFloorMmolL) {
                val d = config.severeHypoFloorMmolL - g
                cost += config.weightSevereHypo * d * d
            }
        }

        val v0 = blockRatesUph.getOrElse(0) { 0.0 }
        val v1 = blockRatesUph.getOrElse(1) { v0 }
        val v2 = blockRatesUph.getOrElse(2) { v1 }
        val v3 = blockRatesUph.getOrElse(3) { v2 }
        val invKAgr = 1.0 / config.kAgr.coerceAtLeast(1e-4)
        // Normalise control-move regularisation above 1.5 U/h scheduled basal so high-TDD resistant
        // subjects are not over-penalised per unit of glycaemic correction while keeping standard adults unchanged.
        val rateRef = maxOf(1.0, scheduledBasalUph / 1.5)
        val invRateRef = 1.0 / rateRef
        // Penalise Block 0 excess in insulin mass [U] rather than (U/h)^2 so 5-min SMB bursts are not over-penalised 144x.
        val smbImpulseUnits = (v0 - v1) * (config.stepMinutes / 60.0)
        val movePenalty =
            ((v1 - previousRateUph) * (v1 - previousRateUph) * 0.4 +
                (v2 - v1) * (v2 - v1) * 0.8 +
                (v3 - v2) * (v3 - v2) * 0.8 +
                1.2 * smbImpulseUnits * smbImpulseUnits) * invRateRef
        val aboveBasal0 = maxOf(0.0, v0 - scheduledBasalUph) * (config.stepMinutes / 60.0)
        cost += invKAgr * (movePenalty + 0.4 * aboveBasal0 * aboveBasal0 * invRateRef)
        return cost
    }

    private const val STICKY_HYPER_THRESHOLD_MMOL_L = 9.5
}
