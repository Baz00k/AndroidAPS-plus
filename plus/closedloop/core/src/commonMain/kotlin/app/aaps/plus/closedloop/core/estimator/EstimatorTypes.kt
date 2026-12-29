package app.aaps.plus.closedloop.core.estimator

import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaState

data class DeliveredBolus(
    val timeMs: Long,
    val units: Double,
    val isSmb: Boolean = false
)

data class DeliveredBasalSegment(
    val startMs: Long,
    val endMs: Long,
    val rateUph: Double
)

data class DeliveredInsulinHistory(
    val boluses: List<DeliveredBolus>,
    val basalSegments: List<DeliveredBasalSegment>,
    val scheduledBasalLookup: (Long) -> Double,
    val historyStartMs: Long? = null
)

data class AnnouncedCarb(
    val timeMs: Long,
    val grams: Double
)

data class EstimatorMeasurement(
    val timeMs: Long,
    val glucoseMgdl: Double?,
    val isNewReading: Boolean,
    val gapActive: Boolean,
    val flatBGsDetected: Boolean = false,
    val readingTimeMs: Long? = null,
    val deltaMgdlPer5Min: Double? = null,
    val shortAvgDeltaMgdlPer5Min: Double? = null
)

data class ParameterDeviates(
    val pSens: Double = 0.0,
    val pEgp: Double = 0.0,
    val pF01: Double = 0.0,
    val pTmaxI: Double = 0.0,
    val pAg: Double = 0.0
) {

    fun clamped(limit: Double = MAX_ABS_DEVIATE): ParameterDeviates = ParameterDeviates(
        pSens = pSens.coerceIn(-limit, limit),
        pEgp = pEgp.coerceIn(-limit, limit),
        pF01 = pF01.coerceIn(-limit, limit),
        pTmaxI = pTmaxI.coerceIn(-limit, limit),
        pAg = pAg.coerceIn(-limit, limit)
    )

    companion object {

        const val MAX_ABS_DEVIATE: Double = 2.5
    }
}

data class EstimatorConfig(
    val historyLookbackMinutes: Int = 600,
    val coldStartWindowMinutes: Int = 180,
    val measurementNoiseStdMmolL: Double = 0.25,
    val processNoiseQ1Mmol: Double = 0.18,
    val processNoiseQ2Mmol: Double = 0.12,
    val processNoiseCMmolL: Double = 0.06,
    val processNoiseFcPerKgMmolPerMin: Double = 0.0022,
    val fcDecayTauMinutes: Double = 45.0,
    val fcMaxPerKgMmolPerMin: Double = 0.028,
    val outlierMahalanobisThreshold: Double = 3.5,
    val compressionDropThresholdMmolL: Double = 1.4,
    val slowAdaptationEnabled: Boolean = true,
    val slowAdaptationCadenceMinutes: Int = 360,
    val slowAdaptationMinCleanSamples: Int = 36,
    val slowAdaptationMaxDailyStepSd: Double = 0.50,
    val persistentFcRiseTauMinutes: Double = 75.0,
    val persistentFcFallTauMinutes: Double = 15.0,
    val persistentFcMaxPerKgMmolPerMin: Double = 0.015,
    val persistentFcMinGlucoseMmolL: Double = 7.8,
    val staleReadingCutoffMinutes: Int = 12,
    val maxFutureSkewMs: Long = 60_000L
)

data class EstimatorSnapshot(
    val timeMs: Long,
    val state: HovorkaState,
    val glucoseFluxCorrectionMmolPerMin: Double,
    val adaptedParameters: HovorkaParameters,
    val deviates: ParameterDeviates,
    val covarianceDiag: DoubleArray,
    val innovationMmolL: Double,
    val outlierDownweighted: Boolean,
    val historyCoverageMinutes: Double,
    val rebuiltHistory: Boolean,
    val persistentPositiveFcMmolPerMin: Double = 0.0
)
