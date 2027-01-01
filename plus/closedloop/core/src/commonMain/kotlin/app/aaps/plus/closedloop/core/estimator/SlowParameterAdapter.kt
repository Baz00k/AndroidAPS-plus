package app.aaps.plus.closedloop.core.estimator

import app.aaps.plus.closedloop.core.model.HovorkaParameters
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sign

class SlowParameterAdapter(
    private var baseParameters: HovorkaParameters,
    private val config: EstimatorConfig = EstimatorConfig()
) {

    private var deviates = ParameterDeviates()
    private var cycleStartMs: Long? = null
    private var lastRecordTimeMs: Long? = null
    private var lastAdaptationTimeMs: Long? = null
    private var lastCleanGlucoseMmolL: Double? = null
    private var lastCleanGlucoseTimeMs: Long? = null
    private val recentCleanSamples = ArrayDeque<Pair<Long, Double>>()
    private var consecutiveFlatElevatedTicks = 0
    private var fastingSampleCount = 0
    private var fastingFcSum = 0.0
    private var postprandialSampleCount = 0
    private var postprandialFcSum = 0.0

    fun reset() {
        deviates = ParameterDeviates()
        cycleStartMs = null
        lastRecordTimeMs = null
        lastAdaptationTimeMs = null
        lastCleanGlucoseMmolL = null
        lastCleanGlucoseTimeMs = null
        recentCleanSamples.clear()
        consecutiveFlatElevatedTicks = 0
        clearSamples()
    }

    fun updateBaseParameters(newBaseParameters: HovorkaParameters) {
        baseParameters = newBaseParameters
    }

    fun clearElevatedPlateauStreak() {
        consecutiveFlatElevatedTicks = 0
    }

    fun onInfusionSetChanged() {
        consecutiveFlatElevatedTicks = 0
        clearSamples()
    }

    fun currentDeviates(): ParameterDeviates = deviates

    fun currentParameters(): HovorkaParameters = applyDeviates(baseParameters, deviates)

    fun applyDeviates(base: HovorkaParameters, deviates: ParameterDeviates): HovorkaParameters {
        val d = sanitize(deviates)
        val sensitivityScale = exp(0.15 * d.pSens)
        val egp0PerKg = (base.egp0PerKgMmolPerMin * exp(0.08 * d.pEgp - 0.03 * d.pSens))
            .coerceIn(
                HovorkaParameters.MIN_EGP0_PER_KG + 1e-4,
                HovorkaParameters.MAX_EGP0_PER_KG - 1e-4
            )
        val f01PerKg = base.f01PerKgMmolPerMin * exp(0.08 * d.pF01)
        val tMaxI = base.tMaxIMin * exp(0.14 * d.pTmaxI)
        val aG = (base.aG * exp(0.12 * d.pAg)).coerceIn(0.50, 1.15)
        return base.copy(
            tMaxIMin = tMaxI,
            sItPerMinPerMuL = base.sItPerMinPerMuL * sensitivityScale,
            sIdPerMinPerMuL = base.sIdPerMinPerMuL * sensitivityScale,
            sIePerMuL = base.sIePerMuL * sensitivityScale,
            egp0PerKgMmolPerMin = egp0PerKg,
            f01PerKgMmolPerMin = f01PerKg,
            aG = aG
        )
    }

    fun recordCycle(
        timeMs: Long,
        fcMmolPerMin: Double,
        gutMassMmol: Double,
        glucoseMmolL: Double,
        isCleanMeasurement: Boolean,
        allowElevatedPlateau: Boolean = false
    ): Boolean {
        val previousRecord = lastRecordTimeMs
        if (previousRecord != null && timeMs < previousRecord) {
            cycleStartMs = timeMs
            lastAdaptationTimeMs = timeMs
            lastCleanGlucoseMmolL = null
            lastCleanGlucoseTimeMs = null
            recentCleanSamples.clear()
            consecutiveFlatElevatedTicks = 0
            clearSamples()
        }
        lastRecordTimeMs = timeMs
        if (cycleStartMs == null) {
            cycleStartMs = timeMs
            lastAdaptationTimeMs = timeMs
        }

        val validSample = isCleanMeasurement &&
            fcMmolPerMin.isFinite() &&
            gutMassMmol.isFinite() &&
            glucoseMmolL.isFinite() && glucoseMmolL > 0.0
        if (validSample) {
            val prevG = lastCleanGlucoseMmolL
            val prevT = lastCleanGlucoseTimeMs
            val dtMin = if (prevT != null && timeMs > prevT) (timeMs - prevT) / 60_000.0 else Double.POSITIVE_INFINITY
            val hasValidSlope = prevG != null && dtMin in 1.0..20.0
            val rocPer5m = if (hasValidSlope) {
                abs(glucoseMmolL - prevG!!) / (dtMin / 5.0)
            } else {
                0.0
            }
            recentCleanSamples.addLast(timeMs to glucoseMmolL)
            while (recentCleanSamples.isNotEmpty() && timeMs - recentCleanSamples.first().first > 25L * 60_000L) {
                recentCleanSamples.removeFirst()
            }
            var smoothedRocPer5m = rocPer5m
            var bestAnchorError = Double.POSITIVE_INFINITY
            for (i in recentCleanSamples.size - 2 downTo 0) {
                val (anchorT, anchorG) = recentCleanSamples[i]
                val ageMin = (timeMs - anchorT) / 60_000.0
                if (ageMin in 10.0..22.0) {
                    val error = abs(ageMin - 15.0)
                    if (error < bestAnchorError) {
                        bestAnchorError = error
                        smoothedRocPer5m = abs(glucoseMmolL - anchorG) / (ageMin / 5.0)
                    }
                }
            }
            lastCleanGlucoseMmolL = glucoseMmolL
            lastCleanGlucoseTimeMs = timeMs

            val fcPerKg = fcMmolPerMin / baseParameters.bwKg
            // Gate fasting samples on low glucose ROC and bounded flux so unannounced meals/snacks
            // never masquerade as insulin resistance and drive pSens negative.
            val looksFasting = gutMassMmol < 2.0 &&
                glucoseMmolL in 3.8..9.5 &&
                rocPer5m <= MAX_FASTING_ROC_MMOL_PER_5M &&
                fcPerKg in -MAX_FASTING_ABS_FC_PER_KG..MAX_FASTING_POS_FC_PER_KG
            val flatElevatedTick = allowElevatedPlateau &&
                hasValidSlope &&
                gutMassMmol < 2.0 &&
                glucoseMmolL in 9.5..MAX_PLATEAU_GLUCOSE_MMOL_L &&
                smoothedRocPer5m <= MAX_PLATEAU_ROC_MMOL_PER_5M &&
                fcPerKg in 0.0..MAX_PLATEAU_POS_FC_PER_KG
            if (flatElevatedTick) {
                consecutiveFlatElevatedTicks++
            } else {
                consecutiveFlatElevatedTicks = 0
            }
            val sustainedElevatedPlateau = consecutiveFlatElevatedTicks >= MIN_CONSECUTIVE_PLATEAU_TICKS
            if (looksFasting) {
                fastingSampleCount++
                fastingFcSum += fcMmolPerMin
            } else if (sustainedElevatedPlateau) {
                fastingSampleCount++
                fastingFcSum += minOf(fcMmolPerMin, MAX_FASTING_POS_FC_PER_KG * baseParameters.bwKg)
            } else if (gutMassMmol >= 15.0) {
                postprandialSampleCount++
                postprandialFcSum += fcMmolPerMin
            }
        } else {
            consecutiveFlatElevatedTicks = 0
        }

        val start = cycleStartMs!!
        val elapsedMs = timeMs - start
        if (elapsedMs < config.slowAdaptationCadenceMinutes * 60_000L) return false

        val fastingReady = fastingSampleCount >= config.slowAdaptationMinCleanSamples
        val postprandialReady = postprandialSampleCount >= config.slowAdaptationMinCleanSamples
        if (!fastingReady && !postprandialReady) return false

        val anchor = lastAdaptationTimeMs ?: start
        val elapsedDays = minOf(1.0, max((timeMs - anchor).coerceAtLeast(0L) / DAY_MS, 1e-3))
        val maxStep = config.slowAdaptationMaxDailyStepSd * elapsedDays
        var updated = deviates

        if (fastingReady) {
            val meanFcPerKg = (fastingFcSum / fastingSampleCount) / baseParameters.bwKg
            val evidence = normalizedEvidence(meanFcPerKg)
            val rawDelta = -FASTING_GAIN * evidence - PRIOR_PULL_WEIGHT * updated.pSens
            val delta = rawDelta.coerceIn(-maxStep, maxStep)
            updated = updated.copy(
                pSens = (updated.pSens + delta)
                    .coerceIn(-ParameterDeviates.MAX_ABS_DEVIATE, ParameterDeviates.MAX_ABS_DEVIATE)
            )
        }
        if (postprandialReady) {
            val meanFcPerKg = (postprandialFcSum / postprandialSampleCount) / baseParameters.bwKg
            val evidence = normalizedEvidence(meanFcPerKg, POSTPRANDIAL_DEADBAND_PER_KG)
            val rawDelta = AG_GAIN * evidence - PRIOR_PULL_WEIGHT * updated.pAg
            val delta = rawDelta.coerceIn(-maxStep, maxStep)
            updated = updated.copy(
                pAg = (updated.pAg + delta)
                    .coerceIn(-ParameterDeviates.MAX_ABS_DEVIATE, ParameterDeviates.MAX_ABS_DEVIATE)
            )
        }

        val changed = updated != deviates
        deviates = sanitize(updated)
        cycleStartMs = timeMs
        lastAdaptationTimeMs = timeMs
        clearSamples()
        return changed
    }

    private fun clearSamples() {
        fastingSampleCount = 0
        fastingFcSum = 0.0
        postprandialSampleCount = 0
        postprandialFcSum = 0.0
    }

    private fun normalizedEvidence(meanFcPerKg: Double, deadbandPerKg: Double = FC_DEADBAND_PER_KG): Double {
        val magnitude = abs(meanFcPerKg)
        if (magnitude <= deadbandPerKg) return 0.0
        val excess = (magnitude - deadbandPerKg) * sign(meanFcPerKg)
        return (excess / EVIDENCE_SCALE_PER_KG).coerceIn(-1.0, 1.0)
    }

    private fun sanitize(input: ParameterDeviates): ParameterDeviates =
        ParameterDeviates(
            pSens = finiteOrZero(input.pSens),
            pEgp = finiteOrZero(input.pEgp),
            pF01 = finiteOrZero(input.pF01),
            pTmaxI = finiteOrZero(input.pTmaxI),
            pAg = finiteOrZero(input.pAg)
        ).clamped(ParameterDeviates.MAX_ABS_DEVIATE)

    private fun finiteOrZero(value: Double): Double = if (value.isFinite()) value else 0.0

    private companion object {
        const val DAY_MS = 86_400_000.0
        const val FC_DEADBAND_PER_KG = 4e-4
        const val POSTPRANDIAL_DEADBAND_PER_KG = 2.5e-3
        const val MAX_FASTING_ROC_MMOL_PER_5M = 0.08
        const val MAX_FASTING_POS_FC_PER_KG = 4.5e-3
        const val MAX_FASTING_ABS_FC_PER_KG = 6.0e-3
        const val MAX_PLATEAU_GLUCOSE_MMOL_L = 16.5
        const val MAX_PLATEAU_ROC_MMOL_PER_5M = 0.08
        const val MAX_PLATEAU_POS_FC_PER_KG = 24.0e-3
        const val MIN_CONSECUTIVE_PLATEAU_TICKS = 4
        const val EVIDENCE_SCALE_PER_KG = 3.5e-3
        const val FASTING_GAIN = 0.55
        const val AG_GAIN = 0.20
        const val PRIOR_PULL_WEIGHT = 0.12
    }
}
