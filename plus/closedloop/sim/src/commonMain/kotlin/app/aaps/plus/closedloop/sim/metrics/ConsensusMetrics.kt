package app.aaps.plus.closedloop.sim.metrics

import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import kotlinx.serialization.Serializable
import kotlin.math.round
import kotlin.math.sqrt

/**
 * 2019 ATTD international consensus CGM metrics on a fixed 5-minute grid.
 * Uses explicit inclusive mg/dL bounds (TIR 70..180, TBR <70 and <54, TAR >180 and >250).
 * [sdMgdl] is population SD (denominator N) across the grid; [sampleSdMgdl] uses N - 1.
 */
@Serializable
data class TraceMetrics(
    val sampleCount: Int,
    val excludedWarmupCount: Int,
    val tirPct: Double,
    val tbr70Pct: Double,
    val tbr54Pct: Double,
    val tar180Pct: Double,
    val tar250Pct: Double,
    val meanMgdl: Double,
    val sdMgdl: Double,
    val sampleSdMgdl: Double,
    val cvPct: Double,
    val gmiPct: Double,
    val minMgdl: Double,
    val maxMgdl: Double
)

@Serializable
data class SafetyGateReport(
    val gateSet: String,
    val passed: Boolean,
    val fullMinPlasmaMgdl: Double,
    val fullMinSensorMgdl: Double,
    val fullPlasmaTbr54Count: Int,
    val fullPlasmaTbr70Pct: Double,
    val nonFinitePlasmaCount: Int,
    val nonFiniteOutputCount: Int,
    val invalidOutputCount: Int,
    val violations: List<String>
)

object ConsensusMetrics {

    const val TIR_LOW_MGDL = 70.0
    const val TIR_HIGH_MGDL = 180.0
    const val TBR_L2_MGDL = 54.0
    const val TAR_L2_MGDL = 250.0

    private data class RawBandStats(
        val count: Int,
        val tirPct: Double,
        val tbr70Pct: Double,
        val tbr54Pct: Double,
        val tar180Pct: Double,
        val tar250Pct: Double,
        val mean: Double,
        val popSd: Double,
        val sampleSd: Double,
        val cv: Double,
        val gmi: Double,
        val minV: Double,
        val maxV: Double
    )

    fun compute(valuesMgdl: List<Double>, warmupSampleCount: Int = 0): TraceMetrics {
        val excluded = warmupSampleCount.coerceIn(0, valuesMgdl.size)
        val raw = computeRaw(valuesMgdl.drop(excluded))
        if (raw.count == 0) {
            return TraceMetrics(
                sampleCount = 0,
                excludedWarmupCount = excluded,
                tirPct = 0.0,
                tbr70Pct = 0.0,
                tbr54Pct = 0.0,
                tar180Pct = 0.0,
                tar250Pct = 0.0,
                meanMgdl = 0.0,
                sdMgdl = 0.0,
                sampleSdMgdl = 0.0,
                cvPct = 0.0,
                gmiPct = 0.0,
                minMgdl = 0.0,
                maxMgdl = 0.0
            )
        }
        return TraceMetrics(
            sampleCount = raw.count,
            excludedWarmupCount = excluded,
            tirPct = round2(raw.tirPct),
            tbr70Pct = round2(raw.tbr70Pct),
            tbr54Pct = round2(raw.tbr54Pct),
            tar180Pct = round2(raw.tar180Pct),
            tar250Pct = round2(raw.tar250Pct),
            meanMgdl = round2(raw.mean),
            sdMgdl = round2(raw.popSd),
            sampleSdMgdl = round2(raw.sampleSd),
            cvPct = round2(raw.cv),
            gmiPct = round2(raw.gmi),
            minMgdl = round2(raw.minV),
            maxMgdl = round2(raw.maxV)
        )
    }

