package app.aaps.plus.closedloop.sim.sensor

import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

data class SensorReading(
    val arrivalTimeMs: Long,
    val readingTimeMs: Long,
    val valueMgdl: Double,
    val noise: Double = 0.0
)

data class SensorSample(
    val evaluationTimeMs: Long,
    val readingTimeMs: Long,
    val sensorMgdl: Double,
    val plasmaMgdl: Double,
    val noise: Double,
    val flatBGsDetected: Boolean,
    val gapActive: Boolean,
    val perturbationApplied: SensorPerturbationKind? = null
)

class SimSensor(
    noiseSeed: Long,
    private val noiseStdMgdl: Double = 0.0,
    private val floorMgdl: Double = 39.0,
    private val ceilingMgdl: Double = 600.0
) {

    private val rng = Random(noiseSeed)
    private val arrivedReadings = mutableListOf<SensorReading>()
    private val scheduledPerturbations = mutableListOf<ActivePerturbation>()
    private var delayedOutOfOrder: SensorReading? = null
    private var currentFutureReading: SensorReading? = null

    private data class ActivePerturbation(
        val startTimeMs: Long,
        val endTimeMs: Long,
        val event: SensorEvent,
        var pinnedFlatValue: Double? = null,
        var emittedCount: Int = 0
    )

    fun schedulePerturbation(startTimeMs: Long, event: SensorEvent) {
        val durationMs = max(5, event.durationMinutes) * VirtualClock.MS_PER_MINUTE
        scheduledPerturbations += ActivePerturbation(
            startTimeMs = startTimeMs,
            endTimeMs = startTimeMs + durationMs,
            event = event
        )
    }

    fun sample(nowMs: Long, trueGlucoseMgdl: Double): SensorSample {
        currentFutureReading = null
        val noiseDraw = if (noiseStdMgdl > 0.0) nextGaussian() * noiseStdMgdl else 0.0
        val baseReading = (trueGlucoseMgdl + noiseDraw).coerceIn(floorMgdl, ceilingMgdl)

        val active = scheduledPerturbations.lastOrNull { nowMs >= it.startTimeMs && nowMs < it.endTimeMs }

        if (active != null && active.event.kind == SensorPerturbationKind.GAP) {
            val latest = latestValidReading(nowMs)
            return SensorSample(
                evaluationTimeMs = nowMs,
                readingTimeMs = latest?.readingTimeMs ?: 0L,
                sensorMgdl = latest?.valueMgdl ?: Double.NaN,
                plasmaMgdl = trueGlucoseMgdl,
                noise = latest?.noise ?: 0.0,
                flatBGsDetected = detectFlatBGs(nowMs, scriptedFlat = false),
                gapActive = true,
                perturbationApplied = SensorPerturbationKind.GAP
            )
        }

        // Flush any held out-of-order packet alongside the live sample without dropping live glucose.
        var appliedKind: SensorPerturbationKind? = active?.event?.kind
        val pendingOoo = delayedOutOfOrder
        if (pendingOoo != null && active?.event?.kind != SensorPerturbationKind.OUT_OF_ORDER) {
            delayedOutOfOrder = null
            arrivedReadings += pendingOoo.copy(arrivalTimeMs = nowMs)
            if (appliedKind == null) appliedKind = SensorPerturbationKind.OUT_OF_ORDER
        }

        var scriptedFlat = false
        val emitted: SensorReading

        when (active?.event?.kind) {
            SensorPerturbationKind.STALE -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    20
                }
                emitted = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs - offsetMin * VirtualClock.MS_PER_MINUTE,
                    valueMgdl = baseReading,
                    noise = active.event.noiseLevel
                )
                arrivedReadings += emitted
            }
            SensorPerturbationKind.FLAT -> {
                val pinned = active.pinnedFlatValue
                    ?: (active.event.valueMgdl ?: latestValidReading(nowMs)?.valueMgdl ?: baseReading).also {
                        active.pinnedFlatValue = it
                    }
                active.emittedCount += 1
                scriptedFlat = active.emittedCount >= 2 || active.event.durationMinutes <= 5
                emitted = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = pinned,
                    noise = active.event.noiseLevel
                )
                arrivedReadings += emitted
            }
            SensorPerturbationKind.OUT_OF_RANGE -> {
                val raw = active.event.valueMgdl ?: 38.0
                emitted = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = raw,
                    noise = active.event.noiseLevel
                )
                arrivedReadings += emitted
            }
            SensorPerturbationKind.FUTURE_DATED -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    10
                }
                // Surface the future-dated reading for this cycle without poisoning valid history permanently.
                emitted = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs + offsetMin * VirtualClock.MS_PER_MINUTE,
                    valueMgdl = baseReading,
                    noise = active.event.noiseLevel
                )
                currentFutureReading = emitted
            }
            SensorPerturbationKind.OUT_OF_ORDER -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    10
                }
                val live = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = baseReading,
                    noise = active.event.noiseLevel
                )
                if (delayedOutOfOrder == null) {
                    delayedOutOfOrder = SensorReading(
                        arrivalTimeMs = nowMs,
                        readingTimeMs = nowMs - offsetMin * VirtualClock.MS_PER_MINUTE,
                        valueMgdl = baseReading,
                        noise = active.event.noiseLevel
                    )
                    arrivedReadings += live
                    emitted = live
                } else {
                    val held = delayedOutOfOrder!!
                    delayedOutOfOrder = null
                    arrivedReadings += live
                    arrivedReadings += held.copy(arrivalTimeMs = nowMs)
                    emitted = live
                }
            }
            null, SensorPerturbationKind.GAP -> {
                emitted = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = baseReading,
                    noise = 0.0
                )
                arrivedReadings += emitted
            }
        }

        val flat = detectFlatBGs(nowMs, scriptedFlat = scriptedFlat)
        return SensorSample(
            evaluationTimeMs = nowMs,
            readingTimeMs = emitted.readingTimeMs,
            sensorMgdl = emitted.valueMgdl,
            plasmaMgdl = trueGlucoseMgdl,
            noise = emitted.noise,
            flatBGsDetected = flat,
            gapActive = false,
            perturbationApplied = appliedKind
        )
    }

    fun arrivedHistory(): List<SensorReading> = arrivedReadings.toList()

    fun buildGlucoseStatus(nowMs: Long): GlucoseStatusSMB {
        val future = currentFutureReading
        if (future != null) {
            return GlucoseStatusSMB(
                glucose = future.valueMgdl,
                noise = future.noise,
                delta = 0.0,
                shortAvgDelta = 0.0,
                longAvgDelta = 0.0,
                date = future.readingTimeMs
            )
        }

        var latest: SensorReading? = null
        for (i in arrivedReadings.lastIndex downTo 0) {
            val r = arrivedReadings[i]
            if (r.readingTimeMs <= nowMs && (latest == null || r.readingTimeMs > latest.readingTimeMs)) {
                latest = r
            }
        }
        if (latest == null) {
            return GlucoseStatusSMB(
                glucose = 0.0,
                noise = 0.0,
                delta = 0.0,
                shortAvgDelta = 0.0,
                longAvgDelta = 0.0,
                date = 0L
            )
        }

        // Matches plugins/aps/.../DeltaCalculator.kt windows, fallbacks, and minBgValue > 39.0 filter.
        val windowStartMs = latest.readingTimeMs - (MAX_LONG_DELTA_MIN * 60_000.0).toLong() - 60_000L
        val recentDesc = mutableListOf<SensorReading>()
        for (i in arrivedReadings.lastIndex downTo 0) {
            val r = arrivedReadings[i]
            if (r !== latest && r.readingTimeMs < latest.readingTimeMs && r.readingTimeMs >= windowStartMs) {
                recentDesc += r
            }
        }
        recentDesc.sortByDescending { it.readingTimeMs }

        val lastDeltas = mutableListOf<Double>()
        val shortDeltas = mutableListOf<Double>()
        val longDeltas = mutableListOf<Double>()

        for (r in recentDesc) {
            if (r.valueMgdl <= MIN_DELTA_BG_MGDL) continue
            val minutesAgo = (latest.readingTimeMs - r.readingTimeMs) / 60_000.0
            if (minutesAgo > MAX_LONG_DELTA_MIN) break
            val avgDel = (latest.valueMgdl - r.valueMgdl) / minutesAgo * 5.0
            if (minutesAgo in MIN_LAST_DELTA_MIN..MAX_LAST_DELTA_MIN) lastDeltas += avgDel
            if (minutesAgo in MIN_SHORT_DELTA_MIN..MAX_SHORT_DELTA_MIN) shortDeltas += avgDel
            if (minutesAgo in MIN_LONG_DELTA_MIN..MAX_LONG_DELTA_MIN) longDeltas += avgDel
        }

        val shortAvg = if (shortDeltas.isEmpty()) 0.0 else shortDeltas.average()
        val delta = if (lastDeltas.isEmpty()) shortAvg else lastDeltas.average()
        val longAvg = if (longDeltas.isEmpty()) 0.0 else longDeltas.average()

        return GlucoseStatusSMB(
            glucose = latest.valueMgdl,
            noise = latest.noise,
            delta = delta,
            shortAvgDelta = shortAvg,
            longAvgDelta = longAvg,
            date = latest.readingTimeMs
        )
    }

    private fun latestValidReading(nowMs: Long): SensorReading? =
        arrivedReadings.filter { it.readingTimeMs <= nowMs }.maxByOrNull { it.readingTimeMs }

    private fun detectFlatBGs(nowMs: Long, scriptedFlat: Boolean): Boolean {
        if (scriptedFlat) return true
        val windowStart = nowMs - 47_500L * 60
        val window = arrivedReadings
            .filter { it.readingTimeMs in windowStart..nowMs }
            .sortedBy { it.readingTimeMs }
        if (window.size < 9) return false
        val recent = window.takeLast(9)
        for (i in 1 until recent.size) {
            if (recent[i].readingTimeMs - recent[i - 1].readingTimeMs > 10 * VirtualClock.MS_PER_MINUTE) {
                return false
            }
        }
        val minV = recent.minOf { it.valueMgdl }
        val maxV = recent.maxOf { it.valueMgdl }
        return (maxV - minV) < 1.0
    }

    private fun nextGaussian(): Double {
        val u1 = max(1e-12, rng.nextDouble())
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    companion object {

        private const val MIN_DELTA_BG_MGDL = 39.0
        private const val MIN_LAST_DELTA_MIN = 2.5
        private const val MAX_LAST_DELTA_MIN = 7.5
        private const val MIN_SHORT_DELTA_MIN = 2.5
        private const val MAX_SHORT_DELTA_MIN = 17.5
        private const val MIN_LONG_DELTA_MIN = 17.5
        private const val MAX_LONG_DELTA_MIN = 42.5
    }
}
