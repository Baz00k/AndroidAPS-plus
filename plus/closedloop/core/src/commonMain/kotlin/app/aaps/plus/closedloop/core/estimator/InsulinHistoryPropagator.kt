package app.aaps.plus.closedloop.core.estimator

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import kotlin.math.max
import kotlin.math.min

data class InsulinSubsystemState(
    val s1: Double,
    val s2: Double,
    val i: Double,
    val x1: Double,
    val x2: Double,
    val x3: Double
)

data class InsulinPropagationResult(
    val insulinState: InsulinSubsystemState,
    val historyCoverageMinutes: Double,
    val rebuiltFromWindow: Boolean
)

class InsulinHistoryPropagator(private val lookbackMinutes: Int = 600) {

    private var initialized = false
    private var lastTimeMs = 0L
    private var state = ZERO_STATE
    private var paramsFingerprint = ParamsFingerprint.EMPTY
    private var historyFingerprint = HistoryFingerprint.EMPTY

    fun reset() {
        initialized = false
        lastTimeMs = 0L
        state = ZERO_STATE
        paramsFingerprint = ParamsFingerprint.EMPTY
        historyFingerprint = HistoryFingerprint.EMPTY
    }

    fun propagateTo(
        nowMs: Long,
        history: DeliveredInsulinHistory,
        params: HovorkaParameters
    ): InsulinPropagationResult {
        val newParamsFingerprint = ParamsFingerprint.of(params)
        val rebuild = !initialized ||
            nowMs < lastTimeMs ||
            newParamsFingerprint != paramsFingerprint ||
            currentFingerprint(history, lastTimeMs) != historyFingerprint

        if (rebuild) {
            rebuildFromWindow(nowMs, history, params)
            initialized = true
        } else {
            state = advance(state, lastTimeMs, nowMs, history, params)
            lastTimeMs = nowMs
        }
        paramsFingerprint = newParamsFingerprint
        historyFingerprint = currentFingerprint(history, lastTimeMs)

        val coverage = history.historyStartMs?.let { max(0.0, (nowMs - it) / 60_000.0) }
            ?: lookbackMinutes.toDouble()
        return InsulinPropagationResult(
            insulinState = state,
            historyCoverageMinutes = coverage,
            rebuiltFromWindow = rebuild
        )
    }

    internal fun effectiveBasalMuPerMin(timeMs: Long, history: DeliveredInsulinHistory): Double =
        HovorkaUnits.uPerHourToMuPerMin(effectiveBasalRateUph(timeMs, history))

    internal fun effectiveBasalRateUph(timeMs: Long, history: DeliveredInsulinHistory): Double {
        var best: DeliveredBasalSegment? = null
        for (segment in history.basalSegments) {
            if (!segment.rateUph.isFinite() || segment.rateUph < 0.0) continue
            if (segment.endMs <= segment.startMs) continue
            if (segment.startMs <= timeMs && segment.endMs > timeMs) {
                if (best == null || segment.startMs >= best.startMs) best = segment
            }
        }
        if (best != null) return best.rateUph
        val scheduled = history.scheduledBasalLookup(timeMs)
        return if (scheduled.isFinite() && scheduled >= 0.0) scheduled else 0.0
    }

    private fun rebuildFromWindow(
        nowMs: Long,
        history: DeliveredInsulinHistory,
        params: HovorkaParameters
    ) {
        val windowStartMs = nowMs - lookbackMinutes * 60_000L
        val startBasalUph = validScheduledBasal(history.scheduledBasalLookup(windowStartMs))
        var s = steadyState(startBasalUph, params)
        var muAtStart = 0.0
        val boluses = validBoluses(history, windowStartMs, nowMs)
        for (bolus in boluses) {
            if (bolus.timeMs == windowStartMs) {
                muAtStart += HovorkaUnits.bolusUnitsToMu(bolus.units)
            }
        }
        if (muAtStart > 0.0) s = s.copy(s1 = s.s1 + muAtStart)
        state = advance(s, windowStartMs, nowMs, history, params)
        lastTimeMs = nowMs
    }

    private fun advance(
        initial: InsulinSubsystemState,
        fromMs: Long,
        toMs: Long,
        history: DeliveredInsulinHistory,
        params: HovorkaParameters
    ): InsulinSubsystemState {
        if (toMs <= fromMs) return initial
        var s = initial
        var cursor = fromMs
        val boluses = validBoluses(history, fromMs, toMs).filter { it.timeMs > fromMs }
        var idx = 0
        while (idx < boluses.size) {
            val eventTimeMs = boluses[idx].timeMs
            if (eventTimeMs > cursor) {
                s = integrate(s, cursor, eventTimeMs, history, params)
                cursor = eventTimeMs
            }
            var mu = 0.0
            while (idx < boluses.size && boluses[idx].timeMs == eventTimeMs) {
                mu += HovorkaUnits.bolusUnitsToMu(boluses[idx].units)
                idx++
            }
            if (mu > 0.0) s = s.copy(s1 = s.s1 + mu)
        }
        if (cursor < toMs) s = integrate(s, cursor, toMs, history, params)
        return s
    }

