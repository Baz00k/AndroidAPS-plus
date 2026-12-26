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
        // TIR: 70.0, 180.0 -> 2/8 = 25%
        assertEquals(25.0, m.tirPct)
        // TBR <70: 53.9, 54.0, 69.9 -> 3/8 = 37.5%
        assertEquals(37.5, m.tbr70Pct)
        // TBR <54: 53.9 -> 1/8 = 12.5%
        assertEquals(12.5, m.tbr54Pct)
        // TAR >180: 180.1, 250.0, 250.1 -> 3/8 = 37.5%
        assertEquals(37.5, m.tar180Pct)
        // TAR >250: 250.1 -> 1/8 = 12.5%
        assertEquals(12.5, m.tar250Pct)
    }

    @Test
    fun meanSdCvAndGmiMatchPublishedFormulas() {
        val values = listOf(100.0, 120.0, 140.0, 160.0)
        val m = ConsensusMetrics.compute(values)

        assertEquals(130.0, m.meanMgdl)
        // Population variance = ((30^2 + 10^2 + 10^2 + 30^2)/4) = 500 -> sqrt(500) = 22.360679...
        assertEquals(22.36, m.sdMgdl)
        // Sample variance = 2000/3 = 666.6667 -> sqrt = 25.81988...
        assertEquals(25.82, m.sampleSdMgdl)
        // %CV = 100 * 22.360679 / 130 = 17.20%
        assertEquals(17.2, m.cvPct)
        // GMI = 3.31 + 0.02392 * 130 = 6.4196 -> 6.42%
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
}
