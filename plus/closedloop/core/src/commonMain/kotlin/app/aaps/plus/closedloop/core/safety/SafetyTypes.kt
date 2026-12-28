package app.aaps.plus.closedloop.core.safety

import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints

enum class SetFailureState {
    OK,
    SUSPECTED,
    DETECTED
}

data class SetFailureConfig(
    val enabled: Boolean = true,
    val windowMinutes: Int = 180,
    val suspectedMinGlucoseMmolL: Double = 11.4,
    val detectedMinGlucoseMmolL: Double = 12.8,
    val clearGlucoseMmolL: Double = 9.5,
    val clearDropMmolLPerHour: Double = 1.6,
    val clearDropFromPeakMmolL: Double = 1.4,
    val clearConsecutiveDrops: Int = 3,
    val minEpisodeMinutesForSuspected: Int = 90,
    val minEpisodeMinutesForDetected: Int = 165,
    val suspectedUnabsorbedTddFraction: Double = 0.070,
    val detectedUnabsorbedTddFraction: Double = 0.115,
    val minSuspectedUnabsorbedUnits: Double = 2.0,
    val minDetectedUnabsorbedUnits: Double = 3.5,
    val maxSuspectedUnabsorbedUnits: Double = 5.5,
    val maxDetectedUnabsorbedUnits: Double = 8.5,
    val peakDropPauseMmolL: Double = 0.9,
    val fallingPauseDrop30mMmolL: Double = 0.45,
    val max60mDropForDetectionMmolL: Double = 0.65,
    val maxSampleGapMinutes: Int = 20,
    val maxFutureSkewMs: Long = 60_000L
)

data class SetFailureStatus(
    val state: SetFailureState = SetFailureState.OK,
    val cumulativeUnabsorbedUnits: Double = 0.0,
    val episodeMinutes: Double = 0.0,
    val excessDeliveredUnits: Double = 0.0,
    val reason: String = "OK",
    val capsDeliveryAtScheduledBasal: Boolean = false,
    val freezesSlowAdaptation: Boolean = false
)

enum class SafetyViolation {
    NON_FINITE_OR_INVALID_INPUT,
    NON_FINITE_OR_INVALID_COMMAND,
    STALE_OR_MISSING_CGM,
    HARD_HYPO_SUSPEND,
    PREDICTIVE_LOW_SUSPEND,
    HYPO_FLOOR_BASAL_CAP,
    SET_FAILURE_CAP,
    LGS_VIOLATION,
    SMB_DISALLOWED,
    TEMP_BASAL_FALLBACK_SMB,
    SOLVER_FALLBACK_SMB,
    MIN_INTER_BOLUS_LOCKOUT,
    SMB_INTERVAL_GATE,
    MAX_SAFE_BASAL_EXCEEDED,
    MAX_BOLUS_EXCEEDED,
    MAX_SMB_BASAL_MINUTES_EXCEEDED,
    JOINT_EXPOSURE_EXCEEDED,
    QUANTIZATION_NON_CONFORMANT
}

data class SafetySupervisorConfig(
    val hardHypoSuspendMmolL: Double = 4.3,
    val hypoFloorMmolL: Double = 4.65,
    val predictiveLowSuspendMmolL: Double = 4.3,
    val predictiveLowHorizonMinutes: Int = 30,
    val predictiveLowMaxSlopeMmolPerMin: Double = 0.25,
    val predictiveLowIobDropWeight: Double = 0.35,
    val staleCgmCutoffMinutes: Int = 12,
    val staleSuspendGlucoseMmolL: Double = 5.0,
    val maxFutureSkewMs: Long = 60_000L,
    val minInterBolusLockoutMs: Long = 60_000L,
    val defaultTbrDurationMinutes: Int = 30
)

data class SafetyGlucoseEvidence(
    val estimatedPlasmaMmolL: Double? = null,
    val measuredCgmMmolL: Double? = null,
    val measuredReadingTimeMs: Long? = null,
    val cgmDeltaMmolLPer5Min: Double? = null,
    val cgmShortAvgDeltaMmolLPer5Min: Double? = null,
    val gapActive: Boolean = false,
    val lastKnownCgmMmolL: Double? = null,
    val lastKnownCgmDeltaMmolLPer5Min: Double? = null,
    val appIobActivityUPerMin: Double = 0.0,
    val isfMgdlPerU: Double = 40.0
)

data class SafetySupervisionInput(
    val nowMs: Long,
    val candidate: ActuationCommand,
    val constraints: MpcConstraints,
    val glucose: SafetyGlucoseEvidence,
    val solverUsedFallback: Boolean = false,
    val setFailureStatus: SetFailureStatus = SetFailureStatus(),
    val tbrDurationMinutes: Int = 30
)

data class SafetySupervisionResult(
    val command: ActuationCommand,
    val violations: List<SafetyViolation>,
    val overridden: Boolean,
    val reason: String
)