    private fun integrate(
        initial: InsulinSubsystemState,
        fromMs: Long,
        toMs: Long,
        history: DeliveredInsulinHistory,
        params: HovorkaParameters
    ): InsulinSubsystemState {
        var s = initial
        var cursor = fromMs
        while (cursor < toMs) {
            val minuteEndMs = (floorMinute(cursor) + 1L) * 60_000L
            var stepEndMs = min(toMs, minuteEndMs)
            for (segment in history.basalSegments) {
                if (!segment.rateUph.isFinite() || segment.rateUph < 0.0) continue
                if (segment.endMs <= segment.startMs) continue
                if (segment.startMs in (cursor + 1L) until stepEndMs) stepEndMs = segment.startMs
                if (segment.endMs in (cursor + 1L) until stepEndMs) stepEndMs = segment.endMs
            }
            val dtMinutes = (stepEndMs - cursor) / 60_000.0
            val uMuPerMin = effectiveBasalMuPerMin(cursor, history)
            s = rk4Step(s, params, dtMinutes, uMuPerMin)
            cursor = stepEndMs
        }
        return s
    }

    private fun validBoluses(
        history: DeliveredInsulinHistory,
        fromInclusiveMs: Long,
        toInclusiveMs: Long
    ): List<DeliveredBolus> = history.boluses
        .filter {
            it.units.isFinite() && it.units > 0.0 &&
                it.timeMs >= fromInclusiveMs && it.timeMs <= toInclusiveMs
        }
        .sortedBy { it.timeMs }

    private fun validScheduledBasal(rateUph: Double): Double =
        if (rateUph.isFinite() && rateUph >= 0.0) rateUph else 0.0

