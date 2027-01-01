package app.aaps.plus.closedloop.core.uam

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.estimator.EstimatorConfig
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.mpc.MpcConfig
import kotlin.math.max
import kotlin.math.min

class UamDisturbanceTracker(
    private val config: UamConfig = UamConfig(),
    private val baseEstimatorConfig: EstimatorConfig = EstimatorConfig(),
    private val baseMpcConfig: MpcConfig = MpcConfig()
) {

    private data class BgSample(
        val timeMs: Long,
        val glucoseMmolL: Double
    )

    private val history = ArrayDeque<BgSample>()
    private var lastTimeMs = Long.MIN_VALUE
    private var lastReadingTimeMs = Long.MIN_VALUE
    private var lastEvaluatedReadingTimeMs = Long.MIN_VALUE
    private var risingConsecutiveTicks = 0
    private var nonRisingConsecutiveTicks = 0
    private var peakOrFallingFlatTicks = 0
    private var activePhase = UamPhase.INACTIVE
    private var lastStatus = defaultInactiveStatus()

    fun onRestart() {
        history.clear()
        lastTimeMs = Long.MIN_VALUE
        lastReadingTimeMs = Long.MIN_VALUE
        lastEvaluatedReadingTimeMs = Long.MIN_VALUE
        risingConsecutiveTicks = 0
        nonRisingConsecutiveTicks = 0
        peakOrFallingFlatTicks = 0
        activePhase = UamPhase.INACTIVE
        lastStatus = defaultInactiveStatus()
    }

    fun deactivate() {
        risingConsecutiveTicks = 0
        nonRisingConsecutiveTicks = 0
        peakOrFallingFlatTicks = 0
        activePhase = UamPhase.INACTIVE
        lastStatus = defaultInactiveStatus()
    }

    fun currentStatus(): UamStatus = lastStatus

    /**
     * Pre-EKF observation step: ingests a fresh CGM reading and computes adaptive EKF process-noise
     * multiplier and positive F_c ceiling for rapid unannounced-meal onset tracking without corrupting
     * steady fasting, announced meals, or compression-low bounce recovery.
     */
    fun observePreEstimator(
        nowMs: Long,
        measurement: EstimatorMeasurement,
        priorAnnouncedGutMmol: Double
    ): PreEstimatorUamHint {
        if (!config.enabled) {
            return PreEstimatorUamHint(
                processNoiseFcMultiplier = 1.0,
                effectiveFcMaxPerKgMmolPerMin = baseEstimatorConfig.fcMaxPerKgMmolPerMin
            )
        }
        if (lastTimeMs != Long.MIN_VALUE && nowMs < lastTimeMs) {
            onRestart()
        }
        lastTimeMs = nowMs

        val rawReadingTimeMs = measurement.readingTimeMs ?: nowMs
        val futureDated = rawReadingTimeMs > nowMs + config.maxFutureSkewMs ||
            (measurement.readingTimeMs != null && measurement.readingTimeMs <= 0L)
        val readingTimeMs = min(rawReadingTimeMs, nowMs)
        val measuredMgdl = measurement.glucoseMgdl
        val freshValid = !futureDated &&
            measurement.isNewReading &&
            !measurement.gapActive &&
            measuredMgdl != null &&
            measuredMgdl.isFinite() &&
            measuredMgdl > 0.0 &&
            readingTimeMs > lastReadingTimeMs

        if (freshValid) {
            val glucoseMmol = HovorkaUnits.mgdlToMmol(measuredMgdl)
            if (history.isNotEmpty()) {
                val prev = history.last()
                val dtMin = (readingTimeMs - prev.timeMs) / 60_000.0
                if (dtMin > config.maxSampleGapMinutes.toDouble()) {
                    risingConsecutiveTicks = 0
                    nonRisingConsecutiveTicks = 0
                }
            }
            history.addLast(BgSample(readingTimeMs, glucoseMmol))
            lastReadingTimeMs = readingTimeMs
            val cutoffMs = readingTimeMs - HISTORY_WINDOW_MS
            while (history.isNotEmpty() && history.first().timeMs < cutoffMs) {
                history.removeFirst()
            }

            val roc = computeRocSummary()
            val compressionRecovery = isCompressionLowRecovery()
            val unannouncedRegime = priorAnnouncedGutMmol.isFinite() &&
                priorAnnouncedGutMmol < config.maxAnnouncedGutMmolForUam
            if (unannouncedRegime &&
                !compressionRecovery &&
                glucoseMmol >= config.risingMinGlucoseMmolL &&
                roc.smoothed5m >= config.sustainedRocMmolPer5Min
            ) {
                risingConsecutiveTicks++
            } else if (!unannouncedRegime || compressionRecovery || roc.smoothed5m <= config.peakBackoffRocMmolPer5Min) {
                risingConsecutiveTicks = 0
            }

            if (roc.step5m <= 0.01) {
                nonRisingConsecutiveTicks++
            } else {
                nonRisingConsecutiveTicks = 0
            }
        }

        val currentBg = history.lastOrNull()?.glucoseMmolL ?: 0.0
        val roc = computeRocSummary()
        val unannouncedRegime = priorAnnouncedGutMmol.isFinite() &&
            priorAnnouncedGutMmol < config.maxAnnouncedGutMmolForUam
        val compressionRecovery = isCompressionLowRecovery()
        val fastTrackOnset = unannouncedRegime &&
            !compressionRecovery &&
            currentBg >= config.risingMinGlucoseMmolL &&
            ((risingConsecutiveTicks >= config.minRisingConsecutiveTicks && roc.smoothed5m >= config.onsetRocMmolPer5Min) ||
                (activePhase == UamPhase.RISING && roc.smoothed5m >= config.sustainedRocMmolPer5Min))

        return if (fastTrackOnset) {
            PreEstimatorUamHint(
                processNoiseFcMultiplier = config.risingProcessNoiseFcMultiplier.coerceAtLeast(1.0),
                effectiveFcMaxPerKgMmolPerMin = max(
                    baseEstimatorConfig.fcMaxPerKgMmolPerMin,
                    config.risingFcMaxPerKgMmolPerMin
                )
            )
        } else {
            PreEstimatorUamHint(
                processNoiseFcMultiplier = 1.0,
                effectiveFcMaxPerKgMmolPerMin = baseEstimatorConfig.fcMaxPerKgMmolPerMin
            )
        }
    }

    /**
     * Post-EKF evaluation step: classifies UAM phase (INACTIVE / RISING / PEAK_OR_FALLING) and
     * computes ROC+IOB-aware BGI-compensated meal-flux projection, decay horizon, bounded virtual
     * meal-insulin ceiling headroom, and upper-zone cost weighting.
     */
    fun evaluatePostEstimator(
        announcedGutMmol: Double,
        fcMmolPerMin: Double,
        bwKg: Double,
        aG: Double,
        carbRatioGPerU: Double,
        gapActive: Boolean,
        vGL: Double = 0.15 * bwKg,
        appIobActivityUPerMin: Double = 0.0,
        isfMgdlPerU: Double = 40.0
    ): UamStatus {
        if (!config.enabled || !bwKg.isFinite() || bwKg <= 0.0 || !fcMmolPerMin.isFinite() || !announcedGutMmol.isFinite()) {
            activePhase = UamPhase.INACTIVE
            lastStatus = defaultInactiveStatus()
            return lastStatus
        }

        if (gapActive || history.isEmpty()) {
            lastStatus = defaultInactiveStatus()
            return lastStatus
        }

        val currentBg = history.last().glucoseMmolL
        val roc = computeRocSummary()
        val roc5m = roc.smoothed5m
        val fcPerKg = fcMmolPerMin / bwKg
        val compressionRecovery = isCompressionLowRecovery()

        if (announcedGutMmol >= config.maxAnnouncedGutMmolForUam || compressionRecovery) {
            activePhase = UamPhase.INACTIVE
            risingConsecutiveTicks = 0
            nonRisingConsecutiveTicks = 0
            lastStatus = defaultInactiveStatus(roc5m)
            return lastStatus
        }

        val safeVg = if (vGL.isFinite() && vGL > 0.0) vGL else 0.15 * bwKg
        val safeIsfMmolPerU = if (isfMgdlPerU.isFinite() && isfMgdlPerU > 0.0) {
            isfMgdlPerU / HovorkaUnits.MMOLL_TO_MGDL
        } else {
            40.0 / HovorkaUnits.MMOLL_TO_MGDL
        }
        val safeActivity = if (appIobActivityUPerMin.isFinite()) max(0.0, appIobActivityUPerMin) else 0.0
        val bgi5m = -safeActivity * 5.0 * safeIsfMmolPerU
        val deviation5m = roc5m - bgi5m
        val effectiveDev5m = max(0.0, deviation5m - config.deviationDeadbandMmolPer5Min)
        val fcMax = max(baseEstimatorConfig.fcMaxPerKgMmolPerMin, config.risingFcMaxPerKgMmolPerMin) * bwKg
        val rawProjectedFlux = (safeVg * (effectiveDev5m / 5.0) * config.uamFluxScale).coerceIn(0.0, fcMax)
        val projectedPerKg = rawProjectedFlux / bwKg

        val hasPositiveFluxEvidence = fcPerKg >= config.minPositiveFcPerKgMmolPerMin ||
            projectedPerKg >= config.minPositiveFcPerKgMmolPerMin * 2.0

        val clearlyTurningDown = roc5m <= config.peakBackoffRocMmolPer5Min ||
            (nonRisingConsecutiveTicks >= 2 && roc.step5m <= -0.02)

        val highPlateauTurningDown = roc5m <= config.plateauBackoffRocMmolPer5Min

        val highPlateauStillAbsorbing = currentBg >= config.plateauMinGlucoseMmolL &&
            !highPlateauTurningDown &&
            deviation5m >= config.plateauMinDeviationMmolPer5Min

        val canEnterRising = currentBg >= config.risingMinGlucoseMmolL &&
            hasPositiveFluxEvidence &&
            ((!clearlyTurningDown && risingConsecutiveTicks >= config.minRisingConsecutiveTicks && roc5m >= config.onsetRocMmolPer5Min) ||
                (highPlateauStillAbsorbing && (fcPerKg >= 0.003 || projectedPerKg >= 0.006)))

        val canContinueRising = activePhase == UamPhase.RISING &&
            currentBg >= config.risingMinGlucoseMmolL &&
            hasPositiveFluxEvidence &&
            ((!clearlyTurningDown && roc5m >= config.sustainedRocMmolPer5Min) || highPlateauStillAbsorbing)

        val latestReadingTimeMs = history.last().timeMs
        val freshEval = latestReadingTimeMs > lastEvaluatedReadingTimeMs
        val nextPhase = when {
            canEnterRising || canContinueRising -> UamPhase.RISING
            activePhase == UamPhase.RISING && (fcPerKg > 0.0 || currentBg > 7.0) -> UamPhase.PEAK_OR_FALLING
            activePhase == UamPhase.PEAK_OR_FALLING &&
                (fcPerKg >= config.minPositiveFcPerKgMmolPerMin || (currentBg > 6.5 && roc5m <= 0.0)) &&
                currentBg > 5.8 &&
                (roc5m <= -0.05 || peakOrFallingFlatTicks < MAX_PEAK_OR_FALLING_FLAT_TICKS) -> UamPhase.PEAK_OR_FALLING
            else -> UamPhase.INACTIVE
        }
        if (freshEval) {
            if (nextPhase == UamPhase.PEAK_OR_FALLING) {
                if (roc5m > -0.05) peakOrFallingFlatTicks++ else peakOrFallingFlatTicks = 0
            } else {
                peakOrFallingFlatTicks = 0
            }
            lastEvaluatedReadingTimeMs = latestReadingTimeMs
        } else if (nextPhase != UamPhase.PEAK_OR_FALLING) {
            peakOrFallingFlatTicks = 0
        }
        activePhase = nextPhase

        lastStatus = when (nextPhase) {
            UamPhase.INACTIVE -> defaultInactiveStatus(roc5m)

            UamPhase.RISING -> {
                val plateauDamping = if (roc5m < config.sustainedRocMmolPer5Min) 0.78 else 1.0
                val dampedProjectedFlux = rawProjectedFlux * plateauDamping
                val effectiveFlux = max(fcMmolPerMin, dampedProjectedFlux).coerceIn(0.0, fcMax)
                val effPerKg = effectiveFlux / bwKg
                val devNorm = (deviation5m / 0.32).coerceIn(0.0, 1.0)
                val fluxNorm = (effPerKg / 0.014).coerceIn(0.0, 1.0)
                val confidence = ((0.55 * devNorm + 0.45 * fluxNorm) * plateauDamping).coerceIn(0.35, 1.0)
                val effectiveTau = baseMpcConfig.fcPredictionTauMinutes +
                    confidence * (config.risingFcPredictionTauMinutes - baseMpcConfig.fcPredictionTauMinutes)
                val projectedMmol = effectiveFlux * effectiveTau
                val denom = max(1e-6, aG.coerceIn(0.4, 1.2) * HovorkaUnits.M0_MMOL_PER_G * max(1.0, carbRatioGPerU))
                val mealInsulinUnits = (projectedMmol / denom * config.uamRemainingInsulinFraction)
                    .coerceIn(0.0, config.maxUamRemainingInsulinUnits)
                UamStatus(
                    phase = UamPhase.RISING,
                    confidence = confidence,
                    measuredRocMmolPer5Min = roc5m,
                    projectedUamFluxMmolPerMin = dampedProjectedFlux,
                    effectiveFcPredictionTauMinutes = effectiveTau,
                    processNoiseFcMultiplier = config.risingProcessNoiseFcMultiplier.coerceAtLeast(1.0),
                    effectiveFcMaxPerKgMmolPerMin = max(
                        baseEstimatorConfig.fcMaxPerKgMmolPerMin,
                        config.risingFcMaxPerKgMmolPerMin
                    ),
                    estimatedRemainingMealInsulinUnits = mealInsulinUnits,
                    upperWeightMultiplier = 1.0 + confidence * config.risingUpperWeightBoost,
                    hyperZoneShiftMmolL = confidence * config.risingHyperZoneShiftMmolL,
                    fallingAttenuationBoost = 0.0,
                    suppressesSlowAdaptation = true
                )
            }

            UamPhase.PEAK_OR_FALLING -> {
                val slowHyperDrift = currentBg >= 10.0 && roc5m > -0.12
                UamStatus(
                    phase = UamPhase.PEAK_OR_FALLING,
                    confidence = 0.0,
                    measuredRocMmolPer5Min = roc5m,
                    projectedUamFluxMmolPerMin = 0.0,
                    effectiveFcPredictionTauMinutes = if (slowHyperDrift) {
                        baseMpcConfig.fcPredictionTauMinutes
                    } else {
                        min(baseMpcConfig.fcPredictionTauMinutes, config.peakBackoffFcPredictionTauMinutes)
                    },
                    processNoiseFcMultiplier = 1.0,
                    effectiveFcMaxPerKgMmolPerMin = baseEstimatorConfig.fcMaxPerKgMmolPerMin,
                    estimatedRemainingMealInsulinUnits = 0.0,
                    upperWeightMultiplier = if (!slowHyperDrift && roc5m < -0.04) 0.72 else 1.0,
                    hyperZoneShiftMmolL = 0.0,
                    fallingAttenuationBoost = if (slowHyperDrift) 0.0 else config.peakFallingAttenuationBoost,
                    suppressesSlowAdaptation = true
                )
            }
        }
        return lastStatus
    }

    private data class RocSummary(
        val step5m: Double,
        val smoothed5m: Double
    )

    private fun computeRocSummary(): RocSummary {
        if (history.size < 2) return RocSummary(0.0, 0.0)
        val latest = history.last()
        val prev = history[history.size - 2]
        val dtLatestMin = (latest.timeMs - prev.timeMs) / 60_000.0
        if (dtLatestMin <= 0.0 || dtLatestMin > config.maxSampleGapMinutes.toDouble()) {
            return RocSummary(0.0, 0.0)
        }
        val stepRoc = ((latest.glucoseMmolL - prev.glucoseMmolL) / (dtLatestMin / 5.0))
            .coerceIn(-MAX_PLAUSIBLE_ROC_PER_5M, MAX_PLAUSIBLE_ROC_PER_5M)

        var anchor: BgSample? = null
        for (i in history.size - 2 downTo 0) {
            val candidate = history[i]
            val ageMin = (latest.timeMs - candidate.timeMs) / 60_000.0
            if (ageMin in 9.0..20.0) {
                anchor = candidate
                break
            }
        }
        if (anchor == null) return RocSummary(stepRoc, stepRoc)
        val anchorDtMin = (latest.timeMs - anchor.timeMs) / 60_000.0
        val avgRoc = ((latest.glucoseMmolL - anchor.glucoseMmolL) / (anchorDtMin / 5.0))
            .coerceIn(-MAX_PLAUSIBLE_ROC_PER_5M, MAX_PLAUSIBLE_ROC_PER_5M)
        // Weight the 15-min slope heavily so single-tick 3 mg/dL white CGM noise cannot prematurely
        // collapse UAM during an active meal rise, while genuine peak/descent still responds within 10 min.
        return RocSummary(step5m = stepRoc, smoothed5m = 0.25 * stepRoc + 0.75 * avgRoc)
    }

    private fun isCompressionLowRecovery(): Boolean {
        if (history.size < 2) return false
        val latest = history.last()
        var minRecentBg = Double.POSITIVE_INFINITY
        var minRecentIdx = -1
        var sawSharpDrop = false
        for (i in 0 until history.size) {
            val sample = history[i]
            if (latest.timeMs - sample.timeMs > COMPRESSION_LOOKBACK_MS) continue
            if (sample.glucoseMmolL < minRecentBg) {
                minRecentBg = sample.glucoseMmolL
                minRecentIdx = i
            }
            if (i > 0) {
                val prev = history[i - 1]
                val dtMin = (sample.timeMs - prev.timeMs) / 60_000.0
                if (dtMin in 1.0..12.0 && (prev.glucoseMmolL - sample.glucoseMmolL) >= COMPRESSION_DROP_MMOL_L) {
                    sawSharpDrop = true
                }
            }
        }
        var priorHigh = Double.NEGATIVE_INFINITY
        if (minRecentIdx > 0) {
            for (i in 0 until minRecentIdx) {
                val sample = history[i]
                if (latest.timeMs - sample.timeMs > COMPRESSION_LOOKBACK_MS) continue
                if (sample.glucoseMmolL > priorHigh) priorHigh = sample.glucoseMmolL
            }
        }
        val multiTickDipRecovery = priorHigh.isFinite() &&
            (priorHigh - minRecentBg) >= COMPRESSION_DROP_MMOL_L &&
            latest.glucoseMmolL <= priorHigh + 0.3
        val prev = history[history.size - 2]
        val dtLatestMin = (latest.timeMs - prev.timeMs) / 60_000.0
        val singleTickSpike = dtLatestMin in 1.0..10.0 && (latest.glucoseMmolL - prev.glucoseMmolL) >= SINGLE_TICK_BOUNCE_MMOL_L
        return minRecentBg < HYPO_RECOVERY_FLOOR_MMOL_L || sawSharpDrop || multiTickDipRecovery || singleTickSpike
    }

    private fun defaultInactiveStatus(roc5m: Double = 0.0): UamStatus = UamStatus(
        phase = UamPhase.INACTIVE,
        confidence = 0.0,
        measuredRocMmolPer5Min = roc5m,
        projectedUamFluxMmolPerMin = 0.0,
        effectiveFcPredictionTauMinutes = baseMpcConfig.fcPredictionTauMinutes,
        processNoiseFcMultiplier = 1.0,
        effectiveFcMaxPerKgMmolPerMin = baseEstimatorConfig.fcMaxPerKgMmolPerMin,
        estimatedRemainingMealInsulinUnits = 0.0,
        upperWeightMultiplier = 1.0,
        hyperZoneShiftMmolL = 0.0,
        fallingAttenuationBoost = 0.0,
        suppressesSlowAdaptation = false
    )

    data class PreEstimatorUamHint(
        val processNoiseFcMultiplier: Double,
        val effectiveFcMaxPerKgMmolPerMin: Double
    )

    private companion object {
        const val HISTORY_WINDOW_MS = 45L * 60_000L
        const val COMPRESSION_LOOKBACK_MS = 30L * 60_000L
        const val COMPRESSION_DROP_MMOL_L = 1.2
        const val SINGLE_TICK_BOUNCE_MMOL_L = 1.3
        const val HYPO_RECOVERY_FLOOR_MMOL_L = 4.9
        const val MAX_PLAUSIBLE_ROC_PER_5M = 1.2
        const val MAX_PEAK_OR_FALLING_FLAT_TICKS = 12
    }
}
