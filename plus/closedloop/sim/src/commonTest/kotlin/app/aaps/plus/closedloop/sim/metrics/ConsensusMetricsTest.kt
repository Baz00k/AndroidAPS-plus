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
            expectation = GateExpectation(gates = "strict", allowPlasmaBelow54 = false),
            nonFiniteOutputCount = 0,
            warmupSampleCount = 1
        )
        assertFalse(gates.passed)
        assertEquals(1, gates.fullPlasmaTbr54Count)
        assertEquals(50.0, gates.fullMinPlasmaMgdl)
        assertTrue(gates.violations.any { it.contains("plasmaBelow54Count=1") })
    }

    @Test
    fun safetyGatesFailOnEmptyOrNonFinitePlasmaAndUseUnroundedThresholds() {
        val emptyGates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = emptyList(),
            fullSensorValuesMgdl = emptyList(),
            expectation = GateExpectation(gates = "strict"),
            nonFiniteOutputCount = 0
        )
        assertFalse(emptyGates.passed)
        assertTrue(emptyGates.violations.contains("emptyPlasmaTrace"))

        val nanGates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = listOf(110.0, Double.NaN, 120.0),
            fullSensorValuesMgdl = listOf(110.0, 115.0, 120.0),
            expectation = GateExpectation(gates = "strict"),
            nonFiniteOutputCount = 0
        )
        assertFalse(nanGates.passed)
        assertEquals(1, nanGates.nonFinitePlasmaCount)

        val negInfGates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = listOf(110.0, Double.NEGATIVE_INFINITY),
            fullSensorValuesMgdl = listOf(110.0, 115.0),
            expectation = GateExpectation(gates = "strict"),
            nonFiniteOutputCount = 0
        )
        assertFalse(negInfGates.passed)
        assertEquals(1, negInfGates.nonFinitePlasmaCount)

        // 3/299 = 1.00334...% > 1.0% (would have rounded to 1.00% if compared after round2).
        val unroundedPlasma = List(3) { 65.0 } + List(296) { 110.0 }
        val unroundedGates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = unroundedPlasma,
            fullSensorValuesMgdl = unroundedPlasma,
            expectation = GateExpectation(gates = "strict", maxTbr70Pct = 1.0),
            nonFiniteOutputCount = 0
        )
        assertFalse(unroundedGates.passed)

        // Sensor maxTbr54Pct is enforced independently of plasma.
        val sensorTbr54Gates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = listOf(80.0, 80.0, 80.0, 80.0),
            fullSensorValuesMgdl = listOf(50.0, 80.0, 80.0, 80.0),
            expectation = GateExpectation(gates = "strict", maxTbr54Pct = 0.0),
            nonFiniteOutputCount = 0
        )
        assertFalse(sensorTbr54Gates.passed)
        assertTrue(sensorTbr54Gates.violations.any { it.startsWith("sensorTbr54Pct=") })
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