    private fun steadyState(basalUph: Double, params: HovorkaParameters): InsulinSubsystemState {
        val uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph)
        val s = uMuPerMin * params.tMaxIMin
        val i = uMuPerMin / (params.kEPerMin * params.vIL)
        return InsulinSubsystemState(
            s1 = s,
            s2 = s,
            i = i,
            x1 = params.sItPerMinPerMuL * i,
            x2 = params.sIdPerMinPerMuL * i,
            x3 = params.sIePerMuL * i
        )
    }

    private fun currentFingerprint(history: DeliveredInsulinHistory, cutoffMs: Long): HistoryFingerprint {
        val windowStartMs = cutoffMs - lookbackMinutes * 60_000L
        val boluses = history.boluses
            .filter { it.units.isFinite() && it.units > 0.0 && it.timeMs in windowStartMs..cutoffMs }
            .sortedWith(compareBy<DeliveredBolus> { it.timeMs }.thenBy { it.units })
        var bolusHash = FNV_OFFSET_BASIS
        var bolusUnitsSum = 0.0
        for (bolus in boluses) {
            bolusUnitsSum += bolus.units
            bolusHash = mixHash(bolusHash, bolus.timeMs)
            bolusHash = mixHash(bolusHash, bolus.units.toBits())
        }

        val clippedSegments = history.basalSegments
            .mapNotNull { segment ->
                if (!segment.rateUph.isFinite() || segment.rateUph < 0.0) return@mapNotNull null
                if (segment.endMs <= segment.startMs) return@mapNotNull null
                if (segment.startMs >= cutoffMs || segment.endMs <= windowStartMs) return@mapNotNull null
                val startMs = max(segment.startMs, windowStartMs)
                val endMs = min(segment.endMs, cutoffMs)
                if (endMs <= startMs) null else DeliveredBasalSegment(startMs, endMs, segment.rateUph)
            }
            .sortedWith(
                compareBy<DeliveredBasalSegment> { it.startMs }
                    .thenBy { it.endMs }
                    .thenBy { it.rateUph }
            )
        var segmentHash = FNV_OFFSET_BASIS
        var segmentDurationSum = 0L
        var segmentRateDurationSum = 0.0
        for (segment in clippedSegments) {
            val durMs = segment.endMs - segment.startMs
            segmentDurationSum += durMs
            segmentRateDurationSum += segment.rateUph * (durMs / 60_000.0)
            segmentHash = mixHash(segmentHash, segment.startMs)
            segmentHash = mixHash(segmentHash, segment.endMs)
            segmentHash = mixHash(segmentHash, segment.rateUph.toBits())
        }
        return HistoryFingerprint(
            bolusCount = boluses.size.toLong(),
            bolusUnitsSum = bolusUnitsSum,
            bolusHash = bolusHash,
            basalSegmentCount = clippedSegments.size.toLong(),
            basalDurationSumMs = segmentDurationSum,
            basalRateDurationSum = segmentRateDurationSum,
            basalHash = segmentHash
        )
    }

    private fun rk4Step(
        initial: InsulinSubsystemState,
        params: HovorkaParameters,
        dtMinutes: Double,
        uMuPerMin: Double
    ): InsulinSubsystemState {
        if (dtMinutes <= 0.0) return initial
        val subSteps = 2
        val h = dtMinutes / subSteps
        var s = initial
        repeat(subSteps) {
            val k1 = derivativeInto(s, params, uMuPerMin, DoubleArray(6))
            val s2 = addScaled(s, k1, h * 0.5)
            val k2 = derivativeInto(s2, params, uMuPerMin, DoubleArray(6))
            val s3 = addScaled(s, k2, h * 0.5)
            val k3 = derivativeInto(s3, params, uMuPerMin, DoubleArray(6))
            val s4 = addScaled(s, k3, h)
            val k4 = derivativeInto(s4, params, uMuPerMin, DoubleArray(6))
            val next = DoubleArray(6)
            for (idx in 0 until 6) {
                next[idx] = stateComponent(s, idx) +
                    h / 6.0 * (k1[idx] + 2.0 * k2[idx] + 2.0 * k3[idx] + k4[idx])
            }
            s = stateFrom(next)
        }
        return s
    }

    private fun derivativeInto(
        s: InsulinSubsystemState,
        params: HovorkaParameters,
        uMuPerMin: Double,
        dst: DoubleArray
    ): DoubleArray {
        val invTMax = 1.0 / params.tMaxIMin
        dst[0] = uMuPerMin - s.s1 * invTMax
        dst[1] = (s.s1 - s.s2) * invTMax
        dst[2] = s.s2 * invTMax / params.vIL - params.kEPerMin * s.i
        dst[3] = -params.kA1PerMin * s.x1 + params.kB1 * s.i
        dst[4] = -params.kA2PerMin * s.x2 + params.kB2 * s.i
        dst[5] = -params.kA3PerMin * s.x3 + params.kB3 * s.i
        return dst
    }

    private fun addScaled(s: InsulinSubsystemState, derivative: DoubleArray, scale: Double): InsulinSubsystemState =
        InsulinSubsystemState(
            s1 = s.s1 + scale * derivative[0],
            s2 = s.s2 + scale * derivative[1],
            i = s.i + scale * derivative[2],
            x1 = s.x1 + scale * derivative[3],
            x2 = s.x2 + scale * derivative[4],
            x3 = s.x3 + scale * derivative[5]
        )

    private fun stateComponent(s: InsulinSubsystemState, idx: Int): Double = when (idx) {
        0 -> s.s1
        1 -> s.s2
        2 -> s.i
        3 -> s.x1
        4 -> s.x2
        else -> s.x3
    }

    private fun stateFrom(values: DoubleArray): InsulinSubsystemState = InsulinSubsystemState(
        s1 = values[0],
        s2 = values[1],
        i = values[2],
        x1 = values[3],
        x2 = values[4],
        x3 = values[5]
    )

    private data class ParamsFingerprint(
        val tMaxIMin: Double,
        val kEPerMin: Double,
        val vIPerKgL: Double,
        val bwKg: Double,
        val kA1PerMin: Double,
        val kA2PerMin: Double,
        val kA3PerMin: Double,
        val sItPerMinPerMuL: Double,
        val sIdPerMinPerMuL: Double,
        val sIePerMuL: Double
    ) {
        companion object {
            val EMPTY = ParamsFingerprint(
                Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN
            )

            fun of(p: HovorkaParameters): ParamsFingerprint = ParamsFingerprint(
                tMaxIMin = p.tMaxIMin,
                kEPerMin = p.kEPerMin,
                vIPerKgL = p.vIPerKgL,
                bwKg = p.bwKg,
                kA1PerMin = p.kA1PerMin,
                kA2PerMin = p.kA2PerMin,
                kA3PerMin = p.kA3PerMin,
                sItPerMinPerMuL = p.sItPerMinPerMuL,
                sIdPerMinPerMuL = p.sIdPerMinPerMuL,
                sIePerMuL = p.sIePerMuL
            )
        }
    }

    private data class HistoryFingerprint(
        val bolusCount: Long,
        val bolusUnitsSum: Double,
        val bolusHash: Long,
        val basalSegmentCount: Long,
        val basalDurationSumMs: Long,
        val basalRateDurationSum: Double,
        val basalHash: Long
    ) {
        companion object {
            val EMPTY = HistoryFingerprint(0L, 0.0, 0L, 0L, 0L, 0.0, 0L)
        }
    }

    private companion object {
        val ZERO_STATE = InsulinSubsystemState(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        const val FNV_OFFSET_BASIS = -3750763034362895579L
        const val FNV_PRIME = 1099511628211L

        fun mixHash(hash: Long, value: Long): Long = (hash xor value) * FNV_PRIME

        fun floorMinute(timeMs: Long): Long {
            val quotient = timeMs / 60_000L
            return if (timeMs < 0L && timeMs % 60_000L != 0L) quotient - 1L else quotient
        }
    }
}
