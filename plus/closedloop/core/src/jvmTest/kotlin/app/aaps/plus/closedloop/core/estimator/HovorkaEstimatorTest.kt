package app.aaps.plus.closedloop.core.estimator

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.model.HovorkaIntegrator
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaState
import app.aaps.plus.closedloop.core.model.HovorkaSteadyStateSolver
import app.aaps.plus.closedloop.core.model.Rk4Scratch
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.exp

class HovorkaEstimatorTest {

    private val baseParameters = HovorkaParameters(bwKg = 70.0)
    private val estimatorConfig = EstimatorConfig(slowAdaptationEnabled = false)

    private fun steady() = HovorkaSteadyStateSolver.solveForTargetGlucose(baseParameters, 6.0)

    private fun measurement(timeMs: Long, glucoseMmolL: Double) = EstimatorMeasurement(
        timeMs = timeMs,
        glucoseMgdl = HovorkaUnits.mmolToMgdl(glucoseMmolL),
        isNewReading = true,
        gapActive = false
    )

    private fun history(
        basalUph: Double,
        boluses: List<DeliveredBolus> = emptyList(),
        segments: List<DeliveredBasalSegment> = emptyList(),
        historyStartMs: Long? = null
    ) = DeliveredInsulinHistory(
        boluses = boluses,
        basalSegments = segments,
        scheduledBasalLookup = { basalUph },
        historyStartMs = historyStartMs
    )

    @Test
    fun singleBolusEntersS1OnceAcrossRepeatedCyclesAndMatchesFreshRebuild() {
        val params = baseParameters
        val t0 = 10_000L * 60_000L
        val bolus = DeliveredBolus(t0, 2.0)
        val delivered = history(0.0, listOf(bolus))
        val propagator = InsulinHistoryPropagator()

        val first = propagator.propagateTo(t0, delivered, params)
        assertThat(first.rebuiltFromWindow).isTrue()
        assertThat(first.insulinState.s1).isWithin(1e-9).of(2000.0)

        var previousS1 = first.insulinState.s1
        for (minute in 1..12) {
            val result = propagator.propagateTo(t0 + minute * 60_000L, delivered, params)
            assertThat(result.rebuiltFromWindow).isFalse()
            assertThat(result.insulinState.s1).isLessThan(previousS1)
            assertThat(result.insulinState.s1).isLessThan(2000.0)
            previousS1 = result.insulinState.s1
        }

        val now = t0 + 12 * 60_000L
        val repeated = propagator.propagateTo(now, delivered, params)
        assertThat(repeated.rebuiltFromWindow).isFalse()
        assertThat(repeated.insulinState.s1).isWithin(1e-9).of(previousS1)

        val fresh = InsulinHistoryPropagator().propagateTo(now, delivered, params)
        assertThat(repeated.insulinState.s1).isWithin(1e-6).of(fresh.insulinState.s1)
        assertThat(repeated.insulinState.s2).isWithin(1e-6).of(fresh.insulinState.s2)
        assertThat(repeated.insulinState.i).isWithin(1e-6).of(fresh.insulinState.i)
        assertThat(repeated.insulinState.x1).isWithin(1e-6).of(fresh.insulinState.x1)
        assertThat(repeated.insulinState.x2).isWithin(1e-6).of(fresh.insulinState.x2)
        assertThat(repeated.insulinState.x3).isWithin(1e-6).of(fresh.insulinState.x3)
        assertThat(repeated.insulinState.x1).isGreaterThan(0.0)
    }

    @Test
    fun retroactiveHistoryReconciliationRebuildsInsulinStatesAccurately() {
        val params = baseParameters
        val t0 = 1_000L * 60_000L
        val bolusTime = t0 + 10 * 60_000L
        val now = t0 + 40 * 60_000L
        val propagator = InsulinHistoryPropagator()

        val empty = history(0.0)
        val before = propagator.propagateTo(now, empty, params)
        assertThat(before.rebuiltFromWindow).isTrue()
        assertThat(before.insulinState.s1).isWithin(1e-9).of(0.0)

        val twoUnits = history(0.0, listOf(DeliveredBolus(bolusTime, 2.0)))
        val reconciled = propagator.propagateTo(now, twoUnits, params)
        assertThat(reconciled.rebuiltFromWindow).isTrue()
        val expectedS1At30Min = 2000.0 * exp(-30.0 / params.tMaxIMin)
        assertThat(reconciled.insulinState.s1).isWithin(2.0).of(expectedS1At30Min)
        assertThat(reconciled.insulinState.x1).isGreaterThan(0.0)

        val fresh = InsulinHistoryPropagator().propagateTo(now, twoUnits, params)
        assertThat(reconciled.insulinState.s1).isWithin(1e-9).of(fresh.insulinState.s1)
        assertThat(reconciled.insulinState.s2).isWithin(1e-9).of(fresh.insulinState.s2)
        assertThat(reconciled.insulinState.i).isWithin(1e-9).of(fresh.insulinState.i)
        assertThat(reconciled.insulinState.x1).isWithin(1e-9).of(fresh.insulinState.x1)

        val partial = history(0.0, listOf(DeliveredBolus(bolusTime, 1.0)))
        val reconciledPartial = propagator.propagateTo(now, partial, params)
        assertThat(reconciledPartial.rebuiltFromWindow).isTrue()
        assertThat(reconciledPartial.insulinState.s1).isWithin(1.0).of(1000.0 * exp(-30.0 / params.tMaxIMin))

        val moved = history(0.0, listOf(DeliveredBolus(t0 + 5 * 60_000L, 2.0)))
        val reconciledMoved = propagator.propagateTo(now, moved, params)
        assertThat(reconciledMoved.rebuiltFromWindow).isTrue()
        assertThat(reconciledMoved.insulinState.s1)
            .isWithin(1.0)
            .of(2000.0 * exp(-35.0 / params.tMaxIMin))
    }

