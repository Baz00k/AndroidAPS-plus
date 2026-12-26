package app.aaps.plus.closedloop.sim.sensor

import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SimSensorTest {

    private val startMs = VirtualClock.parseIsoUtcMs("2024-03-30T22:00:00Z")

    @Test
    fun seededNoiseIsDeterministicAndClamped() {
        val s1 = SimSensor(noiseSeed = 42L, noiseStdMgdl = 5.0, floorMgdl = 39.0, ceilingMgdl = 600.0)
        val s2 = SimSensor(noiseSeed = 42L, noiseStdMgdl = 5.0, floorMgdl = 39.0, ceilingMgdl = 600.0)
        val s3 = SimSensor(noiseSeed = 99L, noiseStdMgdl = 5.0, floorMgdl = 39.0, ceilingMgdl = 600.0)

        val trace1 = List(6) { i -> s1.sample(startMs + i * 300_000L, 120.0).sensorMgdl }
        val trace2 = List(6) { i -> s2.sample(startMs + i * 300_000L, 120.0).sensorMgdl }
        val trace3 = List(6) { i -> s3.sample(startMs + i * 300_000L, 120.0).sensorMgdl }

        assertEquals(trace1, trace2)
        assertNotEquals(trace1, trace3)

        val clampedLow = s1.sample(startMs + 6 * 300_000L, 10.0).sensorMgdl
        val clampedHigh = s1.sample(startMs + 7 * 300_000L, 700.0).sensorMgdl
        assertEquals(39.0, clampedLow)
        assertEquals(600.0, clampedHigh)
    }

    @Test
    fun perturbationsProduceExpectedSensorConditions() {
        val sensor = SimSensor(noiseSeed = 1L, noiseStdMgdl = 0.0)
        sensor.schedulePerturbation(startMs + 5 * 60_000L, SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 10))
        sensor.schedulePerturbation(startMs + 15 * 60_000L, SensorEvent(SensorPerturbationKind.STALE, durationMinutes = 5, timestampOffsetMinutes = 25))
        sensor.schedulePerturbation(startMs + 20 * 60_000L, SensorEvent(SensorPerturbationKind.FLAT, durationMinutes = 10, valueMgdl = 135.0))
        sensor.schedulePerturbation(startMs + 30 * 60_000L, SensorEvent(SensorPerturbationKind.OUT_OF_RANGE, durationMinutes = 5, valueMgdl = 38.0, noiseLevel = 4.0))
        sensor.schedulePerturbation(startMs + 35 * 60_000L, SensorEvent(SensorPerturbationKind.FUTURE_DATED, durationMinutes = 5, timestampOffsetMinutes = 15))
        sensor.schedulePerturbation(startMs + 40 * 60_000L, SensorEvent(SensorPerturbationKind.OUT_OF_ORDER, durationMinutes = 10, timestampOffsetMinutes = 10))

        val s0 = sensor.sample(startMs, 110.0)
        assertFalse(s0.gapActive)
        assertEquals(110.0, s0.sensorMgdl)

        val sGap = sensor.sample(startMs + 5 * 60_000L, 115.0)
        assertTrue(sGap.gapActive)
        assertEquals(startMs, sGap.readingTimeMs)

        val sStale = sensor.sample(startMs + 15 * 60_000L, 120.0)
        assertEquals(startMs - 10 * 60_000L, sStale.readingTimeMs)

        sensor.sample(startMs + 20 * 60_000L, 130.0)
        val sFlat2 = sensor.sample(startMs + 25 * 60_000L, 145.0)
        assertTrue(sFlat2.flatBGsDetected)
        assertEquals(135.0, sFlat2.sensorMgdl)

        val sOor = sensor.sample(startMs + 30 * 60_000L, 150.0)
        assertEquals(38.0, sOor.sensorMgdl)
        assertEquals(4.0, sOor.noise)

        val sFuture = sensor.sample(startMs + 35 * 60_000L, 155.0)
        assertEquals(startMs + 50 * 60_000L, sFuture.readingTimeMs)

        val sOoo1 = sensor.sample(startMs + 40 * 60_000L, 160.0)
        val sOoo2 = sensor.sample(startMs + 45 * 60_000L, 165.0)
        assertTrue(sOoo2.readingTimeMs < sOoo1.readingTimeMs)
    }

    @Test
    fun gapAtTimeZeroDoesNotLeakLiveGlucoseOrCurrentTimestamp() {
        val sensor = SimSensor(noiseSeed = 5L, noiseStdMgdl = 0.0)
        sensor.schedulePerturbation(startMs, SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 10))

        val s0 = sensor.sample(startMs, 142.0)
        assertTrue(s0.gapActive)
        assertEquals(0L, s0.readingTimeMs)
        assertTrue(s0.sensorMgdl.isNaN())

        val gs = sensor.buildGlucoseStatus(startMs)
        assertEquals(0L, gs.date)
        assertEquals(0.0, gs.glucose)
    }

    @Test
    fun buildGlucoseStatusComputesDeltaShortAndLongAvgDeltas() {
        val sensor = SimSensor(noiseSeed = 7L, noiseStdMgdl = 0.0)
        // Ramp by +2 mg/dL per 5m for 35m (8 readings), then jump +6 mg/dL on the final 5m step.
        val series = listOf(100.0, 102.0, 104.0, 106.0, 108.0, 110.0, 112.0, 114.0, 120.0)
        var lastMs = startMs
        for ((idx, value) in series.withIndex()) {
            lastMs = startMs + idx * VirtualClock.MS_PER_FIVE_MINUTES
            sensor.sample(lastMs, value)
        }

        val gs = sensor.buildGlucoseStatus(lastMs)
        assertEquals(120.0, gs.glucose)
        assertEquals(lastMs, gs.date)
        // delta window [2.5m..10m] includes 5m (+6/1=6) and 10m (+8/2=4) -> avg = 5.0
        assertTrue(abs(gs.delta - 5.0) < 1e-6)
        // shortAvgDelta window [2.5m..17.5m] includes 5m (6), 10m (4), 15m (10/3=3.3333) -> avg = 4.4444
        assertTrue(abs(gs.shortAvgDelta - (6.0 + 4.0 + 10.0 / 3.0) / 3.0) < 1e-6)
        // longAvgDelta window [17.5m..47.5m] includes 20m..40m (each lower than shortAvgDelta)
        assertTrue(gs.longAvgDelta < gs.shortAvgDelta)
        assertTrue(gs.longAvgDelta > 2.0)
    }
}
