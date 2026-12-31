package app.aaps.plus.closedloop.core.mpc

data class MpcConstraints(
    val scheduledBasalUph: Double,
    val maxBasalUph: Double,
    val maxDailyBasalUph: Double,
    val maxDailySafetyMultiplier: Double = 3.0,
    val currentBasalSafetyMultiplier: Double = 4.0,
    val maxBolusUnits: Double = 5.0,
    val maxIobUnits: Double = 7.0,
    val currentAppIobUnits: Double = 0.0,
    val basalStepUph: Double = 0.05,
    val bolusStepUnits: Double = 0.05,
    val smbAllowed: Boolean = true,
    val tempBasalFallback: Boolean = false,
    val smbIntervalMinutes: Int = 3,
    val lastBolusTimeMs: Long = 0L,
    val maxSmbBasalMinutes: Int = 30,
    val currentTempRateUph: Double = 0.0,
    val currentTempRemainingMinutes: Int = 0,
    /**
     * Why delivery is held at the scheduled basal with [maxIobUnits] 0 although the loop is not in its
     * low-glucose-suspend mode, for example a CGM gap or a cold start. Shown instead of the LGS wording, so a
     * log or a shadow report does not claim a hypo suspend at a high glucose. Null when LGS itself holds it.
     */
    val basalHoldLabel: String? = null
)

data class MpcConfig(
    val predictionSteps: Int = 48,
    val stepMinutes: Int = 5,
    val rk4SubStepsPerCycle: Int = 1,
    val kAgr: Double = 6.0,
    val weightAboveTarget: Double = 2.0,
    val weightBelowTarget: Double = 5.5,
    val hypoFloorMmolL: Double = 4.65,
    val weightHypoFloor: Double = 70.0,
    val severeHypoFloorMmolL: Double = 4.15,
    val weightSevereHypo: Double = 300.0,
    val fallbackSuspendGlucoseMmolL: Double = 4.3,
    val smbMinGlucoseMmolL: Double = 5.6,
    val smbMinPredictedGlucoseMmolL: Double = 4.55,
    val smbDoseFraction: Double = 0.85,
    val fcPredictionTauMinutes: Double = 22.0,
    val negativeFcPredictionTauMinutes: Double = 40.0,
    val persistentFcPredictionTauMinutes: Double = 85.0,
    val rocFallingAttenuation: Double = 0.50,
    val lowIobHyperBoost: Double = 0.40,
    val stickyHyperBoost: Double = 0.35,
    val maxIterations: Int = 18,
    val maxWallClockMs: Long = 250L,
    val tbrDurationMinutes: Int = 30
)

data class MpcSolveResult(
    val optimalBlockRatesUph: DoubleArray,
    val predictedPlasmaMmol: DoubleArray,
    val minPredictedPlasmaMmol: Double,
    val finalPredictedPlasmaMmol: Double,
    val cost: Double,
    val iterations: Int,
    val elapsedMs: Double,
    val converged: Boolean,
    val usedFallback: Boolean,
    val fallbackReason: String? = null
)

data class ActuationCommand(
    val rateUph: Double? = null,
    val durationMinutes: Int? = null,
    val bolusUnits: Double? = null,
    val eventualBgMgdl: Double? = null,
    val targetBgMgdl: Double? = null,
    val insulinReqUnits: Double? = null,
    val limitingFactor: String = "",
    val reason: String = "",
    val valid: Boolean = true,
    /**
     * Whether this run allowed an SMB at all, not whether it gave one: true also when none was needed, false
     * when any gate blocked it. Only shown, see `RT.smbAllowed`; no dose depends on it.
     */
    val smbAllowed: Boolean = false
)