    @Test
    fun ekfTracksSteadyStateWithoutFluxDrift() {
        val steadyState = steady()
        val basalUph = steadyState.basalUph
        val delivered = history(basalUph)
        val estimator = HovorkaEkfEstimator(baseParameters, estimatorConfig)
        val t0 = 5_000L * 60_000L

        var last: EstimatorSnapshot? = null
        for (step in 0..11) {
            val now = t0 + step * 5 * 60_000L
            last = estimator.update(measurement(now, steadyState.targetGlucoseMmol), delivered, emptyList())
            assertThat(last.state.allFinite()).isTrue()
        }
        val snapshot = last!!
        assertThat(abs(snapshot.glucoseFluxCorrectionMmolPerMin)).isLessThan(1e-3)
        assertThat(snapshot.state.c).isWithin(1e-2).of(steadyState.targetGlucoseMmol)
        assertThat(snapshot.state.q1).isWithin(1e-1).of(steadyState.state.q1)
        assertThat(snapshot.deviates).isEqualTo(ParameterDeviates())
        assertThat(snapshot.rebuiltHistory).isFalse()
        assertThat(snapshot.covarianceDiag.all { it.isFinite() && it > 0.0 }).isTrue()
        assertThat(snapshot.historyCoverageMinutes).isWithin(1e-9).of(600.0)
    }

