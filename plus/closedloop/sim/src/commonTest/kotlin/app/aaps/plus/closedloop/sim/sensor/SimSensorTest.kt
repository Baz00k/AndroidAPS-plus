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
    fun perturbationsAndPostPerturbationGlucoseStatusBehaveCleanly() {
        val sensor = SimSensor(noiseSeed = 1L, noiseStdMgdl = 0.0)
        sensor.schedulePerturbation(startMs + 5 * 60_000L, SensorEvent(SensorPerturbationKind.GAP, durationMinutes = 5))
        sensor.schedulePerturbation(startMs + 10 * 60_000L, SensorEvent(SensorPerturbationKind.STALE, durationMinutes = 5, timestampOffsetMinutes = 25))
        sensor.schedulePerturbation(startMs + 15 * 60_000L, SensorEvent(SensorPerturbationKind.FLAT, durationMinutes = 10, valueMgdl = 135.0))
        sensor.schedulePerturbation(startMs + 25 * 60_000L, SensorEvent(SensorPerturbationKind.OUT_OF_RANGE, durationMinutes = 5, valueMgdl = 38.0, noiseLevel = 4.0))
        sensor.schedulePerturbation(startMs + 35 * 60_000L, SensorEvent(SensorPerturbationKind.FUTURE_DATED, durationMinutes = 5, timestampOffsetMinutes = 15))
        sensor.schedulePerturbation(startMs + 45 * 60_000L, SensorEvent(SensorPerturbationKind.OUT_OF_ORDER, durationMinutes = 10, timestampOffsetMinutes = 10))

        // t=0: baseline
        val s0 = sensor.sample(startMs, 110.0)
        assertFalse(s0.gapActive)
        assertEquals(110.0, s0.sensorMgdl)

        // t=5: GAP holds prior reading timestamp
        val sGap = sensor.sample(startMs + 5 * 60_000L, 115.0)
        assertTrue(sGap.gapActive)
        assertEquals(startMs, sGap.readingTimeMs)

        // t=10: STALE emits older timestamp, latest valid reading stays maxByOrNull(readingTimeMs)
        val sStale = sensor.sample(startMs + 10 * 60_000L, 120.0)
        assertEquals(startMs - 15 * 60_000L, sStale.readingTimeMs)
        assertEquals(startMs, sensor.buildGlucoseStatus(startMs + 10 * 60_000L).date)

        // t=15, t=20: FLAT pins reading and raises flatBGsDetected
        sensor.sample(startMs + 15 * 60_000L, 130.0)
        val sFlat2 = sensor.sample(startMs + 20 * 60_000L, 145.0)
        assertTrue(sFlat2.flatBGsDetected)
        assertEquals(135.0, sFlat2.sensorMgdl)

        // t=25: OUT_OF_RANGE(38.0), then t=30: recovery at 140.0 must skip <= 39.0 in delta math (no +102 fake delta!)
        val sOor = sensor.sample(startMs + 25 * 60_000L, 150.0)
        assertEquals(38.0, sOor.sensorMgdl)
        assertEquals(4.0, sOor.noise)
        sensor.sample(startMs + 30 * 60_000L, 140.0)
        val gsAfterOor = sensor.buildGlucoseStatus(startMs + 30 * 60_000L)
        assertEquals(140.0, gsAfterOor.glucose)
        // Compared against t=20 (135.0, 10m ago) and t=15 (135.0, 15m ago): delta is small (~2.0), never +102.
        assertTrue(abs(gsAfterOor.delta) < 10.0)

        // t=35: FUTURE_DATED surfaces future timestamp during window, then t=40 recovers cleanly without poisoning
        val sFuture = sensor.sample(startMs + 35 * 60_000L, 145.0)
        assertEquals(startMs + 50 * 60_000L, sFuture.readingTimeMs)
        assertEquals(startMs + 50 * 60_000L, sensor.buildGlucoseStatus(startMs + 35 * 60_000L).date)
        sensor.sample(startMs + 40 * 60_000L, 148.0)
        val gsAfterFuture = sensor.buildGlucoseStatus(startMs + 40 * 60_000L)
        assertEquals(startMs + 40 * 60_000L, gsAfterFuture.date)
        assertEquals(148.0, gsAfterFuture.glucose)

        // t=45, t=50: OUT_OF_ORDER delivers delayed older packet alongside live sample without dropping live glucose
        val sOoo1 = sensor.sample(startMs + 45 * 60_000L, 152.0)
        val sOoo2 = sensor.sample(startMs + 50 * 60_000L, 156.0)
        assertEquals(152.0, sOoo1.sensorMgdl)
        assertEquals(156.0, sOoo2.sensorMgdl)
        val gsOoo = sensor.buildGlucoseStatus(startMs + 50 * 60_000L)
        assertEquals(startMs + 50 * 60_000L, gsOoo.date)
        assertEquals(156.0, gsOoo.glucose)
        // Arrival log contains the delayed out-of-order reading arriving after the newer timestamp.
        val lastTwo = sensor.arrivedHistory().takeLast(2)
        assertTrue(lastTwo[1].readingTimeMs < lastTwo[0].readingTimeMs)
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
    fun buildGlucoseStatusMatchesAapsDeltaCalculatorWindows() {
        val sensor = SimSensor(noiseSeed = 7L, noiseStdMgdl = 0.0)
        // 9 readings at 5m intervals (0..40m): +2/5m until 35m, then +6 on the final 5m step.
        val series = listOf(100.0, 102.0, 104.0, 106.0, 108.0, 110.0, 112.0, 114.0, 120.0)
        var lastMs = startMs
        for ((idx, value) in series.withIndex()) {
            lastMs = startMs + idx * VirtualClock.MS_PER_FIVE_MINUTES
            sensor.sample(lastMs, value)
        }

        val gs = sensor.buildGlucoseStatus(lastMs)
        assertEquals(120.0, gs.glucose)
        assertEquals(lastMs, gs.date)
        // DeltaCalculator lastDeltas window [2.5..7.5]m includes ONLY 5m ago (+6.0).
        assertTrue(abs(gs.delta - 6.0) < 1e-6)
        // shortDeltas window [2.5..17.5]m includes 5m (+6.0), 10m (+4.0), 15m (+3.3333).
        assertTrue(abs(gs.shortAvgDelta - (6.0 + 4.0 + 10.0 / 3.0) / 3.0) < 1e-6)
        // longDeltas window [17.5..42.5]m includes 20m, 25m, 30m, 35m, 40m.
        val expectedLong = listOf(12.0 / 4.0, 14.0 / 5.0, 16.0 / 6.0, 18.0 / 7.0, 20.0 / 8.0).average()
        assertTrue(abs(gs.longAvgDelta - expectedLong) < 1e-6)
    }
}
