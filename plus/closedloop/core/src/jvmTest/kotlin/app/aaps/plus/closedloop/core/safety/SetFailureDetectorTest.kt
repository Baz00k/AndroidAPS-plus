package app.aaps.plus.closedloop.core.safety

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment
import app.aaps.plus.closedloop.core.estimator.DeliveredBolus
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SetFailureDetectorTest {

    private val minMs = 60_000L
    private val t0 = 10_000L * minMs
    private val isf = 50.0
    private val carbRatio = 10.0
    private val tdd = 50.0

    private fun measurement(
        minute: Double,
        glucoseMmolL: Double,
        readingTimeMs: Long? = null
    ): EstimatorMeasurement {
        val nowMs = t0 + (minute * minMs).toLong()
        return EstimatorMeasurement(
            timeMs = nowMs,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(glucoseMmolL),
            isNewReading = true,
            gapActive = false,
            readingTimeMs = readingTimeMs ?: nowMs
        )
    }

    private fun history(
        boluses: List<DeliveredBolus> = emptyList(),
        segments: List<DeliveredBasalSegment> = emptyList(),
        scheduled: (Long) -> Double = { 1.0 }
    ) = DeliveredInsulinHistory(
        boluses = boluses,
        basalSegments = segments,
        scheduledBasalLookup = scheduled
    )

    private fun SetFailureDetector.step(
        minute: Double,
        glucoseMmolL: Double,
        history: DeliveredInsulinHistory = history(),
        carbs: List<AnnouncedCarb> = emptyList(),
        tddUnits: Double = tdd
    ): SetFailureStatus = update(
        nowMs = t0 + (minute * minMs).toLong(),
        measurement = measurement(minute, glucoseMmolL),
        insulinHistory = history,
        announcedCarbs = carbs,
        isfMgdlPerU = isf,
        carbRatioGPerU = carbRatio,
        boundedTddUnits = tddUnits
    )

    private fun occlusionHistory(): DeliveredInsulinHistory = history(
        boluses = listOf(
            DeliveredBolus(t0 + 60 * minMs, 1.0, isSmb = true),
            DeliveredBolus(t0 + 120 * minMs, 1.0, isSmb = true)
        ),
        segments = listOf(
            DeliveredBasalSegment(t0 - 30 * minMs, t0 + 240 * minMs, 2.5)
        )
    )

    private fun occlusionGlucose(minute: Double): Double =
        if (minute <= 15.0) {
            6.66 + (11.6 - 6.66) * (minute / 15.0)
        } else {
            11.6 + (17.0 - 11.6) * ((minute - 15.0) / 165.0)
        }

    private fun mealGlucose(minute: Double): Double =
        if (minute <= 60.0) {
            6.66 + (12.2 - 6.66) * (minute / 60.0)
        } else {
            12.2 - (12.2 - 8.8) * ((minute - 60.0) / 120.0)
        }

    private fun driveOcclusionToDetected(detector: SetFailureDetector): Double {
        var minute = 0.0
        while (minute <= 200.0) {
            val status = detector.step(minute, occlusionGlucose(minute), occlusionHistory())
            if (status.state == SetFailureState.DETECTED) return minute
            minute += 5.0
        }
        throw AssertionError("Detector never reached DETECTED")
    }

    private fun driveOcclusionUntil(
        detector: SetFailureDetector,
        target: SetFailureState
    ): Double {
        var minute = 0.0
        while (minute <= 180.0) {
            val status = detector.step(minute, occlusionGlucose(minute), occlusionHistory())
            if (status.state == target) return minute
            minute += 5.0
        }
        throw AssertionError("Detector never reached $target")
    }

    @Test
    fun nominalFastingAndMealsNeverDetectSetFailure() {
        val fastingDetector = SetFailureDetector()
        var minute = 0.0
        while (minute <= 240.0) {
            val status = fastingDetector.step(minute, 6.5, history())
            assertThat(status.state).isEqualTo(SetFailureState.OK)
            assertThat(status.capsDeliveryAtScheduledBasal).isFalse()
            minute += 5.0
        }

        val announcedCarbs = listOf(AnnouncedCarb(t0, 60.0))
        val mealHistory = history(boluses = listOf(DeliveredBolus(t0, 5.0)))
        val announcedDetector = SetFailureDetector()
        minute = 0.0
        while (minute <= 180.0) {
            val status = announcedDetector.step(minute, mealGlucose(minute), mealHistory, announcedCarbs)
            assertThat(status.state).isNotEqualTo(SetFailureState.DETECTED)
            assertThat(status.capsDeliveryAtScheduledBasal).isFalse()
            minute += 5.0
        }
        assertThat(announcedDetector.currentStatus().state).isEqualTo(SetFailureState.OK)

        val unannouncedDetector = SetFailureDetector()
        minute = 0.0
        while (minute <= 240.0) {
            val status = unannouncedDetector.step(minute, mealGlucose(minute), mealHistory)
            assertThat(status.state).isNotEqualTo(SetFailureState.DETECTED)
            assertThat(status.freezesSlowAdaptation).isFalse()
            minute += 5.0
        }
        assertThat(unannouncedDetector.currentStatus().state).isEqualTo(SetFailureState.OK)
    }

    @Test
    fun fullOcclusionTransitionsOkToSuspectedToDetected() {
        val detector = SetFailureDetector()
        val seenStates = mutableListOf<SetFailureState>()
        var detectedStatus: SetFailureStatus? = null
        var detectedMinute = -1.0
        var minute = 0.0
        while (minute <= 200.0) {
            val status = detector.step(minute, occlusionGlucose(minute), occlusionHistory())
            seenStates.add(status.state)
            if (status.state == SetFailureState.DETECTED) {
                detectedStatus = status
                detectedMinute = minute
                break
            }
            minute += 5.0
        }

        assertThat(detectedMinute).isAtLeast(0.0)
        assertThat(detectedMinute).isAtMost(200.0)
        assertThat(seenStates).contains(SetFailureState.SUSPECTED)
        assertThat(seenStates.indexOf(SetFailureState.SUSPECTED))
            .isLessThan(seenStates.indexOf(SetFailureState.DETECTED))
        val status = detectedStatus!!
        assertThat(status.capsDeliveryAtScheduledBasal).isTrue()
        assertThat(status.freezesSlowAdaptation).isTrue()
        assertThat(status.excessDeliveredUnits).isGreaterThan(5.0)
        assertThat(status.cumulativeUnabsorbedUnits).isGreaterThan(5.0)
        assertThat(status.episodeMinutes).isAtLeast(165.0)
        assertThat(status.cumulativeUnabsorbedUnits.isFinite()).isTrue()
        assertThat(status.episodeMinutes.isFinite()).isTrue()
        assertThat(status.excessDeliveredUnits.isFinite()).isTrue()
        assertThat(detector.currentStatus()).isEqualTo(status)
    }

    @Test
    fun partialOcclusionPlateauReachesDetected() {
        val detector = SetFailureDetector()
        val plateauHistory = history(
            segments = listOf(
                DeliveredBasalSegment(t0 - 30 * minMs, t0 + 240 * minMs, 3.2)
            )
        )
        val seenStates = mutableListOf<SetFailureState>()
        var detectedMinute = -1.0
        var minute = 0.0
        while (minute <= 210.0) {
            val index = (minute / 5.0).toInt()
            val glucose = 13.0 + if (index % 2 == 0) 0.0 else 0.15
            val status = detector.step(minute, glucose, plateauHistory)
            seenStates.add(status.state)
            if (status.state == SetFailureState.DETECTED) {
                detectedMinute = minute
                break
            }
            minute += 5.0
        }

        assertThat(detectedMinute).isAtLeast(0.0)
        assertThat(detectedMinute).isAtMost(200.0)
        assertThat(seenStates).contains(SetFailureState.SUSPECTED)
        val status = detector.currentStatus()
        assertThat(status.state).isEqualTo(SetFailureState.DETECTED)
        assertThat(status.capsDeliveryAtScheduledBasal).isTrue()
        assertThat(status.freezesSlowAdaptation).isTrue()
        assertThat(status.excessDeliveredUnits).isGreaterThan(5.0)
        assertThat(status.cumulativeUnabsorbedUnits).isGreaterThan(5.0)
    }

    @Test
    fun announcedCarbsOffsetExcessInsulin() {
        val detector = SetFailureDetector()
        val bolusHistory = history(boluses = listOf(DeliveredBolus(t0, 10.0)))
        val carbs = listOf(AnnouncedCarb(t0, 100.0))
        var minute = 0.0
        while (minute <= 180.0) {
            val status = detector.step(minute, 13.8, bolusHistory, carbs)
            assertThat(status.state).isEqualTo(SetFailureState.OK)
            assertThat(status.capsDeliveryAtScheduledBasal).isFalse()
            assertThat(status.freezesSlowAdaptation).isFalse()
            assertThat(status.cumulativeUnabsorbedUnits).isWithin(1e-9).of(0.0)
            minute += 5.0
        }
    }

    @Test
    fun detectedClearsWhenGlucoseResolvesBelowClearThreshold() {
        val detector = SetFailureDetector()
        val detectedMinute = driveOcclusionToDetected(detector)
        assertThat(detector.currentStatus().state).isEqualTo(SetFailureState.DETECTED)

        val cleared = detector.step(detectedMinute + 5.0, 8.8, occlusionHistory())
        assertThat(cleared.state).isEqualTo(SetFailureState.OK)
        assertThat(cleared.episodeMinutes).isWithin(1e-9).of(0.0)
        assertThat(cleared.capsDeliveryAtScheduledBasal).isFalse()
        assertThat(cleared.freezesSlowAdaptation).isFalse()
        assertThat(detector.currentStatus()).isEqualTo(cleared)
    }

    @Test
    fun detectedClearsOnSustainedDownwardDropAfterSiteChange() {
        val detector = SetFailureDetector()
        val detectedMinute = driveOcclusionToDetected(detector)
        val peak = occlusionGlucose(detectedMinute)

        val firstDrop = detector.step(detectedMinute + 5.0, peak - 0.7, occlusionHistory())
        assertThat(firstDrop.state).isEqualTo(SetFailureState.DETECTED)
        val secondDrop = detector.step(detectedMinute + 10.0, peak - 1.4, occlusionHistory())
        assertThat(secondDrop.state).isEqualTo(SetFailureState.DETECTED)
        val thirdDrop = detector.step(detectedMinute + 15.0, peak - 2.1, occlusionHistory())
        assertThat(thirdDrop.state).isEqualTo(SetFailureState.OK)
        assertThat(thirdDrop.episodeMinutes).isWithin(1e-9).of(0.0)
        assertThat(thirdDrop.capsDeliveryAtScheduledBasal).isFalse()
        assertThat(thirdDrop.freezesSlowAdaptation).isFalse()
    }

    @Test
    fun cgmGapsAndDuplicateReadingsHoldState() {
        val detector = SetFailureDetector()
        val suspectedMinute = driveOcclusionUntil(detector, SetFailureState.SUSPECTED)
        val heldStatus = detector.currentStatus()
        assertThat(heldStatus.state).isEqualTo(SetFailureState.SUSPECTED)

        val gapNow = t0 + ((suspectedMinute + 5.0).toLong() * minMs)
        val gapMeasurement = EstimatorMeasurement(
            timeMs = gapNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(15.0),
            isNewReading = true,
            gapActive = true,
            readingTimeMs = gapNow
        )
        assertThat(
            detector.update(gapNow, gapMeasurement, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        ).isEqualTo(heldStatus)

        val staleNow = t0 + ((suspectedMinute + 10.0).toLong() * minMs)
        val staleMeasurement = EstimatorMeasurement(
            timeMs = staleNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(15.0),
            isNewReading = false,
            gapActive = false,
            readingTimeMs = staleNow
        )
        assertThat(
            detector.update(staleNow, staleMeasurement, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        ).isEqualTo(heldStatus)

        val invalidNow = t0 + ((suspectedMinute + 15.0).toLong() * minMs)
        val invalidMeasurement = EstimatorMeasurement(
            timeMs = invalidNow,
            glucoseMgdl = null,
            isNewReading = true,
            gapActive = false,
            readingTimeMs = invalidNow
        )
        assertThat(
            detector.update(invalidNow, invalidMeasurement, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        ).isEqualTo(heldStatus)

        val duplicateNow = t0 + ((suspectedMinute + 20.0).toLong() * minMs)
        val lastReadingTime = t0 + (suspectedMinute.toLong() * minMs)
        val duplicateMeasurement = EstimatorMeasurement(
            timeMs = duplicateNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(7.0),
            isNewReading = true,
            gapActive = false,
            readingTimeMs = lastReadingTime
        )
        assertThat(
            detector.update(duplicateNow, duplicateMeasurement, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        ).isEqualTo(heldStatus)
        assertThat(detector.currentStatus()).isEqualTo(heldStatus)

        val freshStatus = detector.step(suspectedMinute + 25.0, 15.0, occlusionHistory())
        assertThat(freshStatus.state).isEqualTo(SetFailureState.SUSPECTED)
        assertThat(freshStatus.episodeMinutes).isWithin(1e-9).of(heldStatus.episodeMinutes + 20.0)
    }

    @Test
    fun restartSiteChangeAndBackwardsClockResetToOk() {
        val detector = SetFailureDetector()

        driveOcclusionToDetected(detector)
        assertThat(detector.currentStatus().state).isEqualTo(SetFailureState.DETECTED)
        detector.onRestart()
        assertThat(detector.currentStatus()).isEqualTo(SetFailureStatus())

        driveOcclusionToDetected(detector)
        assertThat(detector.currentStatus().state).isEqualTo(SetFailureState.DETECTED)
        detector.onSiteChanged()
        assertThat(detector.currentStatus()).isEqualTo(SetFailureStatus())

        driveOcclusionToDetected(detector)
        assertThat(detector.currentStatus().state).isEqualTo(SetFailureState.DETECTED)

        val backwardsNow = t0 - 10 * minMs
        val backwardsMeasurement = EstimatorMeasurement(
            timeMs = backwardsNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(15.0),
            isNewReading = true,
            gapActive = false,
            readingTimeMs = backwardsNow
        )
        val backwardStatus = detector.update(
            nowMs = backwardsNow,
            measurement = backwardsMeasurement,
            insulinHistory = occlusionHistory(),
            announcedCarbs = emptyList(),
            isfMgdlPerU = isf,
            carbRatioGPerU = carbRatio,
            boundedTddUnits = tdd
        )
        assertThat(backwardStatus.state).isEqualTo(SetFailureState.OK)
        assertThat(backwardStatus.episodeMinutes).isWithin(1e-9).of(0.0)
        assertThat(backwardStatus.capsDeliveryAtScheduledBasal).isFalse()
        assertThat(backwardStatus.freezesSlowAdaptation).isFalse()
        assertThat(detector.currentStatus()).isEqualTo(backwardStatus)

        val nextStatus = detector.step(-5.0, 15.0, occlusionHistory())
        assertThat(nextStatus.state).isEqualTo(SetFailureState.OK)
        assertThat(nextStatus.episodeMinutes).isWithin(1e-9).of(5.0)
    }

    @Test
    fun disabledAndInvalidInputsHoldSafeStatus() {
        val disabledDetector = SetFailureDetector(SetFailureConfig(enabled = false))
        val disabledStatus = disabledDetector.step(0.0, 15.0, occlusionHistory())
        assertThat(disabledStatus.state).isEqualTo(SetFailureState.OK)
        assertThat(disabledStatus.reason).isEqualTo("Disabled")
        assertThat(disabledStatus.capsDeliveryAtScheduledBasal).isFalse()
        assertThat(disabledStatus.freezesSlowAdaptation).isFalse()

        val detector = SetFailureDetector()
        driveOcclusionToDetected(detector)
        val detectedStatus = detector.currentStatus()
        val nowMs = t0 + 200 * minMs
        val measurement = measurement(200.0, 15.0)
        val invalidInputs = listOf(
            doubleArrayOf(Double.NaN, carbRatio, tdd),
            doubleArrayOf(0.0, carbRatio, tdd),
            doubleArrayOf(isf, -1.0, tdd),
            doubleArrayOf(isf, carbRatio, Double.POSITIVE_INFINITY),
            doubleArrayOf(isf, Double.NaN, 0.0)
        )
        for (inputs in invalidInputs) {
            val status = detector.update(
                nowMs = nowMs,
                measurement = measurement,
                insulinHistory = occlusionHistory(),
                announcedCarbs = emptyList(),
                isfMgdlPerU = inputs[0],
                carbRatioGPerU = inputs[1],
                boundedTddUnits = inputs[2]
            )
            assertThat(status).isEqualTo(detectedStatus)
        }
        assertThat(detector.currentStatus()).isEqualTo(detectedStatus)
    }

    @Test
    fun futureDatedReadingIsIgnoredWithoutPoisoningHighWaterMark() {
        val detector = SetFailureDetector()
        detector.step(0.0, 12.0, occlusionHistory())
        val beforeFuture = detector.step(5.0, 12.5, occlusionHistory())
        assertThat(beforeFuture.episodeMinutes).isWithin(1e-9).of(5.0)

        val futureNow = t0 + 10 * minMs
        val futureReading = EstimatorMeasurement(
            timeMs = futureNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(14.0),
            isNewReading = true,
            gapActive = false,
            readingTimeMs = futureNow + 30 * minMs
        )
        val onFuture = detector.update(futureNow, futureReading, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        assertThat(onFuture).isEqualTo(beforeFuture)

        val nextValid = detector.step(15.0, 13.0, occlusionHistory())
        assertThat(nextValid.episodeMinutes).isWithin(1e-9).of(15.0)

        val minorSkewNow = t0 + 20 * minMs
        val minorSkew = EstimatorMeasurement(
            timeMs = minorSkewNow,
            glucoseMgdl = HovorkaUnits.mmolToMgdl(13.2),
            isNewReading = true,
            gapActive = false,
            readingTimeMs = minorSkewNow + 30_000L
        )
        val onMinorSkew = detector.update(minorSkewNow, minorSkew, occlusionHistory(), emptyList(), isf, carbRatio, tdd)
        assertThat(onMinorSkew.episodeMinutes).isWithin(1e-9).of(20.0)
    }

    @Test
    fun symmetricCarbAndBolusWindowAvoidsPostWindowBlackoutOnOccludedAnnouncedMeal() {
        val detector = SetFailureDetector()
        val mealCarbs = listOf(AnnouncedCarb(t0, 60.0))
        val occludedMealHistory = history(
            boluses = listOf(
                DeliveredBolus(t0, 6.0),
                DeliveredBolus(t0 + 60 * minMs, 1.5, isSmb = true),
                DeliveredBolus(t0 + 120 * minMs, 1.5, isSmb = true)
            ),
            segments = listOf(
                DeliveredBasalSegment(t0, t0 + 240 * minMs, 2.5)
            )
        )
        var statusAt185: SetFailureStatus? = null
        var minute = 0.0
        while (minute <= 185.0) {
            val status = detector.step(minute, 13.5 + minute * 0.01, occludedMealHistory, mealCarbs)
            if (minute == 185.0) statusAt185 = status
            minute += 5.0
        }
        // At t=185 min, both the t0 6.0 U bolus and t0 60 g carb leave the 180-min window together;
        // excess automated insulin (SMBs + high TBR = 7.5 U) must NOT be cancelled by an unpaired carb credit.
        assertThat(statusAt185!!.cumulativeUnabsorbedUnits).isGreaterThan(6.0)
        assertThat(statusAt185.state).isEqualTo(SetFailureState.DETECTED)
    }

    @Test
    fun clippedOverlappingBasalSegmentsTieBreakByOriginalStartTime() {
        val detector = SetFailureDetector()
        val nowMinute = 200.0
        val earlierLongSegment = DeliveredBasalSegment(t0 - 120 * minMs, t0 + 210 * minMs, 0.5)
        val laterOverrideSegment = DeliveredBasalSegment(t0 - 30 * minMs, t0 + 210 * minMs, 3.0)
        // Put later override FIRST so a clipped startMs tie-break would wrongly pick the earlier 0.5 U/h segment.
        val overlappingHistory = history(segments = listOf(laterOverrideSegment, earlierLongSegment))
        val status = detector.step(nowMinute, 13.0, overlappingHistory)
        // 3.0 U/h over 3 h = 9.0 U delivered vs 3.0 U scheduled -> 6.0 U excess.
        assertThat(status.excessDeliveredUnits).isWithin(1e-6).of(6.0)
    }
}
