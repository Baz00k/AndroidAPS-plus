package app.aaps.plus.closedloop.sim.metrics

import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConsensusMetricsTest {

    @Test
    fun attd2019BoundaryClassificationIsInclusiveOnIntegerMgdlBounds() {
        val values = listOf(53.9, 54.0, 69.9, 70.0, 180.0, 180.1, 250.0, 250.1)
        val m = ConsensusMetrics.compute(values)

        assertEquals(8, m.sampleCount)
        assertEquals(0, m.excludedWarmupCount)
        assertEquals(25.0, m.tirPct)
        assertEquals(37.5, m.tbr70Pct)
        assertEquals(12.5, m.tbr54Pct)
        assertEquals(37.5, m.tar180Pct)
        assertEquals(12.5, m.tar250Pct)
    }

    @Test
    fun meanSdCvAndGmiMatchPublishedFormulas() {
        val values = listOf(100.0, 120.0, 140.0, 160.0)
        val m = ConsensusMetrics.compute(values)

        assertEquals(130.0, m.meanMgdl)
        assertEquals(22.36, m.sdMgdl)
        assertEquals(25.82, m.sampleSdMgdl)
        assertEquals(17.2, m.cvPct)
        assertTrue(abs(m.gmiPct - 6.42) < 1e-6)
    }

    @Test
    fun warmupExclusionAppliesToSummaryButNeverToHardSafetyGates() {
        val plasma = listOf(50.0, 100.0, 110.0, 120.0)
        val sensor = listOf(55.0, 100.0, 110.0, 120.0)

        val summary = ConsensusMetrics.compute(sensor, warmupSampleCount = 1)
        assertEquals(3, summary.sampleCount)
        assertEquals(1, summary.excludedWarmupCount)
        assertEquals(100.0, summary.tirPct)
        assertEquals(0.0, summary.tbr70Pct)

        val gates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = plasma,
            fullSensorValuesMgdl = sensor,
            sensorSummaryMetrics = summary,
            expectation = GateExpectation(gates = "strict", allowPlasmaBelow54 = false),
            nonFiniteOutputCount = 0
        )
        assertFalse(gates.passed)
        assertEquals(1, gates.fullPlasmaTbr54Count)
        assertEquals(50.0, gates.fullMinPlasmaMgdl)
        assertTrue(gates.violations.any { it.contains("plasmaBelow54Count=1") })
    }

    @Test
    fun edgeCasesEmptyAllNanFullWarmupAndSingleSample() {
        val empty = ConsensusMetrics.compute(emptyList())
        assertEquals(0, empty.sampleCount)
        assertEquals(0.0, empty.meanMgdl)
        assertEquals(0.0, empty.gmiPct)

        val allNan = ConsensusMetrics.compute(listOf(Double.NaN, Double.POSITIVE_INFINITY))
        assertEquals(0, allNan.sampleCount)
        assertEquals(0.0, allNan.tirPct)

        val allWarmup = ConsensusMetrics.compute(listOf(100.0, 110.0), warmupSampleCount = 5)
        assertEquals(0, allWarmup.sampleCount)
        assertEquals(2, allWarmup.excludedWarmupCount)

        val single = ConsensusMetrics.compute(listOf(115.0))
        assertEquals(1, single.sampleCount)
        assertEquals(115.0, single.meanMgdl)
        assertEquals(0.0, single.sdMgdl)
        assertEquals(0.0, single.sampleSdMgdl)
        assertEquals(100.0, single.tirPct)
    }
}
