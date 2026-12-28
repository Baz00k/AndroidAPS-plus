package app.aaps.plus.closedloop.core.safety

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class SetFailureDetector(
    private val config: SetFailureConfig = SetFailureConfig()
) {
    private data class GlucoseSample(
        val timeMs: Long,
        val glucoseMmolL: Double
    )

    private var lastTimeMs = 0L
    private var lastReadingTimeMs = Long.MIN_VALUE
    private var status = SetFailureStatus()
    private var glucoseSamples = mutableListOf<GlucoseSample>()
    private var episodeMinutes = 0.0
    private var episodePeakMmolL = 0.0
    private var consecutiveDrops = 0
    private var prevGlucoseMmolL: Double? = null
    private var prevReadingTimeMs = 0L

    fun onRestart() {
        reset()
    }

    fun onSiteChanged() {
        reset()
    }

    fun currentStatus(): SetFailureStatus = status

    private fun reset() {
        lastTimeMs = 0L
        lastReadingTimeMs = Long.MIN_VALUE
        status = SetFailureStatus()
        glucoseSamples = mutableListOf()
        episodeMinutes = 0.0
        episodePeakMmolL = 0.0
        consecutiveDrops = 0
        prevGlucoseMmolL = null
        prevReadingTimeMs = 0L
    }

    fun update(
        nowMs: Long,
        measurement: EstimatorMeasurement,
        insulinHistory: DeliveredInsulinHistory,
        announcedCarbs: List<AnnouncedCarb>,
        isfMgdlPerU: Double,
        carbRatioGPerU: Double,
        boundedTddUnits: Double
    ): SetFailureStatus {
        if (!config.enabled) {
            val disabled = SetFailureStatus(state = SetFailureState.OK, reason = "Disabled")
            status = disabled
            return disabled
        }
        if (!isPositiveFinite(isfMgdlPerU) ||
            !isPositiveFinite(carbRatioGPerU) ||
            !isPositiveFinite(boundedTddUnits)
        ) {
            return status
        }
        if (nowMs < lastTimeMs) {
            reset()
        }

        val rawReadingTimeMs = measurement.readingTimeMs ?: nowMs
        val glucoseMgdl = measurement.glucoseMgdl
        val glucoseMmolL = if (glucoseMgdl != null && glucoseMgdl.isFinite() && glucoseMgdl > 0.0) {
            glucoseMgdl / HovorkaUnits.MMOLL_TO_MGDL
        } else {
            null
        }
        val futureDated = rawReadingTimeMs > nowMs + config.maxFutureSkewMs ||
            (measurement.readingTimeMs != null && measurement.readingTimeMs <= 0L)
        if (measurement.gapActive || !measurement.isNewReading || glucoseMmolL == null || futureDated) {
            if (nowMs > lastTimeMs) lastTimeMs = nowMs
            return status
        }
        val readingTimeMs = min(rawReadingTimeMs, nowMs)
        if (readingTimeMs <= lastReadingTimeMs) {
            if (nowMs > lastTimeMs) lastTimeMs = nowMs
            return status
        }

        val windowMs = config.windowMinutes * 60_000L
        val windowStartMs = nowMs - windowMs
        val samplePruneStartMs = windowStartMs - 30 * 60_000L

        val totalDeliveredUnits = totalDeliveredUnits(insulinHistory, windowStartMs, nowMs)
        val scheduledBasalUnits = scheduledBasalUnits(insulinHistory, windowStartMs, nowMs)
        val excessDeliveredUnits = max(0.0, totalDeliveredUnits - scheduledBasalUnits)

        // Symmetric lookback with delivered insulin prevents unpaired carb credit after an occluded
        // meal bolus leaves the sliding window.
        var carbGrams = 0.0
        for (carb in announcedCarbs) {
            if (carb.grams.isFinite() && carb.grams > 0.0 && carb.timeMs in windowStartMs..nowMs) {
                carbGrams += carb.grams
            }
        }
        val carbCoverageUnits = carbGrams / carbRatioGPerU

        glucoseSamples.add(GlucoseSample(readingTimeMs, glucoseMmolL))
        val pruneUpperMs = max(nowMs, readingTimeMs)
        glucoseSamples = glucoseSamples
            .filter { it.timeMs >= samplePruneStartMs && it.timeMs <= pruneUpperMs }
            .toMutableList()

        val currentState = status.state
        val maxWindowGlucose = glucoseSamples.maxOfOrNull { it.glucoseMmolL } ?: glucoseMmolL
        val hasEpisode = currentState != SetFailureState.OK || episodeMinutes > 0.0
        val referenceHighMmolL = if (hasEpisode) {
            max(episodePeakMmolL, glucoseMmolL)
        } else {
            maxWindowGlucose
        }
        val dropMmolL = max(0.0, referenceHighMmolL - glucoseMmolL)
        val isfMmolPerU = isfMgdlPerU / HovorkaUnits.MMOLL_TO_MGDL
        val observedDropUnits = dropMmolL / isfMmolPerU
        val unabsorbedUnits = max(0.0, excessDeliveredUnits - carbCoverageUnits - observedDropUnits)

        var earlier30mSample: GlucoseSample? = null
        var best30mDistanceMs = Long.MAX_VALUE
        var earlier60mSample: GlucoseSample? = null
        var best60mDistanceMs = Long.MAX_VALUE
        var earlier15mSample: GlucoseSample? = null
        var best15mDistanceMs = Long.MAX_VALUE
        for (sample in glucoseSamples) {
            val ageMs = readingTimeMs - sample.timeMs
            if (ageMs in (12 * 60_000L)..(22 * 60_000L)) {
                val distance = abs(ageMs - 15 * 60_000L)
                if (distance < best15mDistanceMs) {
                    best15mDistanceMs = distance
                    earlier15mSample = sample
                }
            }
            if (ageMs in (25 * 60_000L)..(40 * 60_000L)) {
                val distance = abs(ageMs - 30 * 60_000L)
                if (distance < best30mDistanceMs) {
                    best30mDistanceMs = distance
                    earlier30mSample = sample
                }
            }
            if (ageMs in (50 * 60_000L)..(75 * 60_000L)) {
                val distance = abs(ageMs - 60 * 60_000L)
                if (distance < best60mDistanceMs) {
                    best60mDistanceMs = distance
                    earlier60mSample = sample
                }
            }
        }
        val drop15m = earlier15mSample?.let { it.glucoseMmolL - glucoseMmolL } ?: 0.0
        val drop30m = earlier30mSample?.let { it.glucoseMmolL - glucoseMmolL } ?: 0.0
        val drop60m = earlier60mSample?.let { it.glucoseMmolL - glucoseMmolL } ?: 0.0

        val previousGlucose = prevGlucoseMmolL
        if (previousGlucose != null && glucoseMmolL < previousGlucose - 0.03) {
            consecutiveDrops++
        } else {
            consecutiveDrops = 0
        }
        val dtMin = if (prevReadingTimeMs > 0L) {
            ((readingTimeMs - prevReadingTimeMs) / 60_000.0)
                .coerceIn(0.0, config.maxSampleGapMinutes.toDouble())
        } else {
            0.0
        }

        val dropFromPeakMmolL = max(0.0, episodePeakMmolL - glucoseMmolL)
        val clearByGlucose = glucoseMmolL <= config.clearGlucoseMmolL
        val clearByDrop = dropFromPeakMmolL >= config.clearDropFromPeakMmolL &&
            (drop30m >= config.clearDropMmolLPerHour * 0.5 ||
                (consecutiveDrops >= config.clearConsecutiveDrops && drop15m >= config.clearDropMmolLPerHour * 0.25))

        var cleared = false
        if ((currentState == SetFailureState.DETECTED || currentState == SetFailureState.SUSPECTED) &&
            (clearByGlucose || clearByDrop)
        ) {
            cleared = true
            episodeMinutes = 0.0
            episodePeakMmolL = 0.0
        } else {
            if (glucoseMmolL >= config.suspectedMinGlucoseMmolL) {
                episodePeakMmolL = max(episodePeakMmolL, glucoseMmolL)
                val clearlyFalling = (episodePeakMmolL - glucoseMmolL) >= config.peakDropPauseMmolL ||
                    drop30m >= config.fallingPauseDrop30mMmolL ||
                    drop60m >= config.max60mDropForDetectionMmolL
                if (!clearlyFalling) {
                    episodeMinutes += dtMin
                } else if (currentState != SetFailureState.DETECTED) {
                    episodeMinutes = max(0.0, episodeMinutes - 2.0 * dtMin)
                    if (episodeMinutes <= 0.0) {
                        episodeMinutes = 0.0
                        episodePeakMmolL = 0.0
                    }
                }
            } else if (currentState != SetFailureState.DETECTED) {
                episodeMinutes = max(0.0, episodeMinutes - 2.0 * dtMin)
                if (episodeMinutes <= 0.0) {
                    episodeMinutes = 0.0
                    episodePeakMmolL = 0.0
                }
            }
        }

        val suspectedThresholdU = (config.suspectedUnabsorbedTddFraction * boundedTddUnits)
            .coerceIn(config.minSuspectedUnabsorbedUnits, config.maxSuspectedUnabsorbedUnits)
        val detectedThresholdU = (config.detectedUnabsorbedTddFraction * boundedTddUnits)
            .coerceIn(config.minDetectedUnabsorbedUnits, config.maxDetectedUnabsorbedUnits)

        val nonImprovingOverHour = drop60m < config.max60mDropForDetectionMmolL
        val nextState = when {
            cleared -> SetFailureState.OK
            currentState == SetFailureState.DETECTED -> SetFailureState.DETECTED
            glucoseMmolL >= config.detectedMinGlucoseMmolL &&
                episodeMinutes >= config.minEpisodeMinutesForDetected &&
                unabsorbedUnits >= detectedThresholdU &&
                nonImprovingOverHour -> SetFailureState.DETECTED
            glucoseMmolL >= config.suspectedMinGlucoseMmolL &&
                episodeMinutes >= config.minEpisodeMinutesForSuspected &&
                unabsorbedUnits >= suspectedThresholdU &&
                nonImprovingOverHour -> SetFailureState.SUSPECTED
            else -> SetFailureState.OK
        }

        val reason = when {
            cleared -> "Cleared"
            nextState == SetFailureState.DETECTED -> "Set failure detected"
            nextState == SetFailureState.SUSPECTED -> "Set failure suspected"
            else -> "OK"
        }
        val newStatus = SetFailureStatus(
            state = nextState,
            cumulativeUnabsorbedUnits = sanitizeNonNegative(unabsorbedUnits),
            episodeMinutes = sanitizeNonNegative(episodeMinutes),
            excessDeliveredUnits = sanitizeNonNegative(excessDeliveredUnits),
            reason = reason,
            capsDeliveryAtScheduledBasal = nextState == SetFailureState.DETECTED,
            freezesSlowAdaptation = nextState == SetFailureState.DETECTED
        )
        status = newStatus
        prevGlucoseMmolL = glucoseMmolL
        prevReadingTimeMs = readingTimeMs
        lastReadingTimeMs = readingTimeMs
        if (nowMs > lastTimeMs) lastTimeMs = nowMs
        return newStatus
    }

    private fun totalDeliveredUnits(
        history: DeliveredInsulinHistory,
        fromMs: Long,
        toMs: Long
    ): Double {
        var bolusUnits = 0.0
        for (bolus in history.boluses) {
            if (bolus.units.isFinite() && bolus.units > 0.0 && bolus.timeMs in fromMs..toMs) {
                bolusUnits += bolus.units
            }
        }
        return bolusUnits + effectiveBasalUnits(history, fromMs, toMs)
    }

    private data class ClippedSegment(
        val clippedStartMs: Long,
        val clippedEndMs: Long,
        val originalStartMs: Long,
        val rateUph: Double
    )

    private fun effectiveBasalUnits(
        history: DeliveredInsulinHistory,
        fromMs: Long,
        toMs: Long
    ): Double {
        if (toMs <= fromMs) return 0.0
        val segments = history.basalSegments.mapNotNull { segment ->
            if (!segment.rateUph.isFinite() || segment.rateUph < 0.0) return@mapNotNull null
            if (segment.endMs <= segment.startMs) return@mapNotNull null
            val clippedStart = max(segment.startMs, fromMs)
            val clippedEnd = min(segment.endMs, toMs)
            if (clippedEnd <= clippedStart) null
            else ClippedSegment(clippedStart, clippedEnd, segment.startMs, segment.rateUph)
        }
        val boundaries = ArrayList<Long>(2 + segments.size * 2)
        boundaries.add(fromMs)
        boundaries.add(toMs)
        for (segment in segments) {
            if (segment.clippedStartMs > fromMs && segment.clippedStartMs < toMs) boundaries.add(segment.clippedStartMs)
            if (segment.clippedEndMs > fromMs && segment.clippedEndMs < toMs) boundaries.add(segment.clippedEndMs)
        }
        boundaries.sort()
        var total = 0.0
        for (index in 0 until boundaries.size - 1) {
            val intervalStart = boundaries[index]
            val intervalEnd = boundaries[index + 1]
            if (intervalEnd <= intervalStart) continue
            var best: ClippedSegment? = null
            for (segment in segments) {
                if (segment.clippedStartMs <= intervalStart && segment.clippedEndMs >= intervalEnd) {
                    if (best == null || segment.originalStartMs >= best.originalStartMs) best = segment
                }
            }
            total += if (best != null) {
                best.rateUph * (intervalEnd - intervalStart) / 3_600_000.0
            } else {
                scheduledBasalUnits(history, intervalStart, intervalEnd)
            }
        }
        return total
    }

    private fun scheduledBasalUnits(
        history: DeliveredInsulinHistory,
        fromMs: Long,
        toMs: Long
    ): Double {
        if (toMs <= fromMs) return 0.0
        var total = 0.0
        var cursor = fromMs
        while (cursor < toMs) {
            val chunkEnd = min(toMs, cursor + 5 * 60_000L)
            val scheduled = history.scheduledBasalLookup(cursor)
            val rate = if (scheduled.isFinite() && scheduled >= 0.0) scheduled else 0.0
            total += rate * (chunkEnd - cursor) / 3_600_000.0
            cursor = chunkEnd
        }
        return total
    }

    private fun sanitizeNonNegative(value: Double): Double =
        if (value.isFinite() && value > 0.0) value else 0.0

    private fun isPositiveFinite(value: Double): Boolean =
        value.isFinite() && value > 0.0
}
