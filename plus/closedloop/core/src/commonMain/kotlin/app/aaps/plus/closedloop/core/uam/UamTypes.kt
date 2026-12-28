package app.aaps.plus.closedloop.core.uam

enum class UamPhase {
    INACTIVE,
    RISING,
    PEAK_OR_FALLING
}

data class UamConfig(
    val enabled: Boolean = true,
    val maxAnnouncedGutMmolForUam: Double = 12.0,
    val onsetRocMmolPer5Min: Double = 0.11,
    val sustainedRocMmolPer5Min: Double = 0.04,
    val plateauMinGlucoseMmolL: Double = 9.7,
    val plateauMinDeviationMmolPer5Min: Double = 0.10,
    val plateauBackoffRocMmolPer5Min: Double = -0.10,
    val peakBackoffRocMmolPer5Min: Double = -0.02,
    val deviationDeadbandMmolPer5Min: Double = 0.03,
    val uamFluxScale: Double = 1.15,
    val minPositiveFcPerKgMmolPerMin: Double = 0.0008,
    val minRisingConsecutiveTicks: Int = 2,
    val risingProcessNoiseFcMultiplier: Double = 3.6,
    val risingFcMaxPerKgMmolPerMin: Double = 0.055,
    val risingFcPredictionTauMinutes: Double = 85.0,
    val peakBackoffFcPredictionTauMinutes: Double = 12.0,
    val risingHyperZoneShiftMmolL: Double = 1.75,
    val risingUpperWeightBoost: Double = 1.35,
    val peakFallingAttenuationBoost: Double = 0.35,
    val maxUamRemainingInsulinUnits: Double = 6.5,
    val uamRemainingInsulinFraction: Double = 0.85,
    val risingMinGlucoseMmolL: Double = 5.95,
    val maxSampleGapMinutes: Int = 20,
    val maxFutureSkewMs: Long = 60_000L
)

data class UamStatus(
    val phase: UamPhase = UamPhase.INACTIVE,
    val confidence: Double = 0.0,
    val measuredRocMmolPer5Min: Double = 0.0,
    val projectedUamFluxMmolPerMin: Double = 0.0,
    val effectiveFcPredictionTauMinutes: Double = 22.0,
    val processNoiseFcMultiplier: Double = 1.0,
    val effectiveFcMaxPerKgMmolPerMin: Double = 0.028,
    val estimatedRemainingMealInsulinUnits: Double = 0.0,
    val upperWeightMultiplier: Double = 1.0,
    val hyperZoneShiftMmolL: Double = 0.0,
    val fallingAttenuationBoost: Double = 0.0,
    val suppressesSlowAdaptation: Boolean = false
)
