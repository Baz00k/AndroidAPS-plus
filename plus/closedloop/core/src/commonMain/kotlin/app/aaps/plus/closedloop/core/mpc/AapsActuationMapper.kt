package app.aaps.plus.closedloop.core.mpc

import app.aaps.plus.closedloop.core.HovorkaUnits
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

object AapsActuationMapper {

    fun maxSafeBasalUph(constraints: MpcConstraints): Double {
        val c = constraints
        if (!c.scheduledBasalUph.isFinite() ||
            !c.maxBasalUph.isFinite() ||
            !c.maxDailyBasalUph.isFinite() ||
            !c.maxDailySafetyMultiplier.isFinite() ||
            !c.currentBasalSafetyMultiplier.isFinite() ||
            !c.maxIobUnits.isFinite()
        ) {
            return 0.0
        }
        val rawCap = min(
            c.maxBasalUph,
            min(
                c.maxDailySafetyMultiplier * c.maxDailyBasalUph,
                c.currentBasalSafetyMultiplier * c.scheduledBasalUph
            )
        )
        val lgsCap = if (c.maxIobUnits <= 0.0) c.scheduledBasalUph else rawCap
        val result = min(rawCap, lgsCap)
        return if (result.isFinite()) max(0.0, result) else 0.0
    }

    fun quantizeBasalRate(rateUph: Double, stepUph: Double, capUph: Double): Double {
        if (!rateUph.isFinite() || !stepUph.isFinite() || !capUph.isFinite()) return 0.0
        if (rateUph <= 0.0 || capUph <= 0.0) return 0.0
        val clamped = rateUph.coerceAtMost(capUph)
        if (stepUph <= 0.0) return round4(clamped).coerceAtMost(capUph)
        var rounded = round4(round(clamped / stepUph) * stepUph)
        if (rounded > capUph + 1e-9) {
            rounded = round4(floor((capUph + 1e-9) / stepUph) * stepUph)
        }
        if (rounded > capUph + 1e-9) {
            rounded = round4(max(0.0, rounded - stepUph))
        }
        return max(0.0, rounded)
    }

    fun quantizeBolusDown(units: Double, stepUnits: Double, capUnits: Double): Double {
        if (!units.isFinite() || !stepUnits.isFinite() || !capUnits.isFinite()) return 0.0
        if (units <= 0.0 || capUnits <= 0.0) return 0.0
        val clamped = min(units, capUnits)
        if (stepUnits <= 0.0) return round4(clamped).coerceAtMost(capUnits)
        var down = round4(floor((clamped + 1e-9) / stepUnits) * stepUnits)
        if (down > capUnits + 1e-9) {
            down = round4(floor((capUnits + 1e-9) / stepUnits) * stepUnits)
        }
        if (down > capUnits + 1e-9) {
            down = round4(max(0.0, down - stepUnits))
        }
        return max(0.0, down)
    }

