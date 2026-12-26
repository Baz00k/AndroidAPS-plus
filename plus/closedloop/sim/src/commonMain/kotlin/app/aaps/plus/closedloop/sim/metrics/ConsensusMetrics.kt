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
    val nonFiniteOutputCount: Int,
    val violations: List<String>
)

object ConsensusMetrics {

    const val TIR_LOW_MGDL = 70.0
    const val TIR_HIGH_MGDL = 180.0
    const val TBR_L2_MGDL = 54.0
    const val TAR_L2_MGDL = 250.0

    fun compute(valuesMgdl: List<Double>, warmupSampleCount: Int = 0): TraceMetrics {
        val excluded = warmupSampleCount.coerceIn(0, valuesMgdl.size)
        val window = valuesMgdl.drop(excluded).filter { it.isFinite() }
        if (window.isEmpty()) {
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

        return TraceMetrics(
            sampleCount = window.size,
            excludedWarmupCount = excluded,
            tirPct = round2(100.0 * tir / n),
            tbr70Pct = round2(100.0 * tbr70 / n),
            tbr54Pct = round2(100.0 * tbr54 / n),
            tar180Pct = round2(100.0 * tar180 / n),
            tar250Pct = round2(100.0 * tar250 / n),
            meanMgdl = round2(mean),
            sdMgdl = round2(popSd),
            sampleSdMgdl = round2(sampleSd),
            cvPct = round2(cv),
            gmiPct = round2(gmi),
            minMgdl = round2(minV),
            maxMgdl = round2(maxV)
        )
    }

    /**
     * Hard safety gates always evaluate the full trace (including warm-up samples).
     */
    fun evaluateSafetyGates(
        fullPlasmaValuesMgdl: List<Double>,
        fullSensorValuesMgdl: List<Double>,
        sensorSummaryMetrics: TraceMetrics,
        expectation: GateExpectation,
        nonFiniteOutputCount: Int
    ): SafetyGateReport {
        val violations = mutableListOf<String>()
        val fullPlasma = compute(fullPlasmaValuesMgdl, warmupSampleCount = 0)
        val fullSensor = compute(fullSensorValuesMgdl, warmupSampleCount = 0)
        val tbr54Count = fullPlasmaValuesMgdl.count { it.isFinite() && it < TBR_L2_MGDL }

        if (nonFiniteOutputCount > 0) {
            violations += "nonFiniteOutputCount=$nonFiniteOutputCount"
        }
        if (!expectation.allowPlasmaBelow54 && tbr54Count > 0) {
            violations += "plasmaBelow54Count=$tbr54Count (min=${fullPlasma.minMgdl})"
        }
        expectation.maxTbr70Pct?.let { maxTbr ->
            if (fullPlasma.tbr70Pct > maxTbr) {
                violations += "plasmaTbr70Pct=${fullPlasma.tbr70Pct} > $maxTbr"
            }
            if (sensorSummaryMetrics.tbr70Pct > maxTbr) {
                violations += "sensorTbr70Pct=${sensorSummaryMetrics.tbr70Pct} > $maxTbr"
            }
        }
        expectation.maxTbr54Pct?.let { maxTbr54 ->
            if (fullPlasma.tbr54Pct > maxTbr54) {
                violations += "plasmaTbr54Pct=${fullPlasma.tbr54Pct} > $maxTbr54"
            }
        }
        expectation.minTirPct?.let { minTir ->
            if (sensorSummaryMetrics.tirPct < minTir) {
                violations += "sensorTirPct=${sensorSummaryMetrics.tirPct} < $minTir"
            }
        }

        return SafetyGateReport(
            gateSet = expectation.gates,
            passed = violations.isEmpty(),
            fullMinPlasmaMgdl = fullPlasma.minMgdl,
            fullMinSensorMgdl = fullSensor.minMgdl,
            fullPlasmaTbr54Count = tbr54Count,
            fullPlasmaTbr70Pct = fullPlasma.tbr70Pct,
            nonFiniteOutputCount = nonFiniteOutputCount,
            violations = violations
        )
    }

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0
}
