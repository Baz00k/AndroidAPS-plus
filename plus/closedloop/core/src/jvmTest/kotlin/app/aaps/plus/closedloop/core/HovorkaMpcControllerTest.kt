package app.aaps.plus.closedloop.core

import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import app.aaps.plus.closedloop.core.estimator.EstimatorConfig
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.model.InsulinFormulation
import app.aaps.plus.closedloop.core.model.SubjectPersonalizationInput
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class HovorkaMpcControllerTest {

    private fun basePersonalization(
        basal: Double = 1.0,
        isf: Double = 40.0,
        ic: Double = 10.0,
        target: Double = 105.0
    ) = SubjectPersonalizationInput(
        bodyWeightKg = 75.0,
        configuredTddUnits = 42.0,
        scheduledBasalUph = basal,
        isfMgdlPerU = isf,
        carbRatioGPerU = ic,
        targetGlucoseMgdl = target,
        insulinFormulation = InsulinFormulation(peakMinutes = 75, diaHours = 6.0)
    )

    private fun baseConstraints(basal: Double = 1.0) = MpcConstraints(
        scheduledBasalUph = basal,
        maxBasalUph = 4.0,
        maxDailyBasalUph = 2.0,
        maxBolusUnits = 5.0,
        maxIobUnits = 7.0,
        currentAppIobUnits = 0.0,
        smbAllowed = true
    )

    private fun history(basal: Double = 1.0) = DeliveredInsulinHistory(
        boluses = emptyList(),
        basalSegments = emptyList(),
        scheduledBasalLookup = { basal }
    )

    @Test
    fun suddenDropTo68MgdlWithPreExistingPositiveFcSuspendsWithoutSmb() {
        val controller = HovorkaMpcController(nanoTimeProvider = { 0L })
        val t0 = 10_000L * 60_000L
        val pers = basePersonalization()
        val hist = history()

        // Establish positive F_c from rising glucose.
        for (step in 0..4) {
            val now = t0 + step * 5 * 60_000L
            val bg = 105.0 + step * 12.0
            controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = pers,
                    measurement = EstimatorMeasurement(now, bg, isNewReading = true, gapActive = false, readingTimeMs = now),
                    insulinHistory = hist,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints()
                )
            )
        }
        assertThat(controller.lastSnapshot()!!.glucoseFluxCorrectionMmolPerMin).isGreaterThan(0.05)

        // Sudden drop from ~153 -> 68 mg/dL (3.77 mmol/L <= 4.3 mmol/L): must hard-suspend with zero SMB.
        val dropTime = t0 + 25 * 60_000L
        val dropResult = controller.step(
            HovorkaCycleRequest(
                nowMs = dropTime,
                personalization = pers,
                measurement = EstimatorMeasurement(dropTime, 68.0, isNewReading = true, gapActive = false, readingTimeMs = dropTime),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints()
            )
        )
        assertThat(dropResult.command.valid).isTrue()
        assertThat(dropResult.command.rateUph).isWithin(1e-9).of(0.0)
        assertThat(dropResult.command.bolusUnits).isNull()
        assertThat(dropResult.estimatorSnapshot!!.glucoseFluxCorrectionMmolPerMin).isAtMost(0.0)
    }

    @Test
    fun suddenDropTo68MgdlAfterFifteenMinuteCgmGapSuspendsWithoutSmb() {
        val controller = HovorkaMpcController(nanoTimeProvider = { 0L })
        val t0 = 20_000L * 60_000L
        val pers = basePersonalization()
        val hist = history()

        controller.step(
            HovorkaCycleRequest(
                nowMs = t0,
                personalization = pers,
                measurement = EstimatorMeasurement(t0, 115.0, isNewReading = true, gapActive = false, readingTimeMs = t0),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints()
            )
        )
        for (step in 1..3) {
            val now = t0 + step * 5 * 60_000L
            controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = pers,
                    measurement = EstimatorMeasurement(now, null, isNewReading = false, gapActive = true),
                    insulinHistory = hist,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints()
                )
            )
        }
        val resumeTime = t0 + 20 * 60_000L
        val res = controller.step(
            HovorkaCycleRequest(
                nowMs = resumeTime,
                personalization = pers,
                measurement = EstimatorMeasurement(resumeTime, 68.0, isNewReading = true, gapActive = false, readingTimeMs = resumeTime),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints()
            )
        )
        assertThat(res.command.valid).isTrue()
        assertThat(res.command.rateUph).isWithin(1e-9).of(0.0)
        assertThat(res.command.bolusUnits).isNull()
    }

    @Test
    fun dropBelowHypoFloorCapsTbrAtScheduledBasalAndSuppressesSmb() {
        val controller = HovorkaMpcController(nanoTimeProvider = { 0L })
        val t0 = 25_000L * 60_000L
        val pers = basePersonalization(basal = 1.0)
        val hist = history(1.0)
        controller.step(
            HovorkaCycleRequest(
                nowMs = t0,
                personalization = pers,
                measurement = EstimatorMeasurement(t0, 115.0, isNewReading = true, gapActive = false, readingTimeMs = t0),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints(1.0)
            )
        )
        val next = t0 + 5 * 60_000L
        val res = controller.step(
            HovorkaCycleRequest(
                nowMs = next,
                personalization = pers,
                measurement = EstimatorMeasurement(next, 79.0, isNewReading = true, gapActive = false, readingTimeMs = next),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints(1.0)
            )
        )
        assertThat(res.command.valid).isTrue()
        assertThat(res.command.bolusUnits).isNull()
        assertThat(res.command.rateUph!!).isAtMost(1.0 + 1e-9)
    }

    @Test
    fun diurnalProfileTransitionUpdatesBaseEquilibriumWithoutWipingEkfOrSlowAdaptation() {
        val config = HovorkaControllerConfig(
            estimator = EstimatorConfig(
                slowAdaptationEnabled = true,
                slowAdaptationCadenceMinutes = 60,
                slowAdaptationMinCleanSamples = 8
            )
        )
        val controller = HovorkaMpcController(config, nanoTimeProvider = { 0L })
        val t0 = 30_000L * 60_000L
        val morningPers = basePersonalization(basal = 0.8, isf = 42.0, ic = 11.0)
        val histMorning = history(0.8)

        // Run 75 min of gently low fasting readings so EKF covariance converges and slow adapter shifts pSens > 0.
        for (step in 0..15) {
            val now = t0 + step * 5 * 60_000L
            val bg = 105.0 - step * 0.8
            controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = morningPers,
                    measurement = EstimatorMeasurement(now, bg, isNewReading = true, gapActive = false, readingTimeMs = now),
                    insulinHistory = histMorning,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints(0.8)
                )
            )
        }
        val beforeTransition = controller.lastSnapshot()!!
        val covCBefore = beforeTransition.covarianceDiag[2]
        assertThat(covCBefore).isLessThan(0.5)
        assertThat(beforeTransition.glucoseFluxCorrectionMmolPerMin).isLessThan(-0.01)

        // Diurnal schedule transition: basal 0.8 -> 1.25 U/h, ISF 42 -> 34, IC 11 -> 9.
        val noonPers = basePersonalization(basal = 1.25, isf = 34.0, ic = 9.0)
        val histNoon = history(1.25)
        val tNoon = t0 + 80 * 60_000L
        val after = controller.step(
            HovorkaCycleRequest(
                nowMs = tNoon,
                personalization = noonPers,
                measurement = EstimatorMeasurement(tNoon, 92.0, isNewReading = true, gapActive = false, readingTimeMs = tNoon),
                insulinHistory = histNoon,
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints(1.25)
            )
        )
        assertThat(after.prior!!.fastingSteadyState.basalUph).isWithin(1e-3).of(1.25)
        val snapAfter = after.estimatorSnapshot!!
        // Estimator must NOT have cold-started (cold start resets C variance to ~1.0 and F_c to 0.0).
        assertThat(snapAfter.covarianceDiag[2]).isLessThan(0.3)
        assertThat(snapAfter.glucoseFluxCorrectionMmolPerMin).isLessThan(-0.01)
        assertThat(snapAfter.deviates.pSens).isAtLeast(beforeTransition.deviates.pSens - 1e-6)
    }

    @Test
    fun diurnalProfileTransitionChangingVgPreservesPlasmaGlucoseContinuityWithoutUnprovokedSmb() {
        val controller = HovorkaMpcController(nanoTimeProvider = { 0L })
        val t0 = 35_000L * 60_000L
        // Same ISF and basal, diurnal IC change crossing the vGPerKgL adaptation threshold
        // (high IC -> larger vGPerKgL; low IC -> smaller vGPerKgL).
        val morningPers = basePersonalization(basal = 1.0, isf = 40.0, ic = 18.0)
        val afternoonPers = basePersonalization(basal = 1.0, isf = 40.0, ic = 6.0)
        val hist = history(1.0)

        for (step in 0..8) {
            val now = t0 + step * 5 * 60_000L
            controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = morningPers,
                    measurement = EstimatorMeasurement(now, 115.0, isNewReading = true, gapActive = false, readingTimeMs = now),
                    insulinHistory = hist,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 110.0,
                    targetMaxMgdl = 120.0,
                    constraints = baseConstraints(1.0)
                )
            )
        }
        val before = controller.lastSnapshot()!!
        val beforeVg = before.adaptedParameters.vGPerKgL

        val tShift = t0 + 45 * 60_000L
        val shifted = controller.step(
            HovorkaCycleRequest(
                nowMs = tShift,
                personalization = afternoonPers,
                measurement = EstimatorMeasurement(tShift, 115.0, isNewReading = true, gapActive = false, readingTimeMs = tShift),
                insulinHistory = hist,
                announcedCarbs = emptyList(),
                targetMinMgdl = 110.0,
                targetMaxMgdl = 120.0,
                constraints = baseConstraints(1.0)
            )
        )
        val after = shifted.estimatorSnapshot!!
        assertThat(after.adaptedParameters.vGPerKgL).isLessThan(beforeVg - 1e-3)
        // Concentration G = Q1 / V_G must stay continuous (~6.38 mmol/L = 115 mg/dL), not jump +25..56%.
        val beforeG = before.state.plasmaGlucoseMmol(before.adaptedParameters)
        val afterG = after.state.plasmaGlucoseMmol(after.adaptedParameters)
        assertThat(afterG).isWithin(0.15).of(beforeG)
        assertThat(shifted.command.bolusUnits ?: 0.0).isEqualTo(0.0)
    }

    @Test
    fun nonPositiveMeasuredGlucoseIsRejectedAsInvalidInput() {
        val controller = HovorkaMpcController(nanoTimeProvider = { 0L })
        val t0 = 40_000L * 60_000L
        for (badBg in listOf(0.0, -15.0)) {
            val res = controller.step(
                HovorkaCycleRequest(
                    nowMs = t0,
                    personalization = basePersonalization(),
                    measurement = EstimatorMeasurement(t0, badBg, isNewReading = true, gapActive = false, readingTimeMs = t0),
                    insulinHistory = history(),
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints()
                )
            )
            assertThat(res.command.valid).isFalse()
            assertThat(res.command.limitingFactor).isEqualTo("NON_FINITE_INPUT")
        }
    }

    @Test
    fun identityChangeResetsSetFailureDetectorUamTrackerAndLastKnownCgm() {
        val controller = HovorkaMpcController(
            HovorkaControllerConfig(
                setFailure = app.aaps.plus.closedloop.core.safety.SetFailureConfig(
                    minEpisodeMinutesForSuspected = 10,
                    minEpisodeMinutesForDetected = 20,
                    minSuspectedUnabsorbedUnits = 0.5,
                    minDetectedUnabsorbedUnits = 1.0
                )
            ),
            nanoTimeProvider = { 0L }
        )
        val t0 = 50_000L * 60_000L
        val persA = basePersonalization()
        val heavyHistory = DeliveredInsulinHistory(
            boluses = listOf(
                app.aaps.plus.closedloop.core.estimator.DeliveredBolus(t0 + 5 * 60_000L, 4.0, isSmb = true)
            ),
            basalSegments = listOf(
                app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment(t0, t0 + 60 * 60_000L, 3.0)
            ),
            scheduledBasalLookup = { 1.0 }
        )
        for (step in 0..5) {
            val now = t0 + step * 5 * 60_000L
            controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = persA,
                    measurement = EstimatorMeasurement(now, 245.0 + step * 4.0, true, false, readingTimeMs = now),
                    insulinHistory = heavyHistory,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints()
                )
            )
        }
        assertThat(controller.currentSetFailureStatus().state)
            .isEqualTo(app.aaps.plus.closedloop.core.safety.SetFailureState.DETECTED)
        assertThat(controller.currentUamStatus().phase)
            .isEqualTo(app.aaps.plus.closedloop.core.uam.UamPhase.INACTIVE)

        // Change IdentityKey (bodyWeightKg 75 -> 85 kg): must reset SetFailureDetector, UamTracker, and lastKnownCgm.
        val persB = persA.copy(bodyWeightKg = 85.0)
        val tNew = t0 + 30 * 60_000L
        val afterIdentityChange = controller.step(
            HovorkaCycleRequest(
                nowMs = tNew,
                personalization = persB,
                measurement = EstimatorMeasurement(tNew, null, isNewReading = false, gapActive = true),
                insulinHistory = history(),
                announcedCarbs = emptyList(),
                targetMinMgdl = 100.0,
                targetMaxMgdl = 110.0,
                constraints = baseConstraints()
            )
        )
        assertThat(afterIdentityChange.setFailureStatus!!.state)
            .isEqualTo(app.aaps.plus.closedloop.core.safety.SetFailureState.OK)
        assertThat(afterIdentityChange.uamStatus!!.phase)
            .isEqualTo(app.aaps.plus.closedloop.core.uam.UamPhase.INACTIVE)
        // Because lastKnownCgm was cleared (no high lastKnownCgm from persA), stale fallback uses persB's state cleanly.
        assertThat(afterIdentityChange.safetyResult!!.violations)
            .contains(app.aaps.plus.closedloop.core.safety.SafetyViolation.STALE_OR_MISSING_CGM)
    }

    @Test
    fun occlusionDetectedDeactivatesPriorRisingUamStatusCleanly() {
        val controller = HovorkaMpcController(
            HovorkaControllerConfig(
                setFailure = app.aaps.plus.closedloop.core.safety.SetFailureConfig(
                    minEpisodeMinutesForSuspected = 10,
                    minEpisodeMinutesForDetected = 15,
                    minSuspectedUnabsorbedUnits = 0.5,
                    minDetectedUnabsorbedUnits = 1.0
                )
            ),
            nanoTimeProvider = { 0L }
        )
        val t0 = 60_000L * 60_000L
        val pers = basePersonalization()
        val heavyHistory = DeliveredInsulinHistory(
            boluses = listOf(
                app.aaps.plus.closedloop.core.estimator.DeliveredBolus(t0 + 10 * 60_000L, 4.0, isSmb = true)
            ),
            basalSegments = listOf(
                app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment(t0, t0 + 60 * 60_000L, 3.0)
            ),
            scheduledBasalLookup = { 1.0 }
        )
        val bgs = listOf(120.0, 145.0, 180.0, 220.0, 240.0, 255.0, 270.0, 285.0)
        var sawRising = false
        var sawDetected = false
        bgs.forEachIndexed { idx, bg ->
            val now = t0 + idx * 5 * 60_000L
            val res = controller.step(
                HovorkaCycleRequest(
                    nowMs = now,
                    personalization = pers,
                    measurement = EstimatorMeasurement(now, bg, true, false, readingTimeMs = now),
                    insulinHistory = heavyHistory,
                    announcedCarbs = emptyList(),
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0,
                    constraints = baseConstraints()
                )
            )
            if (res.uamStatus!!.phase == app.aaps.plus.closedloop.core.uam.UamPhase.RISING) sawRising = true
            if (res.setFailureStatus!!.state == app.aaps.plus.closedloop.core.safety.SetFailureState.DETECTED) {
                sawDetected = true
                assertThat(controller.currentUamStatus().phase)
                    .isEqualTo(app.aaps.plus.closedloop.core.uam.UamPhase.INACTIVE)
            }
        }
        assertThat(sawRising).isTrue()
        assertThat(sawDetected).isTrue()
    }
}