    fun map(
        solveResult: MpcSolveResult,
        currentGlucoseMmolL: Double,
        targetGlucoseMmolL: Double,
        constraints: MpcConstraints,
        config: MpcConfig,
        nowMs: Long
    ): ActuationCommand {
        if (!isFiniteInput(solveResult, currentGlucoseMmolL, targetGlucoseMmolL, constraints, config)) {
            return ActuationCommand(
                valid = false,
                limitingFactor = "NON_FINITE",
                reason = "Rejected non-finite MPC solver input or output"
            )
        }
        if (solveResult.optimalBlockRatesUph.size < 2 || solveResult.predictedPlasmaMmol.isEmpty()) {
            return ActuationCommand(
                valid = false,
                limitingFactor = "INVALID_SOLVER_OUTPUT",
                reason = "Solver output does not contain the required move blocks or predictions"
            )
        }
        if (config.tbrDurationMinutes <= 0 || config.stepMinutes <= 0) {
            return ActuationCommand(
                valid = false,
                limitingFactor = "INVALID_CONFIG",
                reason = "TBR duration and step minutes must be positive"
            )
        }

        val v0 = solveResult.optimalBlockRatesUph[0]
        val v1 = solveResult.optimalBlockRatesUph[1]
        val scheduled = constraints.scheduledBasalUph
        val maxSafeBasal = maxSafeBasalUph(constraints)
        val duration = config.tbrDurationMinutes
        val durationHours = duration.toDouble() / 60.0
        val stepMin = config.stepMinutes.toDouble()
        val durationMin = duration.toDouble()
        val remainingMin = max(0.0, durationMin - stepMin)
        val targetBgMgdl = HovorkaUnits.mmolToMgdl(targetGlucoseMmolL)
        val eventualBgMgdl = HovorkaUnits.mmolToMgdl(solveResult.finalPredictedPlasmaMmol)
        val insulinReqUnits = (v0 * stepMin + v1 * remainingMin) / 60.0
        if (!targetBgMgdl.isFinite() || !eventualBgMgdl.isFinite() || !insulinReqUnits.isFinite()) {
            return ActuationCommand(
                valid = false,
                limitingFactor = "NON_FINITE",
                reason = "Computed non-finite actuation output"
            )
        }
        val fallbackFactor = if (solveResult.usedFallback) {
            if (maxOf(v0, v1, solveResult.optimalBlockRatesUph.maxOrNull() ?: 0.0) <= 1e-9 ||
                currentGlucoseMmolL <= config.fallbackSuspendGlucoseMmolL
            ) {
                "FALLBACK_SUSPEND"
            } else {
                "FALLBACK_BASAL"
            }
        } else {
            null
        }

        // Hard safety floor anchored to min(estimated, measured) glucose so a lagging EKF can never
        // command insulin during measured hypoglycaemia.
        if (currentGlucoseMmolL <= config.fallbackSuspendGlucoseMmolL) {
            return ActuationCommand(
                rateUph = 0.0,
                durationMinutes = duration,
                bolusUnits = null,
                eventualBgMgdl = eventualBgMgdl,
                targetBgMgdl = targetBgMgdl,
                insulinReqUnits = 0.0,
                limitingFactor = fallbackFactor ?: "HYPO_SUSPEND",
                reason = "Low-glucose suspend: glucose at or below ${config.fallbackSuspendGlucoseMmolL} mmol/L",
                valid = true
            )
        }

        val lgs = constraints.maxIobUnits <= 0.0
        val nearLowCapBasal = currentGlucoseMmolL <= config.hypoFloorMmolL
        val smbPermitted = constraints.smbAllowed &&
            !constraints.tempBasalFallback &&
            !lgs &&
            !solveResult.usedFallback &&
            !nearLowCapBasal
        if (!smbPermitted) {
            val rawAverageRate = (v0 * stepMin + v1 * remainingMin) / durationMin
            val cap = if (lgs || nearLowCapBasal) {
                min(maxSafeBasal, max(0.0, scheduled))
            } else {
                val remaining = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
                val exposureRateCap = scheduled + remaining * 60.0 / durationMin
                min(maxSafeBasal, max(0.0, exposureRateCap))
            }
            val quantizedTbr = quantizeBasalRate(rawAverageRate, constraints.basalStepUph, cap)
            val positiveDeviation = max(0.0, (quantizedTbr - scheduled) * durationHours)
            val remainingExposure = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
            if (!quantizedTbr.isFinite() ||
                !positiveDeviation.isFinite() ||
                quantizedTbr > maxSafeBasal + 1e-9 ||
                ((lgs || nearLowCapBasal) && quantizedTbr > scheduled + 1e-9) ||
                (!lgs && positiveDeviation > remainingExposure + 1e-9)
            ) {
                return ActuationCommand(
                    valid = false,
                    limitingFactor = "TBR",
                    reason = "Post-quantisation TBR safety invariant violated"
                )
            }
            val limiting = fallbackFactor ?: when {
                lgs -> constraints.basalHoldLabel ?: "LGS"
                nearLowCapBasal -> "HYPO_SUSPEND"
                else -> "TBR"
            }
            val reason = when {
                solveResult.usedFallback -> solveResult.fallbackReason ?: "solver fallback"
                // Only the loop's own LGS mode is a low-glucose suspend; another hold says what it is
                lgs -> constraints.basalHoldLabel?.let { "$it: TBR capped at scheduled basal, SMB suppressed" }
                    ?: "Low-glucose suspend: TBR capped at scheduled basal"
                nearLowCapBasal -> "Glucose below hypo floor: SMB suppressed and TBR capped at scheduled basal"
                constraints.tempBasalFallback -> "Temp basal fallback: SMB suppressed"
                else -> "SMB not permitted: TBR only"
            }
            return ActuationCommand(
                rateUph = quantizedTbr,
                durationMinutes = duration,
                bolusUnits = null,
                eventualBgMgdl = eventualBgMgdl,
                targetBgMgdl = targetBgMgdl,
                insulinReqUnits = insulinReqUnits,
                limitingFactor = limiting,
                reason = reason,
                valid = true
            )
        }

        val predictedMin = solveResult.minPredictedPlasmaMmol
        val effectiveSmbMinGlucose = if (constraints.currentAppIobUnits > 1.5) {
            max(config.smbMinGlucoseMmolL, targetGlucoseMmolL + 0.9)
        } else {
            config.smbMinGlucoseMmolL
        }
        val hypoSuppress = predictedMin < config.smbMinPredictedGlucoseMmolL ||
            currentGlucoseMmolL < effectiveSmbMinGlucose
        val intervalGateActive = constraints.smbIntervalMinutes > 0 &&
            constraints.lastBolusTimeMs > 0L &&
            (nowMs - constraints.lastBolusTimeMs) < constraints.smbIntervalMinutes.toLong() * 60_000L
        val allowSmb = !hypoSuppress && !intervalGateActive

        val remaining = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
        val maxBasalForExposure = scheduled + remaining * 60.0 / duration.toDouble()
        val tbrCap = min(maxSafeBasal, max(0.0, maxBasalForExposure))
        val desiredTbr = v1.coerceIn(0.0, maxSafeBasal)
        val quantizedTbr = quantizeBasalRate(desiredTbr, constraints.basalStepUph, tbrCap)
        val positiveTbrDeviation = max(0.0, (quantizedTbr - scheduled) * durationHours)
        val remainingSmbExposure = max(
            0.0,
            constraints.maxIobUnits - constraints.currentAppIobUnits - positiveTbrDeviation
        )
        val maxSmbFromBasalMinutes = if (constraints.maxSmbBasalMinutes > 0) {
            max(0.0, scheduled) * constraints.maxSmbBasalMinutes.toDouble() / 60.0
        } else {
            max(0.0, constraints.maxBolusUnits)
        }
        val smbCap = min(
            max(0.0, constraints.maxBolusUnits),
            min(max(0.0, maxSmbFromBasalMinutes), remainingSmbExposure)
        )

        var bolusUnits: Double? = null
        if (allowSmb) {
            val rawSmb = max(0.0, (v0 - quantizedTbr) * (stepMin / 60.0)) * config.smbDoseFraction
            val quantizedSmb = quantizeBolusDown(rawSmb, constraints.bolusStepUnits, smbCap)
            val minBolus = if (constraints.bolusStepUnits > 0.0) constraints.bolusStepUnits else 0.0
            if (quantizedSmb > 0.0 && (minBolus <= 0.0 || quantizedSmb + 1e-9 >= minBolus)) {
                bolusUnits = quantizedSmb
            }
        }

        val deliveredBolus = bolusUnits ?: 0.0
        val incrementalExposure = positiveTbrDeviation + deliveredBolus
        val exposureCapacity = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
        if (!quantizedTbr.isFinite() ||
            !incrementalExposure.isFinite() ||
            quantizedTbr > maxSafeBasal + 1e-9 ||
            incrementalExposure > exposureCapacity + 1e-9
        ) {
            return ActuationCommand(
                valid = false,
                limitingFactor = "TBR",
                reason = "Post-quantisation joint TBR+SMB exposure invariant violated"
            )
        }

        val limiting = fallbackFactor ?: when {
            hypoSuppress -> "HYPO_SUSPEND"
            bolusUnits != null -> "SMB"
            else -> "TBR"
        }
        // The same conditions the SMB itself passes, whether or not one was needed. See ActuationCommand.smbAllowed.
        val smbAllowed = !hypoSuppress && !intervalGateActive && smbCap > 0.0
        val reason = when {
            solveResult.usedFallback -> solveResult.fallbackReason ?: "solver fallback"
            hypoSuppress -> "Current or predicted glucose below SMB threshold"
            intervalGateActive -> "SMB interval gate active"
            bolusUnits != null -> "MPC TBR with SMB"
            else -> "MPC TBR only"
        }
        return ActuationCommand(
            rateUph = quantizedTbr,
            durationMinutes = duration,
            bolusUnits = bolusUnits,
            eventualBgMgdl = eventualBgMgdl,
            targetBgMgdl = targetBgMgdl,
            insulinReqUnits = insulinReqUnits,
            limitingFactor = limiting,
            reason = reason,
            valid = true,
            smbAllowed = smbAllowed
        )
    }

    private fun isFiniteInput(
        result: MpcSolveResult,
        currentGlucoseMmolL: Double,
        targetGlucoseMmolL: Double,
        constraints: MpcConstraints,
        config: MpcConfig
    ): Boolean {
        if (!currentGlucoseMmolL.isFinite() || !targetGlucoseMmolL.isFinite()) return false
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
        if (!config.smbMinGlucoseMmolL.isFinite() ||
            !config.smbMinPredictedGlucoseMmolL.isFinite() ||
            !config.smbDoseFraction.isFinite()
        ) {
            return false
        }
        if (!result.minPredictedPlasmaMmol.isFinite() ||
            !result.finalPredictedPlasmaMmol.isFinite() ||
            !result.cost.isFinite() ||
            !result.elapsedMs.isFinite()
        ) {
            return false
        }
        if (result.optimalBlockRatesUph.any { !it.isFinite() }) return false
        if (result.predictedPlasmaMmol.any { !it.isFinite() }) return false
        return true
    }

    private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
}