    @Test
    fun ekfEstimatesPositiveFluxForUnannouncedMealAndDecaysAfterwards() {
        val params = baseParameters
        val steadyState = steady()
        val basalUph = steadyState.basalUph
        val delivered = history(basalUph)
        val estimator = HovorkaEkfEstimator(params, estimatorConfig)
        val scratch = Rk4Scratch()
        val t0 = 8_000L * 60_000L
        val plant = steadyState.state.toDoubleArray()
        val measurementAtStart = HovorkaUnits.mmolToMgdl(plant[HovorkaState.IDX_C])
        estimator.update(
            EstimatorMeasurement(t0, measurementAtStart, isNewReading = true, gapActive = false),
            delivered,
            emptyList()
        )

        plant[HovorkaState.IDX_D1] += HovorkaUnits.gramsToMmol(60.0) * params.aG
        val fcMax = EstimatorConfig().fcMaxPerKgMmolPerMin * params.bwKg
        var maxFc = 0.0
        var lastFc = 0.0
        for (step in 1..84) {
            HovorkaIntegrator.stepInPlace(
                state = plant,
                params = params,
                durationMinutes = 5.0,
                uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph),
                glucoseFluxCorrectionMmolPerMin = 0.0,
                subSteps = 2,
                scratch = scratch
            )
            val now = t0 + step * 5 * 60_000L
            val snapshot = estimator.update(
                measurement(now, plant[HovorkaState.IDX_C]),
                delivered,
                emptyList()
            )
            assertThat(snapshot.state.allFinite()).isTrue()
            assertThat(snapshot.glucoseFluxCorrectionMmolPerMin).isAtMost(fcMax)
            assertThat(snapshot.glucoseFluxCorrectionMmolPerMin).isAtLeast(-fcMax)
            maxFc = maxOf(maxFc, snapshot.glucoseFluxCorrectionMmolPerMin)
            lastFc = snapshot.glucoseFluxCorrectionMmolPerMin
        }
        assertThat(maxFc).isGreaterThan(0.1)
        assertThat(abs(lastFc)).isLessThan(maxFc * 0.25)
        assertThat(abs(lastFc)).isLessThan(0.1)
    }

    @Test
    fun announcedCarbsEnterGutOnceAndResidualAdaptsToMealMisestimate() {
        val params = baseParameters
        val steadyState = steady()
        val basalUph = steadyState.basalUph
        val delivered = history(basalUph)
        val t0 = 9_000L * 60_000L
        val carbs = listOf(AnnouncedCarb(t0, 50.0))
        val estimator = HovorkaEkfEstimator(params, estimatorConfig)
        val initial = estimator.update(measurement(t0, steadyState.targetGlucoseMmol), delivered, carbs)
        val expectedD1 = HovorkaUnits.gramsToMmol(50.0) * params.aG
        assertThat(initial.state.d1).isWithin(1e-6).of(expectedD1)
        assertThat(initial.state.d2).isWithin(1e-9).of(0.0)

        val afterFive = estimator.update(
            measurement(t0 + 5 * 60_000L, steadyState.targetGlucoseMmol),
            delivered,
            carbs
        )
        val decay = exp(-5.0 / params.tMaxGMin)
        val expectedD1After = expectedD1 * decay
        val expectedD2After = expectedD1 * (5.0 / params.tMaxGMin) * decay
        assertThat(afterFive.state.d1).isWithin(1e-6).of(expectedD1After)
        assertThat(afterFive.state.d2).isWithin(1e-6).of(expectedD2After)

        fun runMisestimate(actualGrams: Double): List<EstimatorSnapshot> {
            val scratch = Rk4Scratch()
            val est = HovorkaEkfEstimator(params, estimatorConfig)
            val plant = steadyState.state.toDoubleArray()
            val startMs = t0 + 60 * 60_000L
            val announced = listOf(AnnouncedCarb(startMs, 50.0))
            val snapshots = mutableListOf<EstimatorSnapshot>()
            snapshots += est.update(
                measurement(startMs, plant[HovorkaState.IDX_C]),
                delivered,
                announced
            )
            plant[HovorkaState.IDX_D1] += HovorkaUnits.gramsToMmol(actualGrams) * params.aG
            for (step in 1..24) {
                HovorkaIntegrator.stepInPlace(
                    state = plant,
                    params = params,
                    durationMinutes = 5.0,
                    uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph),
                    glucoseFluxCorrectionMmolPerMin = 0.0,
                    subSteps = 2,
                    scratch = scratch
                )
                val now = startMs + step * 5 * 60_000L
                val snap = est.update(
                    measurement(now, plant[HovorkaState.IDX_C]),
                    delivered,
                    announced
                )
                assertThat(snap.state.allFinite()).isTrue()
                assertThat(snap.covarianceDiag.all { it.isFinite() && it > 0.0 }).isTrue()
                snapshots += snap
            }
            return snapshots
        }

        val moreCarbs = runMisestimate(62.5)
        val fewerCarbs = runMisestimate(37.5)
        val maxMore = moreCarbs.maxOf { it.glucoseFluxCorrectionMmolPerMin }
        val minFewer = fewerCarbs.minOf { it.glucoseFluxCorrectionMmolPerMin }
        assertThat(maxMore).isGreaterThan(0.02)
        assertThat(minFewer).isLessThan(-0.02)
        assertThat(maxMore).isGreaterThan(minFewer)
    }

    @Test
    fun cgmGapAdvancesLatentStatesWithoutNaNAndRecoversSmoothly() {
        val params = baseParameters
        val steadyState = steady()
        val basalUph = steadyState.basalUph
        val scratch = Rk4Scratch()
        val t0 = 11_000L * 60_000L
        val plant = steadyState.state.toDoubleArray()
        val bolusTime = t0 + 20 * 60_000L
        val bolus = DeliveredBolus(bolusTime, 1.0)
        val delivered = history(basalUph, listOf(bolus))
        val estimator = HovorkaEkfEstimator(params, estimatorConfig)

        var last: EstimatorSnapshot? = null
        for (step in 0..3) {
            if (step > 0) {
                HovorkaIntegrator.stepInPlace(
                    state = plant,
                    params = params,
                    durationMinutes = 5.0,
                    uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph),
                    glucoseFluxCorrectionMmolPerMin = 0.0,
                    subSteps = 2,
                    scratch = scratch
                )
            }
            val now = t0 + step * 5 * 60_000L
            last = estimator.update(measurement(now, plant[HovorkaState.IDX_C]), delivered, emptyList())
            assertThat(last.state.allFinite()).isTrue()
        }
        val preGap = last!!

        for (step in 1..13) {
            HovorkaIntegrator.stepInPlace(
                state = plant,
                params = params,
                durationMinutes = 5.0,
                uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph),
                glucoseFluxCorrectionMmolPerMin = 0.0,
                subSteps = 2,
                scratch = scratch
            )
            val now = t0 + (step + 3) * 5 * 60_000L
            if (now == bolusTime) plant[HovorkaState.IDX_S1] += 1000.0
            val gapMeasurement = EstimatorMeasurement(
                timeMs = now,
                glucoseMgdl = null,
                isNewReading = false,
                gapActive = true
            )
            val snapshot = estimator.update(gapMeasurement, delivered, emptyList())
            assertThat(snapshot.state.allFinite()).isTrue()
            assertThat(snapshot.glucoseFluxCorrectionMmolPerMin.isFinite()).isTrue()
            assertThat(snapshot.covarianceDiag.all { it.isFinite() && it > 0.0 }).isTrue()
            last = snapshot
        }
        val atResume = last
        assertThat(atResume.state.s1).isGreaterThan(preGap.state.s1)
        assertThat(atResume.state.allFinite()).isTrue()

        for (step in 14..25) {
            HovorkaIntegrator.stepInPlace(
                state = plant,
                params = params,
                durationMinutes = 5.0,
                uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph),
                glucoseFluxCorrectionMmolPerMin = 0.0,
                subSteps = 2,
                scratch = scratch
            )
            val now = t0 + (step + 3) * 5 * 60_000L
            val snapshot = estimator.update(
                measurement(now, plant[HovorkaState.IDX_C]),
                delivered,
                emptyList()
            )
            assertThat(snapshot.state.allFinite()).isTrue()
            assertThat(snapshot.covarianceDiag.all { it.isFinite() && it > 0.0 }).isTrue()
            last = snapshot
        }
        val recovered = last
        assertThat(recovered.state.allFinite()).isTrue()
        assertThat(recovered.state.c).isWithin(1.0).of(plant[HovorkaState.IDX_C])
    }

    @Test
    fun compressionLowIsDownweightedWithoutCorruptingFluxAndSustainedHypoIsTracked() {
        val params = baseParameters
        val steadyState = steady()
        val basalUph = steadyState.basalUph
        val delivered = history(basalUph)
        val t0 = 12_000L * 60_000L
        val trueMmol = steadyState.targetGlucoseMmol

        val compressionEstimator = HovorkaEkfEstimator(params, estimatorConfig)
        compressionEstimator.update(measurement(t0, trueMmol), delivered, emptyList())
        val compressionNow = t0 + 5 * 60_000L
        val dropMgdl = HovorkaUnits.mmolToMgdl(trueMmol) - 40.0
        val compressionSnapshot = compressionEstimator.update(
            EstimatorMeasurement(compressionNow, dropMgdl, isNewReading = true, gapActive = false),
            delivered,
            emptyList()
        )
        assertThat(compressionSnapshot.outlierDownweighted).isTrue()
        assertThat(abs(compressionSnapshot.glucoseFluxCorrectionMmolPerMin)).isLessThan(1e-6)
        assertThat(compressionSnapshot.state.c).isGreaterThan(trueMmol - 1.0)
        assertThat(compressionSnapshot.state.allFinite()).isTrue()

        val sustainedEstimator = HovorkaEkfEstimator(params, estimatorConfig)
        sustainedEstimator.update(measurement(t0, trueMmol), delivered, emptyList())
        var latest = sustainedEstimator.update(
            EstimatorMeasurement(t0 + 5 * 60_000L, dropMgdl, true, false),
            delivered,
            emptyList()
        )
        assertThat(latest.outlierDownweighted).isTrue()
        assertThat(abs(latest.glucoseFluxCorrectionMmolPerMin)).isLessThan(1e-6)
        val sustainedTargetMmol = HovorkaUnits.mgdlToMmol(dropMgdl - 5.0)
        for (tick in 2..8) {
            latest = sustainedEstimator.update(
                EstimatorMeasurement(t0 + tick * 5 * 60_000L, dropMgdl - 5.0, true, false),
                delivered,
                emptyList()
            )
            assertThat(latest.state.allFinite()).isTrue()
            assertThat(latest.covarianceDiag.all { it.isFinite() && it > 0.0 }).isTrue()
        }
        assertThat(latest.glucoseFluxCorrectionMmolPerMin).isLessThan(-1e-4)
        // Linear Huber inflation must converge closely to a sustained real low rather than freezing near euglycaemia.
        assertThat(latest.state.c).isWithin(0.55).of(sustainedTargetMmol)
        assertThat(latest.state.plasmaGlucoseMmol(params)).isLessThan(sustainedTargetMmol + 0.75)
    }

    @Test
    fun lowMeasuredReadingClampsPreExistingPositiveFcToNonPositive() {
        val steadyState = steady()
        val delivered = history(steadyState.basalUph)
        val estimator = HovorkaEkfEstimator(baseParameters, estimatorConfig)
        val t0 = 13_000L * 60_000L
        estimator.update(measurement(t0, 6.0), delivered, emptyList())
        // Drive positive F_c with rising unannounced glucose readings.
        for (step in 1..4) {
            estimator.update(measurement(t0 + step * 5 * 60_000L, 6.0 + step * 0.6), delivered, emptyList())
        }
        val beforeDrop = estimator.lastSnapshot()!!
        assertThat(beforeDrop.glucoseFluxCorrectionMmolPerMin).isGreaterThan(0.05)

        val drop = estimator.update(
            EstimatorMeasurement(t0 + 25 * 60_000L, 68.0, isNewReading = true, gapActive = false),
            delivered,
            emptyList()
        )
        assertThat(drop.glucoseFluxCorrectionMmolPerMin).isAtMost(0.0)
    }

    @Test
    fun duplicateTriggerAtSameTimestampOrReadingTimeDoesNotDoubleUpdateEkfOrSlowAdapter() {
        val steadyState = steady()
        val delivered = history(steadyState.basalUph)
        val config = EstimatorConfig(slowAdaptationEnabled = true, slowAdaptationCadenceMinutes = 60, slowAdaptationMinCleanSamples = 2)
        val estimator = HovorkaEkfEstimator(baseParameters, config)
        val t0 = 14_000L * 60_000L

        estimator.update(
            EstimatorMeasurement(t0, 110.0, isNewReading = true, gapActive = false, readingTimeMs = t0),
            delivered,
            emptyList()
        )
        val first = estimator.update(
            EstimatorMeasurement(t0 + 5 * 60_000L, 128.0, isNewReading = true, gapActive = false, readingTimeMs = t0 + 5 * 60_000L),
            delivered,
            emptyList()
        )
        val fallbackCall = estimator.update(
            EstimatorMeasurement(t0 + 5 * 60_000L, 128.0, isNewReading = true, gapActive = false, readingTimeMs = t0 + 5 * 60_000L),
            delivered,
            emptyList()
        )
        assertThat(fallbackCall.state.q1).isEqualTo(first.state.q1)
        assertThat(fallbackCall.state.q2).isEqualTo(first.state.q2)
        assertThat(fallbackCall.state.c).isEqualTo(first.state.c)
        assertThat(fallbackCall.glucoseFluxCorrectionMmolPerMin).isEqualTo(first.glucoseFluxCorrectionMmolPerMin)
        for (i in first.covarianceDiag.indices) {
            assertThat(fallbackCall.covarianceDiag[i]).isEqualTo(first.covarianceDiag[i])
        }
        assertThat(fallbackCall.innovationMmolL).isEqualTo(0.0)

        // Later evaluation time with the SAME source readingTimeMs also skips measurement assimilation.
        val sameReadingLater = estimator.update(
            EstimatorMeasurement(t0 + 6 * 60_000L, 128.0, isNewReading = true, gapActive = false, readingTimeMs = t0 + 5 * 60_000L),
            delivered,
            emptyList()
        )
        assertThat(sameReadingLater.innovationMmolL).isEqualTo(0.0)
        assertThat(sameReadingLater.covarianceDiag[2]).isGreaterThan(first.covarianceDiag[2])
    }

    @Test
    fun retroactiveZeroRateSuspendEditTriggersRebuildAndSubMinuteSegmentsIntegrateAccurately() {
        val params = baseParameters
        val t0 = 15_000L * 60_000L
        val now = t0 + 60 * 60_000L
        val propagator = InsulinHistoryPropagator()

        val shortSuspend = history(
            basalUph = 1.2,
            segments = listOf(DeliveredBasalSegment(t0 + 10 * 60_000L, t0 + 25 * 60_000L, 0.0))
        )
        val first = propagator.propagateTo(now, shortSuspend, params)
        assertThat(first.rebuiltFromWindow).isTrue()

        // Extending a 0.0 U/h suspend leaves rate*duration = 0 unchanged, so content/duration hashing must catch it.
        val longerSuspend = history(
            basalUph = 1.2,
            segments = listOf(DeliveredBasalSegment(t0 + 10 * 60_000L, t0 + 45 * 60_000L, 0.0))
        )
        val second = propagator.propagateTo(now, longerSuspend, params)
        assertThat(second.rebuiltFromWindow).isTrue()
        assertThat(second.insulinState.s1).isLessThan(first.insulinState.s1 - 50.0)

        // Mid-minute segment [00:00:30, 00:05:30) must deliver exact 5.0 min at 3.0 U/h + 1.0 min at 1.0 U/h.
        val subStart = 16_000L * 60_000L
        val midMinuteHistory = history(
            basalUph = 1.0,
            segments = listOf(DeliveredBasalSegment(subStart + 30_000L, subStart + 330_000L, 3.0))
        )
        val subProp = InsulinHistoryPropagator(lookbackMinutes = 60)
        subProp.propagateTo(subStart, history(1.0), params)
        val afterMid = subProp.propagateTo(subStart + 6 * 60_000L, midMinuteHistory, params)

        // Compare against aligned 5-min segment [00:00:00, 00:05:00) at 3.0 U/h + [00:05:00, 00:06:00) at 1.0 U/h.
        val alignedProp = InsulinHistoryPropagator(lookbackMinutes = 60)
        alignedProp.propagateTo(subStart, history(1.0), params)
        val afterAligned = alignedProp.propagateTo(
            subStart + 6 * 60_000L,
            history(1.0, segments = listOf(DeliveredBasalSegment(subStart, subStart + 300_000L, 3.0))),
            params
        )
        // Mid-minute TBR ended 30s closer to now, so its remaining S1 must be slightly higher than the earlier aligned TBR
        // and far higher than pure 1.0 U/h basal.
        val basalOnlyProp = InsulinHistoryPropagator(lookbackMinutes = 60)
        basalOnlyProp.propagateTo(subStart, history(1.0), params)
        val basalOnly = basalOnlyProp.propagateTo(subStart + 6 * 60_000L, history(1.0), params)
        assertThat(afterMid.insulinState.s1).isGreaterThan(afterAligned.insulinState.s1)
        assertThat(afterMid.insulinState.s1).isWithin(5.0).of(afterAligned.insulinState.s1)
        assertThat(afterMid.insulinState.s1).isGreaterThan(basalOnly.insulinState.s1 + 120.0)
    }

    @Test
    fun slowAdapterRejectsUnannouncedMealSpikesFromFastingAndCapsMultiDayPauseStep() {
        val base = baseParameters
        val config = EstimatorConfig()
        val unannouncedAdapter = SlowParameterAdapter(base, config)
        val startMs = 3_000L * 60_000L
        var g = 5.8
        for (minute in 0..(2 * 24 * 60) step 5) {
            val minuteOfDay = minute % 1440
            val inUnannouncedMeal = minuteOfDay in 480..600 || minuteOfDay in 780..900 || minuteOfDay in 1140..1260
            val fc = if (inUnannouncedMeal) 0.55 else 0.0
            g = if (inUnannouncedMeal) minOf(9.2, g + 0.20) else maxOf(5.8, g - 0.15)
            unannouncedAdapter.recordCycle(
                timeMs = startMs + minute * 60_000L,
                fcMmolPerMin = fc,
                gutMassMmol = 0.0,
                glucoseMmolL = g,
                isCleanMeasurement = true
            )
        }
        assertThat(unannouncedAdapter.currentDeviates().pSens).isAtLeast(-0.02)

        // After a 5-day gap, the single-update step must still respect the 1-day max step cap (<= 0.50 SD).
        val gapAdapter = SlowParameterAdapter(base, config)
        val t0 = 5_000L * 60_000L
        gapAdapter.recordCycle(t0, -0.20, 0.0, 6.0, isCleanMeasurement = true)
        val fiveDaysLater = t0 + 5L * 86_400_000L
        for (step in 0..40) {
            gapAdapter.recordCycle(
                timeMs = fiveDaysLater + step * 5 * 60_000L,
                fcMmolPerMin = -0.20,
                gutMassMmol = 0.0,
                glucoseMmolL = 6.0,
                isCleanMeasurement = true
            )
        }
        assertThat(gapAdapter.currentDeviates().pSens).isGreaterThan(0.0)
        assertThat(gapAdapter.currentDeviates().pSens).isAtMost(config.slowAdaptationMaxDailyStepSd + 1e-9)
    }

    @Test
    fun onRestartDeterministicallyRebuildsInsulinStatesWithoutDoubleCounting() {
        val params = baseParameters
        val t0 = 20_000L * 60_000L
        val bolusTime = t0 + 10 * 60_000L
        val now = t0 + 40 * 60_000L
        val delivered = history(0.0, listOf(DeliveredBolus(bolusTime, 2.0)))

        val estimator = HovorkaEkfEstimator(params, estimatorConfig)
        estimator.update(measurement(t0, 6.0), delivered, emptyList())
        estimator.update(measurement(t0 + 20 * 60_000L, 6.0), delivered, emptyList())
        val beforeRestart = estimator.update(measurement(now, 6.0), delivered, emptyList())
        estimator.onRestart()
        val afterRestart = estimator.update(measurement(now, 6.0), delivered, emptyList())
        val fresh = HovorkaEkfEstimator(params, estimatorConfig).update(measurement(now, 6.0), delivered, emptyList())

        val expectedS1 = 2000.0 * exp(-30.0 / params.tMaxIMin)
        assertThat(afterRestart.state.s1).isWithin(2.0).of(expectedS1)
        assertThat(afterRestart.state.s1).isLessThan(2000.0)
        assertThat(afterRestart.state.allFinite()).isTrue()

        assertThat(afterRestart.state.s1).isWithin(1e-9).of(fresh.state.s1)
        assertThat(afterRestart.state.s2).isWithin(1e-9).of(fresh.state.s2)
        assertThat(afterRestart.state.i).isWithin(1e-9).of(fresh.state.i)
        assertThat(afterRestart.state.x1).isWithin(1e-9).of(fresh.state.x1)
        assertThat(afterRestart.state.x2).isWithin(1e-9).of(fresh.state.x2)
        assertThat(afterRestart.state.x3).isWithin(1e-9).of(fresh.state.x3)
        assertThat(afterRestart.state.s1).isWithin(1e-6).of(beforeRestart.state.s1)
        assertThat(afterRestart.rebuiltHistory).isTrue()
    }

    @Test
    fun slowAdapterSeparatesMealTransientsFromSustainedMultiDayAdaptation() {
        val base = baseParameters
        val config = EstimatorConfig()
        val mealAdapter = SlowParameterAdapter(base, config)
        val startMs = 1_000L * 60_000L
        var anyUpdate = false
        for (minute in 0..360 step 5) {
            val duringMeal = minute <= 120
            val updated = mealAdapter.recordCycle(
                timeMs = startMs + minute * 60_000L,
                fcMmolPerMin = if (duringMeal) 0.2 else 0.0,
                gutMassMmol = if (duringMeal) 20.0 else 0.0,
                glucoseMmolL = 6.0,
                isCleanMeasurement = true
            )
            anyUpdate = anyUpdate || updated
        }
        assertThat(anyUpdate).isFalse()
        assertThat(mealAdapter.currentDeviates()).isEqualTo(ParameterDeviates())
        assertThat(mealAdapter.currentParameters()).isEqualTo(base)

        val tddAdapter = SlowParameterAdapter(base, config)
        val dayStartMs = 2_000L * 60_000L
        for (minute in 0..(4 * 24 * 60) step 5) {
            tddAdapter.recordCycle(
                timeMs = dayStartMs + minute * 60_000L,
                fcMmolPerMin = -0.09,
                gutMassMmol = 0.0,
                glucoseMmolL = 6.0,
                isCleanMeasurement = true
            )
        }
        val adapted = tddAdapter.currentDeviates()
        assertThat(adapted.pSens).isGreaterThan(0.5)
        assertThat(adapted.pSens).isAtMost(ParameterDeviates.MAX_ABS_DEVIATE)
        assertThat(tddAdapter.currentParameters().sItPerMinPerMuL).isGreaterThan(base.sItPerMinPerMuL)
        assertThat(tddAdapter.currentParameters().sIePerMuL).isGreaterThan(base.sIePerMuL)

        val clamped = mealAdapter.applyDeviates(
            base,
            ParameterDeviates(pSens = 10.0, pEgp = -10.0, pF01 = 10.0, pTmaxI = -10.0, pAg = 10.0)
        )
        assertThat(clamped.egp0PerKgMmolPerMin)
            .isAtLeast(HovorkaParameters.MIN_EGP0_PER_KG + 1e-4)
        assertThat(clamped.egp0PerKgMmolPerMin)
            .isAtMost(HovorkaParameters.MAX_EGP0_PER_KG - 1e-4)
        assertThat(clamped.aG).isAtLeast(0.50)
        assertThat(clamped.aG).isAtMost(1.15)
        assertThat(clamped.sItPerMinPerMuL).isGreaterThan(0.0)
        assertThat(clamped.f01PerKgMmolPerMin).isGreaterThan(0.0)
        assertThat(clamped.tMaxIMin).isGreaterThan(0.0)
    }

    @Test
    fun ekfRejectsFutureDatedAndStaleDelayedReadingsWithoutPoisoningHighWaterMark() {
        val ss = steady()
        val estimator = HovorkaEkfEstimator(baseParameters)
        val hist = history(ss.basalUph)
        val t0 = 10_000L * 60_000L

        estimator.update(measurement(t0, 6.0), hist, emptyList())
        val baseSnap = estimator.update(measurement(t0 + 5 * 60_000L, 6.0), hist, emptyList())

        // Future-dated reading (+10 min beyond now) must NOT assimilate or poison lastAssimilatedReadingTimeMs.
        val tFuture = t0 + 10 * 60_000L
        val futureSnap = estimator.update(
            EstimatorMeasurement(
                timeMs = tFuture,
                glucoseMgdl = HovorkaUnits.mmolToMgdl(12.0),
                isNewReading = true,
                gapActive = false,
                readingTimeMs = tFuture + 10 * 60_000L
            ),
            hist,
            emptyList()
        )
        assertThat(futureSnap.innovationMmolL).isWithin(1e-12).of(0.0)
        assertThat(futureSnap.state.c).isWithin(0.1).of(baseSnap.state.c)

        // Stale delayed reading (20 min old > 12 min cutoff) must NOT assimilate at nowMs as if current.
        val tStale = t0 + 15 * 60_000L
        val staleSnap = estimator.update(
            EstimatorMeasurement(
                timeMs = tStale,
                glucoseMgdl = HovorkaUnits.mmolToMgdl(11.0),
                isNewReading = true,
                gapActive = false,
                readingTimeMs = tStale - 20 * 60_000L
            ),
            hist,
            emptyList()
        )
        assertThat(staleSnap.innovationMmolL).isWithin(1e-12).of(0.0)

        // Next valid reading at t0 + 20m MUST assimilate cleanly (high-water mark was NOT poisoned).
        val tValid = t0 + 20 * 60_000L
        val validSnap = estimator.update(measurement(tValid, 7.5), hist, emptyList())
        assertThat(validSnap.innovationMmolL).isGreaterThan(0.5)
        assertThat(validSnap.state.c).isGreaterThan(6.5)

        // Minor forward skew (+30 s <= 60 s) is accepted and clamped to nowMs without blocking the next reading.
        val tSkew = t0 + 25 * 60_000L
        val skewSnap = estimator.update(
            EstimatorMeasurement(
                timeMs = tSkew,
                glucoseMgdl = HovorkaUnits.mmolToMgdl(7.8),
                isNewReading = true,
                gapActive = false,
                readingTimeMs = tSkew + 30_000L
            ),
            hist,
            emptyList()
        )
        assertThat(skewSnap.innovationMmolL).isGreaterThan(0.0)
    }

    @Test
    fun persistentPositiveFluxAccumulatesSmoothlyFreezesUpwardAndDecaysRapidly() {
        val params = baseParameters
        val delivered = history(steady().basalUph)
        val t0 = 30_000L * 60_000L

        fun risingGlucose(step: Int): Double = when {
            step == 0 -> 6.0
            step <= 6 -> 6.0 + step * 0.35
            else -> 8.1 + (step - 6) * 0.14
        }

        val estimator = HovorkaEkfEstimator(params, estimatorConfig)
        val snapshots = mutableListOf<EstimatorSnapshot>()
        for (step in 0..18) {
            snapshots += estimator.update(
                measurement(t0 + step * 5 * 60_000L, risingGlucose(step)),
                delivered,
                emptyList()
            )
        }
        val elevatedPositive = snapshots.filter {
            it.state.c > 7.2 && it.glucoseFluxCorrectionMmolPerMin > 0.05
        }
        assertThat(elevatedPositive.size).isAtLeast(8)
        assertThat(elevatedPositive.zipWithNext().all { (a, b) ->
            b.persistentPositiveFcMmolPerMin >= a.persistentPositiveFcMmolPerMin
        }).isTrue()
        assertThat(elevatedPositive.last().persistentPositiveFcMmolPerMin).isGreaterThan(0.02)

        val freezeA = HovorkaEkfEstimator(params, estimatorConfig)
        val freezeB = HovorkaEkfEstimator(params, estimatorConfig)
        var warmSnapshot: EstimatorSnapshot? = null
        for (step in 0..12) {
            val now = t0 + step * 5 * 60_000L
            val g = risingGlucose(step)
            freezeA.update(measurement(now, g), delivered, emptyList())
            warmSnapshot = freezeB.update(measurement(now, g), delivered, emptyList())
        }
        val startPersistent = warmSnapshot!!.persistentPositiveFcMmolPerMin
        assertThat(startPersistent).isGreaterThan(0.01)
        var frozenSnapshot: EstimatorSnapshot? = null
        var unfrozenSnapshot: EstimatorSnapshot? = null
        for (step in 13..18) {
            val now = t0 + step * 5 * 60_000L
            val g = risingGlucose(step)
            frozenSnapshot = freezeA.update(
                measurement(now, g), delivered, emptyList(), freezePersistentFluxUpward = true
            )
            unfrozenSnapshot = freezeB.update(measurement(now, g), delivered, emptyList())
        }
        assertThat(frozenSnapshot!!.persistentPositiveFcMmolPerMin).isWithin(1e-12).of(startPersistent)
        assertThat(unfrozenSnapshot!!.persistentPositiveFcMmolPerMin).isGreaterThan(startPersistent)

        val decayEstimator = HovorkaEkfEstimator(params, estimatorConfig)
        var last = decayEstimator.update(measurement(t0, risingGlucose(0)), delivered, emptyList())
        for (step in 1..16) {
            last = decayEstimator.update(
                measurement(t0 + step * 5 * 60_000L, risingGlucose(step)),
                delivered,
                emptyList()
            )
        }
        val peakPersistent = last.persistentPositiveFcMmolPerMin
        assertThat(peakPersistent).isGreaterThan(0.02)
        val startDecayGlucose = risingGlucose(16)
        var decayed = last
        for (step in 1..4) {
            decayed = decayEstimator.update(
                measurement(t0 + (16 + step) * 5 * 60_000L, startDecayGlucose - step * 0.25),
                delivered,
                emptyList()
            )
        }
        assertThat(decayed.glucoseFluxCorrectionMmolPerMin).isAtMost(0.0)
        assertThat(decayed.persistentPositiveFcMmolPerMin).isLessThan(peakPersistent * 0.45)
        assertThat(decayed.persistentPositiveFcMmolPerMin).isGreaterThan(0.0)
    }

    @Test
    fun persistentPositiveFluxResetsOnSuppressionOrLowGlucose() {
        val params = baseParameters
        val delivered = history(steady().basalUph)
        val t0 = 32_000L * 60_000L

        fun warm(estimator: HovorkaEkfEstimator): EstimatorSnapshot {
            var last: EstimatorSnapshot? = null
            for (step in 0..16) {
                val g = if (step == 0) 6.0 else 6.0 + step * 0.28
                last = estimator.update(
                    measurement(t0 + step * 5 * 60_000L, g),
                    delivered,
                    emptyList()
                )
            }
            return last!!
        }

        val suppressedEstimator = HovorkaEkfEstimator(params, estimatorConfig)
        val beforeSuppress = warm(suppressedEstimator)
        assertThat(beforeSuppress.persistentPositiveFcMmolPerMin).isGreaterThan(0.02)
        val suppressed = suppressedEstimator.update(
            measurement(t0 + 17 * 5 * 60_000L, 6.0 + 17 * 0.28),
            delivered,
            emptyList(),
            suppressPersistentFlux = true
        )
        assertThat(suppressed.persistentPositiveFcMmolPerMin).isEqualTo(0.0)

        val lowDemonstrator = HovorkaEkfEstimator(params, estimatorConfig)
        var lowSnap = lowDemonstrator.update(measurement(t0, 6.0), delivered, emptyList())
        for (step in 1..20) {
            val g = if (step <= 10) 6.0 + step * 0.20 else 8.0
            lowSnap = lowDemonstrator.update(
                measurement(t0 + step * 5 * 60_000L, g),
                delivered,
                emptyList()
            )
        }
        for (step in 1..16) {
            val g = 8.0 - step * 0.15
            lowSnap = lowDemonstrator.update(
                measurement(t0 + (20 + step) * 5 * 60_000L, g),
                delivered,
                emptyList()
            )
        }
        assertThat(lowSnap.persistentPositiveFcMmolPerMin).isGreaterThan(1e-4)
        val reset = lowDemonstrator.update(
            measurement(t0 + 37 * 5 * 60_000L, 5.2),
            delivered,
            emptyList()
        )
        assertThat(reset.state.c).isAtMost(5.5)
        assertThat(reset.persistentPositiveFcMmolPerMin).isEqualTo(0.0)
    }

    @Test
    fun slowAdapterElevatedPlateauAdaptationIsCautiousAndOptIn() {
        val config = EstimatorConfig(
            slowAdaptationCadenceMinutes = 30,
            slowAdaptationMinCleanSamples = 6
        )
        val startMs = 40_000L * 60_000L
        val allowed = SlowParameterAdapter(baseParameters, config)
        val blocked = SlowParameterAdapter(baseParameters, config)
        for (step in 0..23) {
            val now = startMs + step * 5 * 60_000L
            allowed.recordCycle(now, 0.10, 0.0, 11.0, isCleanMeasurement = true, allowElevatedPlateau = true)
            blocked.recordCycle(now, 0.10, 0.0, 11.0, isCleanMeasurement = true, allowElevatedPlateau = false)
        }
        assertThat(allowed.currentDeviates().pSens).isLessThan(-0.01)
        assertThat(blocked.currentDeviates()).isEqualTo(ParameterDeviates())

        val risingMeal = SlowParameterAdapter(baseParameters, config)
        for (step in 0..23) {
            risingMeal.recordCycle(
                timeMs = startMs + step * 5 * 60_000L,
                fcMmolPerMin = 0.30,
                gutMassMmol = 0.0,
                glucoseMmolL = 10.0 + step * 0.15,
                isCleanMeasurement = true,
                allowElevatedPlateau = true
            )
        }
        assertThat(risingMeal.currentDeviates()).isEqualTo(ParameterDeviates())

        // After a >20 min gap, the elevated-plateau streak must reset instead of assuming rocPer5m = 0.0.
        val gapped = SlowParameterAdapter(baseParameters, config.copy(slowAdaptationMinCleanSamples = 2, slowAdaptationCadenceMinutes = 10))
        for (step in 0..3) {
            gapped.recordCycle(startMs + step * 5 * 60_000L, 0.10, 0.0, 11.0, isCleanMeasurement = true, allowElevatedPlateau = true)
        }
        val afterGap = startMs + 60 * 60_000L
        gapped.recordCycle(afterGap, 0.10, 0.0, 11.0, isCleanMeasurement = true, allowElevatedPlateau = true)
        assertThat(gapped.currentDeviates()).isEqualTo(ParameterDeviates())
    }

    @Test
    fun onInfusionSetChangedZeroesPersistentPositiveFlux() {
        val params = baseParameters
        val delivered = history(steady().basalUph)
        val t0 = 33_000L * 60_000L
        val estimator = HovorkaEkfEstimator(params, estimatorConfig)
        var last: EstimatorSnapshot? = null
        for (step in 0..16) {
            val g = if (step == 0) 6.0 else 6.0 + step * 0.25
            last = estimator.update(measurement(t0 + step * 5 * 60_000L, g), delivered, emptyList())
        }
        assertThat(last!!.persistentPositiveFcMmolPerMin).isGreaterThan(0.02)
        estimator.onInfusionSetChanged()
        // Next cycle at the same elevated glucose starts from 0 persistent flux instead of latched peak.
        val afterChange = estimator.update(
            measurement(t0 + 17 * 5 * 60_000L, 6.0 + 17 * 0.25),
            delivered,
            emptyList(),
            freezePersistentFluxUpward = true
        )
        assertThat(afterChange.persistentPositiveFcMmolPerMin).isEqualTo(0.0)
    }

    @Test
    fun freezeSlowAdaptationBlocksSensitivityUpdateThatOtherwiseMutatesDeviates() {
        val ss = steady()
        val cfg = EstimatorConfig(
            slowAdaptationEnabled = true,
            slowAdaptationCadenceMinutes = 60,
            slowAdaptationMinCleanSamples = 8
        )
        val unfreezed = HovorkaEkfEstimator(baseParameters, cfg)
        val frozen = HovorkaEkfEstimator(baseParameters, cfg)
        val hist = history(ss.basalUph)
        val t0 = 20_000L * 60_000L

        for (step in 0..36) {
            val now = t0 + step * 5 * 60_000L
            // Gently falling fasting glucose (~-0.055 mmol/L per 5 min, within 0.08 ROC gate)
            // drives a sustained negative F_c -> positive pSens update when unfrozen.
            val gMmol = (6.8 - step * 0.055).coerceAtLeast(4.4)
            val m = measurement(now, gMmol)
            unfreezed.update(m, hist, emptyList(), freezeSlowAdaptation = false)
            frozen.update(m, hist, emptyList(), freezeSlowAdaptation = true)
        }
        assertThat(unfreezed.lastSnapshot()!!.deviates.pSens).isGreaterThan(0.01)
        assertThat(frozen.lastSnapshot()!!.deviates.pSens).isWithin(1e-12).of(0.0)
    }
}
