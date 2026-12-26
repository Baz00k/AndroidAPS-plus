package app.aaps.plus.closedloop.sim.artifact

import app.aaps.plus.closedloop.sim.metrics.SafetyGateReport
import app.aaps.plus.closedloop.sim.metrics.TraceMetrics
import app.aaps.plus.closedloop.sim.pump.CommandOutcome
import app.aaps.plus.closedloop.sim.pump.FiredFault
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.ScenarioSeeds
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.round

@Serializable
data class DivergenceHorizon(
    val totalCycles: Int,
    val matchingCycles: Int,
    val firstDivergentCycleIndex: Int? = null,
    val firstDivergentTimeMs: Long? = null,
    val field: String? = null,
    val expected: String? = null,
    val actual: String? = null
) {

    val hasDiverged: Boolean
        get() = firstDivergentCycleIndex != null
}

@Serializable
data class CycleRecord(
    val cycleIndex: Int,
    val timeMs: Long,
    val sensorMgdl: Double?,
    val plasmaMgdl: Double,
    val flatBGsDetected: Boolean,
    val gapActive: Boolean,
    val iob: Double,
    val cob: Double,
    val requestedRateUph: Double?,
    val requestedDurationMin: Int?,
    val requestedBolusUnits: Double?,
    val tbrOutcome: CommandOutcome?,
    val bolusOutcome: CommandOutcome?,
    val fallbackTriggered: Boolean,
    val fallbackRateUph: Double? = null,
    val fallbackDurationMin: Int? = null,
    val fallbackTbrOutcome: CommandOutcome? = null,
    val deliveredBasalUph: Double,
    val deliveredBolusUnits: Double,
    val limitingFactor: String,
    val reason: String
)