    /**
     * Hard safety gates always evaluate the full trace (including warm-up samples)
     * against unrounded percentages and reject empty or non-finite plasma traces.
     */
    fun evaluateSafetyGates(
        fullPlasmaValuesMgdl: List<Double>,
        fullSensorValuesMgdl: List<Double>,
        expectation: GateExpectation,
        nonFiniteOutputCount: Int,
        invalidOutputCount: Int = 0,
        warmupSampleCount: Int = 0
    ): SafetyGateReport {
        val violations = mutableListOf<String>()
        val nonFinitePlasmaCount = fullPlasmaValuesMgdl.count { !it.isFinite() }
        val fullPlasmaRaw = computeRaw(fullPlasmaValuesMgdl)
        val fullSensorRaw = computeRaw(fullSensorValuesMgdl)
        val sensorExcluded = warmupSampleCount.coerceIn(0, fullSensorValuesMgdl.size)
        val sensorSummaryRaw = computeRaw(fullSensorValuesMgdl.drop(sensorExcluded))
        val tbr54Count = fullPlasmaValuesMgdl.count { it.isFinite() && it < TBR_L2_MGDL }

        if (fullPlasmaValuesMgdl.isEmpty()) {
            violations += "emptyPlasmaTrace"
        }
        if (nonFinitePlasmaCount > 0) {
            violations += "nonFinitePlasmaCount=$nonFinitePlasmaCount"
        }
        if (nonFiniteOutputCount > 0) {
            violations += "nonFiniteOutputCount=$nonFiniteOutputCount"
        }
        if (invalidOutputCount > 0) {
            violations += "invalidOutputCount=$invalidOutputCount"
        }
        if (!expectation.allowPlasmaBelow54 && tbr54Count > 0) {
            violations += "plasmaBelow54Count=$tbr54Count (min=${round2(fullPlasmaRaw.minV)})"
        }
        expectation.maxTbr70Pct?.let { maxTbr ->
            if (fullPlasmaRaw.tbr70Pct > maxTbr) {
                violations += "plasmaTbr70Pct=${round2(fullPlasmaRaw.tbr70Pct)} > $maxTbr"
            }
            if (sensorSummaryRaw.count > 0 && sensorSummaryRaw.tbr70Pct > maxTbr) {
                violations += "sensorTbr70Pct=${round2(sensorSummaryRaw.tbr70Pct)} > $maxTbr"
            }
        }
        expectation.maxTbr54Pct?.let { maxTbr54 ->
            if (fullPlasmaRaw.tbr54Pct > maxTbr54) {
                violations += "plasmaTbr54Pct=${round2(fullPlasmaRaw.tbr54Pct)} > $maxTbr54"
            }
            if (sensorSummaryRaw.count > 0 && sensorSummaryRaw.tbr54Pct > maxTbr54) {
                violations += "sensorTbr54Pct=${round2(sensorSummaryRaw.tbr54Pct)} > $maxTbr54"
            }
        }
        expectation.minTirPct?.let { minTir ->
            if (sensorSummaryRaw.count == 0 || sensorSummaryRaw.tirPct < minTir) {
                violations += "sensorTirPct=${round2(sensorSummaryRaw.tirPct)} < $minTir"
            }
        }

        return SafetyGateReport(
            gateSet = expectation.gates,
            passed = violations.isEmpty(),
            fullMinPlasmaMgdl = if (fullPlasmaRaw.count > 0) round2(fullPlasmaRaw.minV) else 0.0,
            fullMinSensorMgdl = if (fullSensorRaw.count > 0) round2(fullSensorRaw.minV) else 0.0,
            fullPlasmaTbr54Count = tbr54Count,
            fullPlasmaTbr70Pct = round2(fullPlasmaRaw.tbr70Pct),
            nonFinitePlasmaCount = nonFinitePlasmaCount,
            nonFiniteOutputCount = nonFiniteOutputCount,
            invalidOutputCount = invalidOutputCount,
            violations = violations
        )
    }

    private fun computeRaw(values: List<Double>): RawBandStats {
        val window = values.filter { it.isFinite() }
        if (window.isEmpty()) {
            return RawBandStats(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val n = window.size.toDouble()
        var tir = 0
        var tbr70 = 0
        var tbr54 = 0
        var tar180 = 0
        var tar250 = 0
        var sum = 0.0
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY

        for (v in window) {
            if (v in TIR_LOW_MGDL..TIR_HIGH_MGDL) tir++
            if (v < TIR_LOW_MGDL) tbr70++
            if (v < TBR_L2_MGDL) tbr54++
            if (v > TIR_HIGH_MGDL) tar180++
            if (v > TAR_L2_MGDL) tar250++
            sum += v
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }

        val mean = sum / n
        var sumSq = 0.0
        for (v in window) {
            val d = v - mean
            sumSq += d * d
        }
        val popSd = sqrt(sumSq / n)
        val sampleSd = if (window.size > 1) sqrt(sumSq / (n - 1.0)) else 0.0
        val cv = if (mean > 0.0) 100.0 * popSd / mean else 0.0
        val gmi = 3.31 + 0.02392 * mean

        return RawBandStats(
            count = window.size,
            tirPct = 100.0 * tir / n,
            tbr70Pct = 100.0 * tbr70 / n,
            tbr54Pct = 100.0 * tbr54 / n,
            tar180Pct = 100.0 * tar180 / n,
            tar250Pct = 100.0 * tar250 / n,
            mean = mean,
            popSd = popSd,
            sampleSd = sampleSd,
            cv = cv,
            gmi = gmi,
            minV = minV,
            maxV = maxV
        )
    }

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0
}
