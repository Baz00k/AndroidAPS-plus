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

    fun sample(nowMs: Long, plasmaMgdl: Double): SensorSample {
        val noiseDraw = if (noiseStdMgdl > 0.0) nextGaussian() * noiseStdMgdl else 0.0
        val baseReading = (plasmaMgdl + noiseDraw).coerceIn(floorMgdl, ceilingMgdl)

        val active = scheduledPerturbations.lastOrNull { nowMs >= it.startTimeMs && nowMs < it.endTimeMs }

        if (active != null && active.event.kind == SensorPerturbationKind.GAP) {
            val latest = latestReading()
            return SensorSample(
                evaluationTimeMs = nowMs,
                readingTimeMs = latest?.readingTimeMs ?: nowMs,
                sensorMgdl = latest?.valueMgdl ?: baseReading,
                plasmaMgdl = plasmaMgdl,
                noise = latest?.noise ?: 0.0,
                flatBGsDetected = detectFlatBGs(scriptedFlat = false),
                gapActive = true,
                perturbationApplied = SensorPerturbationKind.GAP
            )
        }

        val reading: SensorReading
        var scriptedFlat = false
        var appliedKind: SensorPerturbationKind? = active?.event?.kind

        when (active?.event?.kind) {
            SensorPerturbationKind.STALE -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    20
                }
                reading = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs - offsetMin * VirtualClock.MS_PER_MINUTE,
                    valueMgdl = baseReading,
                    noise = active.event.noiseLevel
                )
            }
            SensorPerturbationKind.FLAT -> {
                val pinned = active.pinnedFlatValue
                    ?: (active.event.valueMgdl ?: latestReading()?.valueMgdl ?: baseReading).also {
                        active.pinnedFlatValue = it
                    }
                active.emittedCount += 1
                scriptedFlat = active.emittedCount >= 2 || active.event.durationMinutes <= 5
                reading = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = pinned,
                    noise = active.event.noiseLevel
                )
            }
            SensorPerturbationKind.OUT_OF_RANGE -> {
                val raw = active.event.valueMgdl ?: 38.0
                reading = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs,
                    valueMgdl = raw,
                    noise = active.event.noiseLevel
                )
            }
            SensorPerturbationKind.FUTURE_DATED -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    10
                }
                reading = SensorReading(
                    arrivalTimeMs = nowMs,
                    readingTimeMs = nowMs + offsetMin * VirtualClock.MS_PER_MINUTE,
                    valueMgdl = baseReading,
                    noise = active.event.noiseLevel
                )
            }
            SensorPerturbationKind.OUT_OF_ORDER -> {
                val offsetMin = if (active.event.timestampOffsetMinutes != 0) {
                    abs(active.event.timestampOffsetMinutes)
                } else {
                    10
                }
                if (delayedOutOfOrder == null) {
                    delayedOutOfOrder = SensorReading(
                        arrivalTimeMs = nowMs,
                        readingTimeMs = nowMs - offsetMin * VirtualClock.MS_PER_MINUTE,
                        valueMgdl = baseReading,
                        noise = active.event.noiseLevel
                    )
                    reading = SensorReading(
                        arrivalTimeMs = nowMs,
                        readingTimeMs = nowMs,
                        valueMgdl = baseReading,
                        noise = active.event.noiseLevel
                    )
                } else {
                    val held = delayedOutOfOrder!!
                    delayedOutOfOrder = null
                    reading = held.copy(arrivalTimeMs = nowMs)
                }
            }
            null, SensorPerturbationKind.GAP -> {
                val pending = delayedOutOfOrder
                if (pending != null) {
                    delayedOutOfOrder = null
                    appliedKind = SensorPerturbationKind.OUT_OF_ORDER
                    reading = pending.copy(arrivalTimeMs = nowMs)
                } else {
                    reading = SensorReading(
                        arrivalTimeMs = nowMs,
                        readingTimeMs = nowMs,
                        valueMgdl = baseReading,
                        noise = 0.0
                    )
                }
            }
        }

        arrivedReadings += reading
        val flat = detectFlatBGs(scriptedFlat = scriptedFlat)
        return SensorSample(
            evaluationTimeMs = nowMs,
            readingTimeMs = reading.readingTimeMs,
            sensorMgdl = reading.valueMgdl,
            plasmaMgdl = plasmaMgdl,
            noise = reading.noise,
            flatBGsDetected = flat,
            gapActive = false,
            perturbationApplied = appliedKind
        )
    }

    fun arrivedHistory(): List<SensorReading> = arrivedReadings.toList()

    fun buildGlucoseStatus(nowMs: Long): GlucoseStatusSMB {
        val latest = latestReading()
            ?: return GlucoseStatusSMB(
                glucose = 0.0,
                noise = 0.0,
                delta = 0.0,
                shortAvgDelta = 0.0,
                longAvgDelta = 0.0,
                date = 0L
            )
        val byTime = arrivedReadings.sortedBy { it.readingTimeMs }
        val delta = averageDeltaPer5Min(byTime, latest, minAgeMin = 2.5, maxAgeMin = 10.0)
        val shortAvg = averageDeltaPer5Min(byTime, latest, minAgeMin = 2.5, maxAgeMin = 17.5)
        val longAvg = averageDeltaPer5Min(byTime, latest, minAgeMin = 17.5, maxAgeMin = 47.5, fallback = shortAvg)

        return GlucoseStatusSMB(
            glucose = latest.valueMgdl,
            noise = latest.noise,
            delta = delta,
            shortAvgDelta = shortAvg,
            longAvgDelta = longAvg,
            date = latest.readingTimeMs
        )
    }

    private fun latestReading(): SensorReading? = arrivedReadings.lastOrNull()

    private fun averageDeltaPer5Min(
        sorted: List<SensorReading>,
        latest: SensorReading,
        minAgeMin: Double,
        maxAgeMin: Double,
        fallback: Double = 0.0
    ): Double {
        val deltas = mutableListOf<Double>()
        for (r in sorted) {
            if (r === latest) continue
            val ageMin = (latest.readingTimeMs - r.readingTimeMs) / 60_000.0
            if (ageMin >= minAgeMin && ageMin <= maxAgeMin) {
                deltas += (latest.valueMgdl - r.valueMgdl) / (ageMin / 5.0)
            }
        }
        return if (deltas.isEmpty()) fallback else deltas.average()
    }

    private fun detectFlatBGs(scriptedFlat: Boolean): Boolean {
        if (scriptedFlat) return true
        if (arrivedReadings.size < 9) return false
        val window = arrivedReadings.takeLast(9)
        val minV = window.minOf { it.valueMgdl }
        val maxV = window.maxOf { it.valueMgdl }
        return (maxV - minV) < 1.0
    }

    private fun nextGaussian(): Double {
        val u1 = max(1e-12, rng.nextDouble())
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
}