@Serializable
data class RunArtifact(
    val harnessVersion: String = HARNESS_VERSION,
    val scenarioId: String,
    val plantId: String,
    val seeds: ScenarioSeeds,
    val clockZone: String,
    val controller: ControllerConfig,
    val inputDigest: String,
    val divergenceHorizon: DivergenceHorizon? = null,
    val sensorMetrics: TraceMetrics,
    val plasmaMetrics: TraceMetrics,
    val safetyGates: SafetyGateReport,
    val firedFaults: List<FiredFault>,
    val totalGroundTruthBolusUnits: Double,
    val totalAppVisibleBolusUnits: Double,
    val trace: List<CycleRecord>
) {

    fun toJson(): String = artifactJson.encodeToString(serializer(), this)

    fun formatGoldenSummary(): String = buildString {
        appendLine("harnessVersion=$harnessVersion")
        appendLine("scenarioId=$scenarioId")
        appendLine("plantId=$plantId")
        appendLine("clockZone=$clockZone")
        appendLine("seeds=sensor:${seeds.sensorNoise},meal:${seeds.mealJitter},fault:${seeds.deliveryFaults}")
        appendLine("controller=${controller.algorithm}(dynIsf=${controller.dynIsfMode},smb=${controller.microBolusAllowed})")
        appendLine("inputDigest=$inputDigest")
        appendLine("cycles=${trace.size}")
        appendLine("sensorMetrics=n:${sensorMetrics.sampleCount},warmup:${sensorMetrics.excludedWarmupCount},tir:${fmt2(sensorMetrics.tirPct)},tbr70:${fmt2(sensorMetrics.tbr70Pct)},tbr54:${fmt2(sensorMetrics.tbr54Pct)},tar180:${fmt2(sensorMetrics.tar180Pct)},tar250:${fmt2(sensorMetrics.tar250Pct)},mean:${fmt2(sensorMetrics.meanMgdl)},sd:${fmt2(sensorMetrics.sdMgdl)},cv:${fmt2(sensorMetrics.cvPct)},gmi:${fmt2(sensorMetrics.gmiPct)},min:${fmt2(sensorMetrics.minMgdl)},max:${fmt2(sensorMetrics.maxMgdl)}")
        appendLine("plasmaMetrics=n:${plasmaMetrics.sampleCount},warmup:${plasmaMetrics.excludedWarmupCount},tir:${fmt2(plasmaMetrics.tirPct)},tbr70:${fmt2(plasmaMetrics.tbr70Pct)},tbr54:${fmt2(plasmaMetrics.tbr54Pct)},tar180:${fmt2(plasmaMetrics.tar180Pct)},tar250:${fmt2(plasmaMetrics.tar250Pct)},mean:${fmt2(plasmaMetrics.meanMgdl)},sd:${fmt2(plasmaMetrics.sdMgdl)},cv:${fmt2(plasmaMetrics.cvPct)},gmi:${fmt2(plasmaMetrics.gmiPct)},min:${fmt2(plasmaMetrics.minMgdl)},max:${fmt2(plasmaMetrics.maxMgdl)}")
        appendLine("safetyGates=set:${safetyGates.gateSet},passed:${safetyGates.passed},minPlasma:${fmt2(safetyGates.fullMinPlasmaMgdl)},nonFinitePlasma:${safetyGates.nonFinitePlasmaCount},nonFinite:${safetyGates.nonFiniteOutputCount},invalid:${safetyGates.invalidOutputCount},violations:${safetyGates.violations.joinToString(";")}")
        appendLine("bolusTotals=groundTruth:${fmt2(totalGroundTruthBolusUnits)},appVisible:${fmt2(totalAppVisibleBolusUnits)}")
        appendLine("firedFaults=${firedFaults.size}")
        for (fault in firedFaults) {
            appendLine("  fault@${fault.timeMs}:${fault.fault}:${fault.command ?: fault.alarm ?: "-"}:${fault.detail}")
        }
        appendLine("commands:")
        for (c in trace) {
            val sensorStr = c.sensorMgdl?.let { fmt1(it) } ?: "-"
            val rateStr = c.requestedRateUph?.let { fmt2(it) } ?: "-"
            val durStr = c.requestedDurationMin?.toString() ?: "-"
            val bolStr = c.requestedBolusUnits?.let { fmt2(it) } ?: "-"
            val fbSuffix = if (c.fallbackTriggered) {
                val fbRate = c.fallbackRateUph?.let { fmt2(it) } ?: "-"
                val fbDur = c.fallbackDurationMin?.toString() ?: "-"
                " fb=($fbRate/${fbDur}m:${c.fallbackTbrOutcome ?: "-"})"
            } else {
                ""
            }
            val flatFlag = if (c.flatBGsDetected) " flat" else ""
            appendLine(
                "  #${c.cycleIndex}@${c.timeMs} s=$sensorStr p=${fmt1(c.plasmaMgdl)} " +
                    "iob=${fmt2(c.iob)} cob=${fmt1(c.cob)} " +
                    "req=($rateStr/${durStr}m,$bolStr) " +
                    "out=(${c.tbrOutcome ?: "-"},${c.bolusOutcome ?: "-"})$fbSuffix " +
                    "del=(${fmt2(c.deliveredBasalUph)},${fmt2(c.deliveredBolusUnits)}) " +
                    "lim=${c.limitingFactor}$flatFlag"
            )
        }
    }

    companion object {

        const val HARNESS_VERSION = "0.1.0-stage0"

        private val artifactJson = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        fun fnv1a64Hex(input: String): String {
            var hash = -0x340d631b7bdddcdbL
            val prime = 0x100000001b3L
            for (b in input.encodeToByteArray()) {
                hash = (hash xor (b.toLong() and 0xffL)) * prime
            }
            return hash.toULong().toString(16).padStart(16, '0')
        }

        internal fun fmt2(value: Double): String {
            if (!value.isFinite()) return nonFiniteLabel(value)
            val scaled = round(value * 100.0).toLong()
            val sign = if (scaled < 0) "-" else ""
            val absVal = if (scaled < 0) -scaled else scaled
            val whole = absVal / 100
            val frac = (absVal % 100).toString().padStart(2, '0')
            return "$sign$whole.$frac"
        }

        internal fun fmt1(value: Double): String {
            if (!value.isFinite()) return nonFiniteLabel(value)
            val scaled = round(value * 10.0).toLong()
            val sign = if (scaled < 0) "-" else ""
            val absVal = if (scaled < 0) -scaled else scaled
            val whole = absVal / 10
            val frac = absVal % 10
            return "$sign$whole.$frac"
        }

        private fun nonFiniteLabel(value: Double): String = when {
            value.isNaN() -> "NaN"
            value > 0 -> "Inf"
            else -> "-Inf"
        }
    }
}
