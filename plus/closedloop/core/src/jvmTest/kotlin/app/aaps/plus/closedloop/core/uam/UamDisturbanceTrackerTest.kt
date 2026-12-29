package app.aaps.plus.closedloop.core.uam

import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class UamDisturbanceTrackerTest {

    @Test
    fun detectsUnannouncedMealOnsetAndBacksOffImmediatelyAtPeakAndDescent() {
        val tracker = UamDisturbanceTracker()
        val t0 = 1_000_000L
        // Steady fasting -> INACTIVE
        for (i in 0..2) {
            val t = t0 + i * 5 * 60_000L
            val hint = tracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, 105.0, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            assertThat(hint.processNoiseFcMultiplier).isWithin(1e-9).of(1.0)
            val status = tracker.evaluatePostEstimator(0.0, 0.0, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(status.phase).isEqualTo(UamPhase.INACTIVE)
            assertThat(status.suppressesSlowAdaptation).isFalse()
        }

        // Unannounced meal onset: rising 105 -> 115 -> 126 -> 139 mg/dL (+0.55..0.72 mmol/L per 5 min)
        val risingBgs = listOf(115.0, 126.0, 139.0)
        var lastRisingStatus = UamStatus()
        risingBgs.forEachIndexed { idx, bg ->
            val t = t0 + (3 + idx) * 5 * 60_000L
            val hint = tracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, bg, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            lastRisingStatus = tracker.evaluatePostEstimator(
                announcedGutMmol = 0.0,
                fcMmolPerMin = 0.9,
                bwKg = 75.0,
                aG = 0.8,
                carbRatioGPerU = 10.0,
                gapActive = false
            )
            if (idx >= 1) {
                assertThat(hint.processNoiseFcMultiplier).isGreaterThan(1.5)
                assertThat(lastRisingStatus.phase).isEqualTo(UamPhase.RISING)
                assertThat(lastRisingStatus.effectiveFcPredictionTauMinutes).isGreaterThan(35.0)
                assertThat(lastRisingStatus.estimatedRemainingMealInsulinUnits).isGreaterThan(0.5)
                assertThat(lastRisingStatus.suppressesSlowAdaptation).isTrue()
            }
        }

        // Peak / turn downward over 2 ticks (10 min): 139 -> 139 -> 136 mg/dL -> aggressive backoff!
        val tPeak1 = t0 + 6 * 5 * 60_000L
        tracker.observePreEstimator(
            nowMs = tPeak1,
            measurement = EstimatorMeasurement(tPeak1, 139.0, isNewReading = true, gapActive = false, readingTimeMs = tPeak1),
            priorAnnouncedGutMmol = 0.0
        )
        tracker.evaluatePostEstimator(0.0, 0.8, 75.0, 0.8, 10.0, gapActive = false)
        val tPeak2 = t0 + 7 * 5 * 60_000L
        tracker.observePreEstimator(
            nowMs = tPeak2,
            measurement = EstimatorMeasurement(tPeak2, 136.0, isNewReading = true, gapActive = false, readingTimeMs = tPeak2),
            priorAnnouncedGutMmol = 0.0
        )
        val peakStatus = tracker.evaluatePostEstimator(
            announcedGutMmol = 0.0,
            fcMmolPerMin = 0.8,
            bwKg = 75.0,
            aG = 0.8,
            carbRatioGPerU = 10.0,
            gapActive = false
        )
        assertThat(peakStatus.phase).isEqualTo(UamPhase.PEAK_OR_FALLING)
        assertThat(peakStatus.effectiveFcPredictionTauMinutes).isAtMost(15.0)
        assertThat(peakStatus.estimatedRemainingMealInsulinUnits).isEqualTo(0.0)
        assertThat(peakStatus.fallingAttenuationBoost).isGreaterThan(0.0)
        assertThat(peakStatus.suppressesSlowAdaptation).isTrue()
    }

    @Test
    fun exitsPeakOrFallingAfterSustainedFlatTicksButStaysDuringActiveDescent() {
        val mgdlPerMmol = app.aaps.plus.closedloop.core.HovorkaUnits.MMOLL_TO_MGDL
        fun feedFlatPeakTracker(): Pair<UamDisturbanceTracker, Int> {
            val tracker = UamDisturbanceTracker()
            val t0 = 8_000_000L
            for (idx in 0..20) {
                val mmol = when {
                    idx < 3 -> 7.0
                    idx == 3 -> 7.5
                    idx == 4 -> 8.2
                    else -> 11.0
                }
                val t = t0 + idx * 5 * 60_000L
                tracker.observePreEstimator(
                    nowMs = t,
                    measurement = EstimatorMeasurement(t, mmol * mgdlPerMmol, isNewReading = true, gapActive = false, readingTimeMs = t),
                    priorAnnouncedGutMmol = 0.0
                )
                val status = tracker.evaluatePostEstimator(0.0, 0.5, 75.0, 0.8, 10.0, gapActive = false)
                if (status.phase == UamPhase.PEAK_OR_FALLING) return tracker to (idx + 1)
            }
            error("expected PEAK_OR_FALLING")
        }

        val (flatTracker, flatStartIndex) = feedFlatPeakTracker()
        var flatStatus = flatTracker.currentStatus()
        for (idx in 1..10) {
            val t = 8_000_000L + (flatStartIndex + idx) * 5 * 60_000L
            flatTracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, 11.0 * mgdlPerMmol, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            flatStatus = flatTracker.evaluatePostEstimator(0.0, 0.5, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(flatStatus.phase).isEqualTo(UamPhase.PEAK_OR_FALLING)
        for (idx in 11..12) {
            val t = 8_000_000L + (flatStartIndex + idx) * 5 * 60_000L
            flatTracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, 11.0 * mgdlPerMmol, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            flatStatus = flatTracker.evaluatePostEstimator(0.0, 0.5, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(flatStatus.phase).isEqualTo(UamPhase.INACTIVE)
        assertThat(flatStatus.suppressesSlowAdaptation).isFalse()

        val (descentTracker, descentStartIndex) = feedFlatPeakTracker()
        var descentStatus = descentTracker.currentStatus()
        for (idx in 1..20) {
            val t = 8_000_000L + (descentStartIndex + idx) * 5 * 60_000L
            val mmol = 11.0 - idx * 0.06
            descentTracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, mmol * mgdlPerMmol, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            descentStatus = descentTracker.evaluatePostEstimator(0.0, 0.5, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(descentStatus.phase).isEqualTo(UamPhase.PEAK_OR_FALLING)
        }
        assertThat(descentStatus.measuredRocMmolPer5Min).isAtMost(-0.05)
    }

    @Test
    fun staysInactiveWhenAnnouncedMealDominates() {
        val tracker = UamDisturbanceTracker()
        val t0 = 2_000_000L
        for (i in 0..4) {
            val t = t0 + i * 5 * 60_000L
            val bg = 110.0 + i * 12.0
            val hint = tracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, bg, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 80.0
            )
            assertThat(hint.processNoiseFcMultiplier).isWithin(1e-9).of(1.0)
            val status = tracker.evaluatePostEstimator(80.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(status.phase).isEqualTo(UamPhase.INACTIVE)
            assertThat(status.estimatedRemainingMealInsulinUnits).isEqualTo(0.0)
        }
    }

    @Test
    fun ignoresCompressionLowBounceRecovery() {
        val tracker = UamDisturbanceTracker()
        val t0 = 3_000_000L
        val trace = listOf(115.0, 114.0, 72.0, 112.0, 122.0, 128.0)
        trace.forEachIndexed { idx, bg ->
            val t = t0 + idx * 5 * 60_000L
            val hint = tracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, bg, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            val status = tracker.evaluatePostEstimator(0.0, 0.8, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(hint.processNoiseFcMultiplier).isWithin(1e-9).of(1.0)
            assertThat(status.phase).isEqualTo(UamPhase.INACTIVE)
        }
    }

    @Test
    fun onRestartClearsPhaseAndHistory() {
        val tracker = UamDisturbanceTracker()
        val t0 = 4_000_000L
        listOf(110.0, 122.0, 136.0).forEachIndexed { idx, bg ->
            val t = t0 + idx * 5 * 60_000L
            tracker.observePreEstimator(t, EstimatorMeasurement(t, bg, true, false, readingTimeMs = t), 0.0)
            tracker.evaluatePostEstimator(0.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.RISING)
        tracker.onRestart()
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.INACTIVE)
    }

    @Test
    fun bgiCompensatedFluxProjectsUnexplainedRiseAndCollapsesAtPeak() {
        val tracker = UamDisturbanceTracker()
        val t0 = 5_000_000L
        listOf(110.0, 118.0, 127.0).forEachIndexed { idx, bg ->
            val t = t0 + idx * 5 * 60_000L
            tracker.observePreEstimator(t, EstimatorMeasurement(t, bg, true, false, readingTimeMs = t), 0.0)
            tracker.evaluatePostEstimator(
                announcedGutMmol = 0.0,
                fcMmolPerMin = 0.25,
                bwKg = 75.0,
                aG = 0.8,
                carbRatioGPerU = 10.0,
                gapActive = false,
                vGL = 12.0,
                appIobActivityUPerMin = 0.03,
                isfMgdlPerU = 40.0
            )
        }
        val rising = tracker.currentStatus()
        assertThat(rising.phase).isEqualTo(UamPhase.RISING)
        assertThat(rising.projectedUamFluxMmolPerMin).isGreaterThan(1.0)
        assertThat(rising.effectiveFcPredictionTauMinutes).isGreaterThan(50.0)
        assertThat(rising.estimatedRemainingMealInsulinUnits).isGreaterThan(1.5)

        val tPeak1 = t0 + 15 * 60_000L
        tracker.observePreEstimator(tPeak1, EstimatorMeasurement(tPeak1, 127.0, true, false, readingTimeMs = tPeak1), 0.0)
        tracker.evaluatePostEstimator(0.0, 0.5, 75.0, 0.8, 10.0, gapActive = false, vGL = 12.0, appIobActivityUPerMin = 0.03, isfMgdlPerU = 40.0)
        val tPeak2 = t0 + 20 * 60_000L
        tracker.observePreEstimator(tPeak2, EstimatorMeasurement(tPeak2, 125.0, true, false, readingTimeMs = tPeak2), 0.0)
        val peak = tracker.evaluatePostEstimator(
            announcedGutMmol = 0.0,
            fcMmolPerMin = 0.5,
            bwKg = 75.0,
            aG = 0.8,
            carbRatioGPerU = 10.0,
            gapActive = false,
            vGL = 12.0,
            appIobActivityUPerMin = 0.03,
            isfMgdlPerU = 40.0
        )
        assertThat(peak.phase).isEqualTo(UamPhase.PEAK_OR_FALLING)
        assertThat(peak.projectedUamFluxMmolPerMin).isEqualTo(0.0)
        assertThat(peak.estimatedRemainingMealInsulinUnits).isEqualTo(0.0)
    }

    @Test
    fun ignoresMultiTickCompressionDipStayingAboveHypoFloor() {
        val tracker = UamDisturbanceTracker()
        val t0 = 6_000_000L
        val mmolTrace = listOf(7.8, 6.8, 5.8, 5.3, 6.4, 7.6)
        mmolTrace.forEachIndexed { idx, mmol ->
            val t = t0 + idx * 5 * 60_000L
            val mgdl = mmol * app.aaps.plus.closedloop.core.HovorkaUnits.MMOLL_TO_MGDL
            val hint = tracker.observePreEstimator(
                nowMs = t,
                measurement = EstimatorMeasurement(t, mgdl, isNewReading = true, gapActive = false, readingTimeMs = t),
                priorAnnouncedGutMmol = 0.0
            )
            val status = tracker.evaluatePostEstimator(0.0, 0.9, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(hint.processNoiseFcMultiplier).isWithin(1e-9).of(1.0)
            assertThat(status.phase).isEqualTo(UamPhase.INACTIVE)
        }
    }

    @Test
    fun futureDatedReadingIsSkippedAndDeactivateClearsPhaseWithoutWipingHistory() {
        val tracker = UamDisturbanceTracker()
        val t0 = 7_000_000L
        listOf(110.0, 120.0, 132.0).forEachIndexed { idx, bg ->
            val t = t0 + idx * 5 * 60_000L
            tracker.observePreEstimator(t, EstimatorMeasurement(t, bg, true, false, readingTimeMs = t), 0.0)
            tracker.evaluatePostEstimator(0.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.RISING)

        // Future-dated reading must not poison lastReadingTimeMs
        val tFuture = t0 + 15 * 60_000L
        tracker.observePreEstimator(
            tFuture,
            EstimatorMeasurement(tFuture, 220.0, true, false, readingTimeMs = tFuture + 30 * 60_000L),
            0.0
        )

        tracker.deactivate()
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.INACTIVE)

        // Next valid reading at t0 + 20m is still assimilated cleanly (high-water mark was not poisoned)
        val tValid1 = t0 + 20 * 60_000L
        val tValid2 = t0 + 25 * 60_000L
        tracker.observePreEstimator(tValid1, EstimatorMeasurement(tValid1, 144.0, true, false, readingTimeMs = tValid1), 0.0)
        tracker.evaluatePostEstimator(0.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
        tracker.observePreEstimator(tValid2, EstimatorMeasurement(tValid2, 156.0, true, false, readingTimeMs = tValid2), 0.0)
        val recovered = tracker.evaluatePostEstimator(0.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
        assertThat(recovered.phase).isEqualTo(UamPhase.RISING)
    }

    @Test
    fun duplicateSameTimestampCallsDoNotDoubleIncrementPeakOrFallingFlatTicks() {
        val tracker = UamDisturbanceTracker()
        val t0 = 8_000_000L
        // Enter RISING, then transition to PEAK_OR_FALLING at 180 mg/dL.
        listOf(120.0, 138.0, 158.0, 180.0).forEachIndexed { idx, bg ->
            val t = t0 + idx * 5 * 60_000L
            tracker.observePreEstimator(t, EstimatorMeasurement(t, bg, true, false, readingTimeMs = t), 0.0)
            tracker.evaluatePostEstimator(0.0, 1.0, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.RISING)

        // Turn down cleanly into PEAK_OR_FALLING, then hold flat at tFlat (roc5m > -0.05).
        listOf(176.0, 170.0, 169.5, 169.5).forEachIndexed { idx, bg ->
            val t = t0 + (4 + idx) * 5 * 60_000L
            tracker.observePreEstimator(t, EstimatorMeasurement(t, bg, true, false, readingTimeMs = t), 0.0)
            tracker.evaluatePostEstimator(0.0, 0.25, 75.0, 0.8, 10.0, gapActive = false)
        }
        assertThat(tracker.currentStatus().phase).isEqualTo(UamPhase.PEAK_OR_FALLING)

        // Repeating evaluatePostEstimator 20 times on the same reading timestamp must NOT exit PEAK_OR_FALLING.
        repeat(20) {
            val repeated = tracker.evaluatePostEstimator(0.0, 0.25, 75.0, 0.8, 10.0, gapActive = false)
            assertThat(repeated.phase).isEqualTo(UamPhase.PEAK_OR_FALLING)
        }
    }
}
