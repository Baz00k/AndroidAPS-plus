package app.aaps.plus.closedloop.core.estimator

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.model.HovorkaIntegrator
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaState
import app.aaps.plus.closedloop.core.model.Rk4Scratch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

class HovorkaEkfEstimator(
    private var baseParameters: HovorkaParameters,
    private val config: EstimatorConfig = EstimatorConfig()
) {

    private val insulinPropagator = InsulinHistoryPropagator(config.historyLookbackMinutes)
    private val slowAdapter = SlowParameterAdapter(baseParameters, config)
    private val carbTracker = CarbStateTracker(config.historyLookbackMinutes)
    private val rk4Scratch = Rk4Scratch()

    private var initialized = false
    private var lastTimeMs = 0L
    private var lastAssimilatedReadingTimeMs = Long.MIN_VALUE
    private var x = DoubleArray(STATE_DIM)
    private var p = DoubleArray(STATE_DIM * STATE_DIM)
    private var consecutiveLowOutliers = 0
    private var lastOutlierDownweighted = false
    private var persistentPositiveFc = 0.0
    private var lastSnapshotValue: EstimatorSnapshot? = null

    fun onRestart() {
        initialized = false
        lastTimeMs = 0L
        lastAssimilatedReadingTimeMs = Long.MIN_VALUE
        x = DoubleArray(STATE_DIM)
        p = DoubleArray(STATE_DIM * STATE_DIM)
        consecutiveLowOutliers = 0
        lastOutlierDownweighted = false
        persistentPositiveFc = 0.0
        insulinPropagator.reset()
        carbTracker.reset()
        slowAdapter.reset()
        lastSnapshotValue = null
    }

    fun onInfusionSetChanged() {
        persistentPositiveFc = 0.0
        slowAdapter.onInfusionSetChanged()
    }

    fun updateBaseParameters(newBaseParameters: HovorkaParameters) {
        val oldVg = baseParameters.vGL
        val newVg = newBaseParameters.vGL
        if (initialized && oldVg > 0.0 && abs(newVg - oldVg) > 1e-9) {
            val scale = newVg / oldVg
            x[0] *= scale
            x[1] *= scale
            for (r in 0 until STATE_DIM) {
                val sr = if (r < 2) scale else 1.0
                for (c in 0 until STATE_DIM) {
                    val sc = if (c < 2) scale else 1.0
                    p[r * STATE_DIM + c] *= sr * sc
                }
            }
        }
        baseParameters = newBaseParameters
        slowAdapter.updateBaseParameters(newBaseParameters)
    }

    fun lastSnapshot(): EstimatorSnapshot? = lastSnapshotValue

    fun update(
        measurement: EstimatorMeasurement,
        insulinHistory: DeliveredInsulinHistory,
        announcedCarbs: List<AnnouncedCarb>,
        processNoiseFcMultiplier: Double = 1.0,
        fcMaxPerKgOverride: Double? = null,
        freezeSlowAdaptation: Boolean = false,
        allowElevatedPlateauAdaptation: Boolean = false,
        suppressPersistentFlux: Boolean = false,
        freezePersistentFluxUpward: Boolean = false
    ): EstimatorSnapshot {
        val nowMs = measurement.timeMs
        val params = slowAdapter.currentParameters()
        val effectiveFcQMult = if (processNoiseFcMultiplier.isFinite() && processNoiseFcMultiplier >= 1.0) {
            processNoiseFcMultiplier
        } else {
            1.0
        }
        val effectiveFcMaxPerKg = if (fcMaxPerKgOverride != null && fcMaxPerKgOverride.isFinite() && fcMaxPerKgOverride > 0.0) {
            max(config.fcMaxPerKgMmolPerMin, fcMaxPerKgOverride)
        } else {
            config.fcMaxPerKgMmolPerMin
        }

        if (!initialized || nowMs < lastTimeMs) {
            if (nowMs < lastTimeMs) {
                insulinPropagator.reset()
                carbTracker.reset()
                consecutiveLowOutliers = 0
                persistentPositiveFc = 0.0
                lastAssimilatedReadingTimeMs = Long.MIN_VALUE
            }
            return coldStart(
                measurement,
                insulinHistory,
                announcedCarbs,
                params,
                effectiveFcMaxPerKg,
                freezeSlowAdaptation,
                allowElevatedPlateauAdaptation
            )
        }

        var rebuiltHistory = false
        var insulinResult = insulinPropagator.propagateTo(lastTimeMs, insulinHistory, params)
        if (insulinResult.rebuiltFromWindow) rebuiltHistory = true
        val carbRebuilt = carbTracker.prepareAt(lastTimeMs, announcedCarbs, params)
        if (carbRebuilt) rebuiltHistory = true

        val fcMax = effectiveFcMaxPerKg * params.bwKg
        var cursor = lastTimeMs
        while (cursor < nowMs) {
            var chunkEndMs = minOf(nowMs, cursor + MAX_PREDICTION_CHUNK_MS)
            val nextCarbTimeMs = carbTracker.nextEventTimeAfter(cursor, nowMs, announcedCarbs)
            if (nextCarbTimeMs != null && nextCarbTimeMs < chunkEndMs) {
                chunkEndMs = nextCarbTimeMs
            }
            if (chunkEndMs <= cursor) chunkEndMs = minOf(nowMs, cursor + MAX_PREDICTION_CHUNK_MS)

            val dtMinutes = (chunkEndMs - cursor) / 60_000.0
            val uMuPerMin = insulinPropagator.effectiveBasalMuPerMin(cursor, insulinHistory)
            val d1Start = carbTracker.d1
            val d2Start = carbTracker.d2

            predictChunk(
                z = x,
                covariance = p,
                insulin = insulinResult.insulinState,
                d1 = d1Start,
                d2 = d2Start,
                dtMinutes = dtMinutes,
                uMuPerMin = uMuPerMin,
                params = params,
                fcMax = fcMax,
                processNoiseFcMultiplier = effectiveFcQMult
            )

            val nextInsulin = insulinPropagator.propagateTo(chunkEndMs, insulinHistory, params)
            if (nextInsulin.rebuiltFromWindow) rebuiltHistory = true
            carbTracker.advanceTo(chunkEndMs, announcedCarbs, params)
            cursor = chunkEndMs
            insulinResult = nextInsulin
        }

        val rawReadingTimeMs = measurement.readingTimeMs ?: nowMs
        val effectiveReadingTimeMs = minOf(rawReadingTimeMs, nowMs)
        val duplicateTrigger = nowMs == lastTimeMs || effectiveReadingTimeMs <= lastAssimilatedReadingTimeMs

        var innovation = 0.0
        lastOutlierDownweighted = false
        if (!duplicateTrigger && eligibleForMeasurementUpdate(measurement, nowMs)) {
            val dtAssimMin = if (lastAssimilatedReadingTimeMs != Long.MIN_VALUE && effectiveReadingTimeMs > lastAssimilatedReadingTimeMs) {
                ((effectiveReadingTimeMs - lastAssimilatedReadingTimeMs) / 60_000.0).coerceIn(1.0, 20.0)
            } else {
                5.0
            }
            innovation = measurementUpdate(measurement, params, fcMax)
            lastAssimilatedReadingTimeMs = effectiveReadingTimeMs
            clampState(x, params, fcMax)
            updatePersistentPositiveFc(
                dtAssimMin,
                params,
                suppressPersistentFlux,
                freezePersistentFluxUpward || lastOutlierDownweighted
            )
            if (!freezeSlowAdaptation) {
                feedSlowAdapter(nowMs, measurement, x, carbTracker, lastOutlierDownweighted, allowElevatedPlateauAdaptation)
            } else {
                slowAdapter.clearElevatedPlateauStreak()
            }
        } else {
            if (measurement.gapActive) {
                consecutiveLowOutliers = 0
                val dtGapMin = ((nowMs - lastTimeMs) / 60_000.0).coerceIn(0.0, 30.0)
                if (dtGapMin > 0.0 && config.persistentFcRiseTauMinutes > 0.0) {
                    persistentPositiveFc *= exp(-dtGapMin / config.persistentFcRiseTauMinutes)
                }
            }
            if (suppressPersistentFlux) {
                persistentPositiveFc = 0.0
            }
            clampState(x, params, fcMax)
        }

        initialized = true
        lastTimeMs = nowMs
        val snapshot = buildSnapshot(
            nowMs = nowMs,
            insulinResult = insulinResult,
            innovation = innovation,
            outlierDownweighted = lastOutlierDownweighted,
            rebuiltHistory = rebuiltHistory
        )
        lastSnapshotValue = snapshot
        return snapshot
    }

    private fun coldStart(
        measurement: EstimatorMeasurement,
        insulinHistory: DeliveredInsulinHistory,
        announcedCarbs: List<AnnouncedCarb>,
        params: HovorkaParameters,
        effectiveFcMaxPerKg: Double,
        freezeSlowAdaptation: Boolean,
        allowElevatedPlateauAdaptation: Boolean
    ): EstimatorSnapshot {
        val nowMs = measurement.timeMs
        val insulinResult = insulinPropagator.propagateTo(nowMs, insulinHistory, params)
        carbTracker.rebuildTo(nowMs, announcedCarbs, params)
        val fcMax = effectiveFcMaxPerKg * params.bwKg

        val y = validGlucoseMmol(measurement) ?: DEFAULT_GLUCOSE_MMOL_L
        val vG = params.vGL
        val insulin = insulinResult.insulinState
        val q1 = vG * y
        val q2Denom = params.k12PerMin + insulin.x2
        val q2 = if (q2Denom > 1e-9) insulin.x1 * q1 / q2Denom else 0.0
        x = doubleArrayOf(q1, q2, y, 0.0)
        clampState(x, params, fcMax)
        p = initialCovariance(params)
        consecutiveLowOutliers = 0
        lastOutlierDownweighted = false
        persistentPositiveFc = 0.0

        var innovation = 0.0
        if (eligibleForMeasurementUpdate(measurement, nowMs)) {
            innovation = measurementUpdate(measurement, params, fcMax)
            lastAssimilatedReadingTimeMs = minOf(measurement.readingTimeMs ?: nowMs, nowMs)
            clampState(x, params, fcMax)
            if (!freezeSlowAdaptation) {
                feedSlowAdapter(nowMs, measurement, x, carbTracker, lastOutlierDownweighted, allowElevatedPlateauAdaptation)
            }
        } else {
            clampState(x, params, fcMax)
        }

        initialized = true
        lastTimeMs = nowMs
        val snapshot = buildSnapshot(
            nowMs = nowMs,
            insulinResult = insulinResult,
            innovation = innovation,
            outlierDownweighted = lastOutlierDownweighted,
            rebuiltHistory = true
        )
        lastSnapshotValue = snapshot
        return snapshot
    }

    private fun predictChunk(
        z: DoubleArray,
        covariance: DoubleArray,
        insulin: InsulinSubsystemState,
        d1: Double,
        d2: Double,
        dtMinutes: Double,
        uMuPerMin: Double,
        params: HovorkaParameters,
        fcMax: Double,
        processNoiseFcMultiplier: Double = 1.0
    ) {
        val baseOut = transition(z, insulin, d1, d2, dtMinutes, uMuPerMin, params, fcMax)
        val f = DoubleArray(STATE_DIM * STATE_DIM)
        val probe = z.copyOf()
        for (column in 0 until STATE_DIM) {
            probe[column] = z[column] + FINITE_DIFF_EPS
            val perturbedOut = transition(probe, insulin, d1, d2, dtMinutes, uMuPerMin, params, fcMax)
            for (row in 0 until STATE_DIM) {
                f[row * STATE_DIM + column] = (perturbedOut[row] - baseOut[row]) / FINITE_DIFF_EPS
            }
            probe[column] = z[column]
        }
        for (i in 0 until STATE_DIM) z[i] = baseOut[i]
        clampState(z, params, fcMax)

        val fp = DoubleArray(STATE_DIM * STATE_DIM)
        for (i in 0 until STATE_DIM) {
            for (j in 0 until STATE_DIM) {
                var sum = 0.0
                for (k in 0 until STATE_DIM) sum += f[i * STATE_DIM + k] * covariance[k * STATE_DIM + j]
                fp[i * STATE_DIM + j] = sum
            }
        }
        val next = DoubleArray(STATE_DIM * STATE_DIM)
        for (i in 0 until STATE_DIM) {
            for (j in 0 until STATE_DIM) {
                var sum = 0.0
                for (k in 0 until STATE_DIM) sum += fp[i * STATE_DIM + k] * f[j * STATE_DIM + k]
                next[i * STATE_DIM + j] = sum
            }
        }
        val qScale = dtMinutes / 5.0
        val qNoise = doubleArrayOf(
            config.processNoiseQ1Mmol * config.processNoiseQ1Mmol,
            config.processNoiseQ2Mmol * config.processNoiseQ2Mmol,
            config.processNoiseCMmolL * config.processNoiseCMmolL,
            (config.processNoiseFcPerKgMmolPerMin * processNoiseFcMultiplier * params.bwKg).pow(2)
        )
        for (i in 0 until STATE_DIM) next[i * STATE_DIM + i] += qNoise[i] * qScale
        storeSymmetrized(next, covariance)
    }

    private fun transition(
        zIn: DoubleArray,
        insulin: InsulinSubsystemState,
        d1: Double,
        d2: Double,
        dtMinutes: Double,
        uMuPerMin: Double,
        params: HovorkaParameters,
        fcMax: Double
    ): DoubleArray {
        val full = DoubleArray(HovorkaState.STATE_DIM)
        full[HovorkaState.IDX_S1] = insulin.s1
        full[HovorkaState.IDX_S2] = insulin.s2
        full[HovorkaState.IDX_I] = insulin.i
        full[HovorkaState.IDX_X1] = insulin.x1
        full[HovorkaState.IDX_X2] = insulin.x2
        full[HovorkaState.IDX_X3] = insulin.x3
        full[HovorkaState.IDX_Q1] = zIn[0]
        full[HovorkaState.IDX_Q2] = zIn[1]
        full[HovorkaState.IDX_D1] = d1
        full[HovorkaState.IDX_D2] = d2
        full[HovorkaState.IDX_C] = zIn[2]
        HovorkaIntegrator.stepInPlace(
            state = full,
            params = params,
            durationMinutes = dtMinutes,
            uMuPerMin = uMuPerMin,
            glucoseFluxCorrectionMmolPerMin = zIn[3],
            subSteps = PREDICTION_SUBSTEPS,
            scratch = rk4Scratch
        )
        val fcOut = clampFc(zIn[3] * exp(-dtMinutes / config.fcDecayTauMinutes), fcMax)
        return doubleArrayOf(
            full[HovorkaState.IDX_Q1],
            full[HovorkaState.IDX_Q2],
            full[HovorkaState.IDX_C],
            fcOut
        )
    }

    private fun measurementUpdate(measurement: EstimatorMeasurement, params: HovorkaParameters, fcMax: Double): Double {
        val y = validGlucoseMmol(measurement)!!
        val nu = y - x[2]
        val r = config.measurementNoiseStdMmolL * config.measurementNoiseStdMmolL
        val p22 = p[2 * STATE_DIM + 2]
        val sBase = max(p22 + r, 1e-12)
        val distance = abs(nu) / sqrt(sBase)
        val threshold = config.outlierMahalanobisThreshold
        var outlier = false
        var rEff = r
        var zeroFcGain = false

        // Linear Huber variance inflation (not quadratic) so a real rapid hypoglycaemic drop still
        // pulls the state estimate downward within 1-3 cycles instead of freezing C near euglycaemia.
        if (nu < -config.compressionDropThresholdMmolL &&
            distance > threshold &&
            consecutiveLowOutliers < 2
        ) {
            outlier = true
            consecutiveLowOutliers++
            rEff = minOf(r * (distance / threshold) * 2.0, r * MAX_COMPRESSION_R_MULTIPLIER)
            zeroFcGain = true
        } else if (distance > threshold) {
            outlier = true
            rEff = r * (distance / threshold)
        } else {
            consecutiveLowOutliers = 0
        }

        val sEff = max(p22 + rEff, 1e-12)
        val k = DoubleArray(STATE_DIM) { i -> p[i * STATE_DIM + 2] / sEff }
        if (zeroFcGain) k[3] = 0.0

        for (i in 0 until STATE_DIM) x[i] += k[i] * nu
        if (y <= LOW_GLUCOSE_FC_CLAMP_MMOL_L && x[3] > 0.0) {
            x[3] = 0.0
        }

        val a = DoubleArray(STATE_DIM * STATE_DIM) { idx ->
            if (idx / STATE_DIM == idx % STATE_DIM) 1.0 else 0.0
        }
        for (i in 0 until STATE_DIM) a[i * STATE_DIM + 2] -= k[i]

        val ap = DoubleArray(STATE_DIM * STATE_DIM)
        for (i in 0 until STATE_DIM) {
            for (j in 0 until STATE_DIM) {
                var sum = 0.0
                for (m in 0 until STATE_DIM) sum += a[i * STATE_DIM + m] * p[m * STATE_DIM + j]
                ap[i * STATE_DIM + j] = sum
            }
        }
        val updatedP = DoubleArray(STATE_DIM * STATE_DIM)
        for (i in 0 until STATE_DIM) {
            for (j in 0 until STATE_DIM) {
                var sum = 0.0
                for (m in 0 until STATE_DIM) sum += ap[i * STATE_DIM + m] * a[j * STATE_DIM + m]
                sum += rEff * k[i] * k[j]
                updatedP[i * STATE_DIM + j] = sum
            }
        }
        storeSymmetrized(updatedP, p, diagonalFloor = 1e-9)
        clampState(x, params, fcMax)
        lastOutlierDownweighted = outlier
        return nu
    }

    private fun initialCovariance(params: HovorkaParameters): DoubleArray {
        val cov = DoubleArray(STATE_DIM * STATE_DIM)
        val qVariance = (INITIAL_Q_RELATIVE_STD * params.vGL).pow(2)
        cov[0] = qVariance
        cov[STATE_DIM + 1] = qVariance
        cov[2 * STATE_DIM + 2] = INITIAL_C_STD_MMOL_L * INITIAL_C_STD_MMOL_L
        cov[3 * STATE_DIM + 3] = (INITIAL_FC_RELATIVE_STD * baseParameters.bwKg).pow(2)
        return cov
    }

    private fun storeSymmetrized(
        source: DoubleArray,
        destination: DoubleArray,
        diagonalFloor: Double = 1e-9
    ) {
        for (i in 0 until STATE_DIM) {
            for (j in 0 until STATE_DIM) {
                val forward = source[i * STATE_DIM + j]
                val backward = source[j * STATE_DIM + i]
                var value = 0.5 * (forward + backward)
                if (!value.isFinite()) value = if (i == j) diagonalFloor else 0.0
                destination[i * STATE_DIM + j] = value
            }
        }
        for (i in 0 until STATE_DIM) {
            val diagIdx = i * STATE_DIM + i
            if (!destination[diagIdx].isFinite() || destination[diagIdx] < diagonalFloor) {
                destination[diagIdx] = diagonalFloor
            }
        }
    }

    private fun clampState(z: DoubleArray, params: HovorkaParameters, fcMax: Double = config.fcMaxPerKgMmolPerMin * params.bwKg) {
        val vG = params.vGL
        z[0] = if (z[0].isFinite()) max(z[0], 0.5 * vG) else 0.5 * vG
        z[1] = if (z[1].isFinite()) max(z[1], 0.0) else 0.0
        z[2] = if (z[2].isFinite()) max(z[2], 0.5) else 0.5
        z[3] = if (z[3].isFinite()) clampFc(z[3], fcMax) else 0.0
    }

    private fun clampFc(value: Double, fcMax: Double): Double =
        if (!value.isFinite()) 0.0 else value.coerceIn(-fcMax, fcMax)

    private fun eligibleForMeasurementUpdate(measurement: EstimatorMeasurement, nowMs: Long): Boolean {
        if (!measurement.isNewReading || measurement.gapActive || validGlucoseMmol(measurement) == null) {
            return false
        }
        val explicitReadingTime = measurement.readingTimeMs
        if (explicitReadingTime != null && explicitReadingTime <= 0L) return false
        val readingTimeMs = explicitReadingTime ?: nowMs
        if (readingTimeMs > nowMs + config.maxFutureSkewMs) return false
        if ((nowMs - readingTimeMs) > config.staleReadingCutoffMinutes.toLong() * 60_000L) return false
        return true
    }

    private fun validGlucoseMmol(measurement: EstimatorMeasurement): Double? {
        val glucoseMgdl = measurement.glucoseMgdl ?: return null
        if (!glucoseMgdl.isFinite() || glucoseMgdl <= 0.0) return null
        val mmol = HovorkaUnits.mgdlToMmol(glucoseMgdl)
        return if (mmol.isFinite() && mmol > 0.0) mmol else null
    }

    private fun updatePersistentPositiveFc(
        dtMin: Double,
        params: HovorkaParameters,
        suppressPersistentFlux: Boolean,
        freezePersistentFluxUpward: Boolean
    ) {
        val configFinite = config.persistentFcMaxPerKgMmolPerMin.isFinite() &&
            config.persistentFcRiseTauMinutes.isFinite() &&
            config.persistentFcFallTauMinutes.isFinite() &&
            config.persistentFcMinGlucoseMmolL.isFinite()
        if (!configFinite ||
            !dtMin.isFinite() || dtMin <= 0.0 ||
            suppressPersistentFlux ||
            !x[3].isFinite() || !x[2].isFinite() ||
            x[2] <= PERSISTENT_FC_RESET_GLUCOSE_MMOL_L
        ) {
            persistentPositiveFc = 0.0
            return
        }
        val maxPersistent = max(0.0, config.persistentFcMaxPerKgMmolPerMin * params.bwKg)
        val riseTau = config.persistentFcRiseTauMinutes.coerceAtLeast(1.0)
        val fallTau = config.persistentFcFallTauMinutes.coerceAtLeast(1.0)
        if (x[3] <= 0.0 || x[2] < config.persistentFcMinGlucoseMmolL) {
            persistentPositiveFc = (persistentPositiveFc * exp(-dtMin / fallTau)).coerceIn(0.0, maxPersistent)
            if (x[3] <= 0.0 && persistentPositiveFc < 1e-5) persistentPositiveFc = 0.0
            return
        }
        val gutMass = carbTracker.d1 + carbTracker.d2
        if (gutMass >= PERSISTENT_FC_MEAL_GUT_THRESHOLD_MMOL && x[2] < PERSISTENT_FC_MEAL_MIN_GLUCOSE_MMOL_L) {
            return
        }
        val target = minOf(x[3], maxPersistent)
        if (freezePersistentFluxUpward && target >= persistentPositiveFc) {
            return
        }
        val tau = if (target >= persistentPositiveFc) riseTau else fallTau
        val alpha = 1.0 - exp(-dtMin / tau)
        persistentPositiveFc = (persistentPositiveFc + alpha * (target - persistentPositiveFc)).coerceIn(0.0, maxPersistent)
    }

    private fun feedSlowAdapter(
        nowMs: Long,
        measurement: EstimatorMeasurement,
        state: DoubleArray,
        carbs: CarbStateTracker,
        outlierDownweighted: Boolean,
        allowElevatedPlateau: Boolean
    ) {
        if (!config.slowAdaptationEnabled) return
        val clean = validGlucoseMmol(measurement) != null &&
            measurement.isNewReading &&
            !measurement.gapActive &&
            !measurement.flatBGsDetected &&
            !outlierDownweighted
        slowAdapter.recordCycle(
            timeMs = nowMs,
            fcMmolPerMin = state[3],
            gutMassMmol = carbs.d1 + carbs.d2,
            glucoseMmolL = state[2],
            isCleanMeasurement = clean,
            allowElevatedPlateau = allowElevatedPlateau
        )
    }

    private fun buildSnapshot(
        nowMs: Long,
        insulinResult: InsulinPropagationResult,
        innovation: Double,
        outlierDownweighted: Boolean,
        rebuiltHistory: Boolean
    ): EstimatorSnapshot {
        val deviates = slowAdapter.currentDeviates()
        val adaptedParameters = slowAdapter.currentParameters()
        val insulin = insulinResult.insulinState
        val state = HovorkaState(
            s1 = finiteOr(insulin.s1, 0.0),
            s2 = finiteOr(insulin.s2, 0.0),
            i = finiteOr(insulin.i, 0.0),
            x1 = finiteOr(insulin.x1, 0.0),
            x2 = finiteOr(insulin.x2, 0.0),
            x3 = finiteOr(insulin.x3, 0.0),
            q1 = finiteOr(x[0], 0.5 * adaptedParameters.vGL),
            q2 = finiteOr(x[1], 0.0),
            d1 = finiteOr(carbTracker.d1, 0.0),
            d2 = finiteOr(carbTracker.d2, 0.0),
            c = finiteOr(x[2], 0.5)
        )
        val covarianceDiag = DoubleArray(STATE_DIM) { i ->
            finiteOr(p[i * STATE_DIM + i], 1e-9).coerceAtLeast(1e-9)
        }
        return EstimatorSnapshot(
            timeMs = nowMs,
            state = state,
            glucoseFluxCorrectionMmolPerMin = finiteOr(x[3], 0.0),
            adaptedParameters = adaptedParameters,
            deviates = deviates,
            covarianceDiag = covarianceDiag,
            innovationMmolL = finiteOr(innovation, 0.0),
            outlierDownweighted = outlierDownweighted,
            historyCoverageMinutes = finiteOr(insulinResult.historyCoverageMinutes, 0.0),
            rebuiltHistory = rebuiltHistory,
            persistentPositiveFcMmolPerMin = finiteOr(persistentPositiveFc, 0.0).coerceAtLeast(0.0)
        )
    }

    private fun finiteOr(value: Double, fallback: Double): Double = if (value.isFinite()) value else fallback

    private class CarbStateTracker(private val lookbackMinutes: Int) {

        var d1: Double = 0.0
            private set
        var d2: Double = 0.0
            private set
        private var initialized = false
        private var lastTimeMs = 0L
        private var fingerprint = CarbFingerprint.EMPTY

        fun reset() {
            d1 = 0.0
            d2 = 0.0
            initialized = false
            lastTimeMs = 0L
            fingerprint = CarbFingerprint.EMPTY
        }

        fun prepareAt(timeMs: Long, announcedCarbs: List<AnnouncedCarb>, params: HovorkaParameters): Boolean {
            val rebuild = !initialized ||
                timeMs < lastTimeMs ||
                computeFingerprint(announcedCarbs, lastTimeMs) != fingerprint
            if (rebuild) {
                rebuildTo(timeMs, announcedCarbs, params)
                return true
            }
            return false
        }

        fun rebuildTo(timeMs: Long, announcedCarbs: List<AnnouncedCarb>, params: HovorkaParameters) {
            val windowStartMs = timeMs - lookbackMinutes * 60_000L
            d1 = 0.0
            d2 = 0.0
            var cursor = windowStartMs
            val events = validCarbs(announcedCarbs, windowStartMs, timeMs)
            var idx = 0
            while (idx < events.size) {
                val eventTimeMs = events[idx].timeMs
                if (eventTimeMs > cursor) {
                    integrateTo(eventTimeMs - cursor, params)
                    cursor = eventTimeMs
                }
                var grams = 0.0
                while (idx < events.size && events[idx].timeMs == eventTimeMs) {
                    grams += events[idx].grams
                    idx++
                }
                if (grams > 0.0) d1 += HovorkaUnits.gramsToMmol(grams) * params.aG
            }
            if (cursor < timeMs) integrateTo(timeMs - cursor, params)
            lastTimeMs = timeMs
            initialized = true
            fingerprint = computeFingerprint(announcedCarbs, timeMs)
        }

        fun advanceTo(timeMs: Long, announcedCarbs: List<AnnouncedCarb>, params: HovorkaParameters) {
            if (!initialized || timeMs <= lastTimeMs) return
            var cursor = lastTimeMs
            val events = validCarbs(announcedCarbs, cursor, timeMs).filter { it.timeMs > cursor }
            var idx = 0
            while (idx < events.size) {
                val eventTimeMs = events[idx].timeMs
                if (eventTimeMs > cursor) {
                    integrateTo(eventTimeMs - cursor, params)
                    cursor = eventTimeMs
                }
                var grams = 0.0
                while (idx < events.size && events[idx].timeMs == eventTimeMs) {
                    grams += events[idx].grams
                    idx++
                }
                if (grams > 0.0) d1 += HovorkaUnits.gramsToMmol(grams) * params.aG
            }
            if (cursor < timeMs) integrateTo(timeMs - cursor, params)
            lastTimeMs = timeMs
            fingerprint = computeFingerprint(announcedCarbs, timeMs)
        }

        fun nextEventTimeAfter(fromMs: Long, upToMs: Long, announcedCarbs: List<AnnouncedCarb>): Long? {
            var next: Long? = null
            for (entry in announcedCarbs) {
                if (!entry.grams.isFinite() || entry.grams <= 0.0) continue
                if (entry.timeMs <= fromMs || entry.timeMs > upToMs) continue
                if (next == null || entry.timeMs < next) next = entry.timeMs
            }
            return next
        }

        private fun integrateTo(durationMs: Long, params: HovorkaParameters) {
            if (durationMs <= 0L) return
            val dtMinutes = durationMs / 60_000.0
            val decay = exp(-dtMinutes / params.tMaxGMin)
            val nextD1 = d1 * decay
            val nextD2 = d2 * decay + d1 * (dtMinutes / params.tMaxGMin) * decay
            d1 = if (nextD1.isFinite() && nextD1 >= 0.0) nextD1 else 0.0
            d2 = if (nextD2.isFinite() && nextD2 >= 0.0) nextD2 else 0.0
        }

        private fun validCarbs(
            announcedCarbs: List<AnnouncedCarb>,
            fromInclusiveMs: Long,
            toInclusiveMs: Long
        ): List<AnnouncedCarb> = announcedCarbs
            .filter {
                it.grams.isFinite() && it.grams > 0.0 &&
                    it.timeMs >= fromInclusiveMs && it.timeMs <= toInclusiveMs
            }
            .sortedBy { it.timeMs }

        private fun computeFingerprint(announcedCarbs: List<AnnouncedCarb>, cutoffMs: Long): CarbFingerprint {
            val windowStartMs = cutoffMs - lookbackMinutes * 60_000L
            var count = 0L
            var gramsSum = 0.0
            var timeSum = 0.0
            for (entry in announcedCarbs) {
                if (!entry.grams.isFinite() || entry.grams <= 0.0) continue
                if (entry.timeMs < windowStartMs || entry.timeMs > cutoffMs) continue
                count++
                gramsSum += entry.grams
                timeSum += entry.timeMs.toDouble()
            }
            return CarbFingerprint(count, gramsSum, timeSum)
        }

        private data class CarbFingerprint(
            val count: Long,
            val gramsSum: Double,
            val timeSum: Double
        ) {
            companion object {
                val EMPTY = CarbFingerprint(0L, 0.0, 0.0)
            }
        }
    }

    private companion object {
        const val STATE_DIM = 4
        const val MAX_PREDICTION_CHUNK_MS = 5L * 60_000L
        const val FINITE_DIFF_EPS = 1e-4
        const val PREDICTION_SUBSTEPS = 2
        const val DEFAULT_GLUCOSE_MMOL_L = 6.0
        const val INITIAL_Q_RELATIVE_STD = 0.4
        const val INITIAL_C_STD_MMOL_L = 1.0
        const val INITIAL_FC_RELATIVE_STD = 0.003
        const val MAX_COMPRESSION_R_MULTIPLIER = 10.0
        const val LOW_GLUCOSE_FC_CLAMP_MMOL_L = 4.7
        const val PERSISTENT_FC_RESET_GLUCOSE_MMOL_L = 5.5
        const val PERSISTENT_FC_MEAL_GUT_THRESHOLD_MMOL = 15.0
        const val PERSISTENT_FC_MEAL_MIN_GLUCOSE_MMOL_L = 10.5
    }
}
