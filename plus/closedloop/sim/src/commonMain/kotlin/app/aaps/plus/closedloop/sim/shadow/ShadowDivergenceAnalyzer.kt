package app.aaps.plus.closedloop.sim.shadow

import kotlin.math.abs

/**
 * Compares the live and the shadow decisions of a log, one record at a time and in constant memory. Records come in
 * chronological order, each timestamp once.
 *
 * A decision that leaves the running basal alone is compared by the basal that then runs, for both sides the last live
 * temporary basal in the log. That it was enacted as commanded is an assumption: the log does not say.
 */
class ShadowDivergenceAnalyzer(private val topN: Int = DEFAULT_TOP) {

    private class RunningTemp(val rateUph: Double, val endMs: Long)

    /** [units] is what it delivers within [HORIZON_MINUTES]. */
    private class Basal(val rateUph: Double, val units: Double)

    private var total = 0L
    private var valid = 0L
    private var timeouts = 0L
    private var errors = 0L
    private var otherInvalid = 0L
    private var compared = 0L
    private var firstMs: Long? = null
    private var lastMs: Long? = null
    private var liveTemp: RunningTemp? = null

    private val solver = PercentileSketch()
    private val wallClock = PercentileSketch()

    private val absRateDeltas = PercentileSketch()
    private var absRateDeltaSum = 0.0
    private var rateDeltaSum = 0.0
    private var unknownBasal = 0L
    private var reconstructedBasal = 0L
    private var ratesAgreeing = 0L

    private var smbBothZero = 0L
    private var smbBothPositive = 0L
    private var smbShadowOnly = 0L
    private var smbLiveOnly = 0L
    private var smbDeltaSum = 0.0

    private var suspendCompared = 0L
    private var bothSuspended = 0L
    private var shadowSuspended = 0L
    private var liveSuspended = 0L
    private var shadowSuspendedLiveAbove = 0L
    private var liveSuspendedShadowAbove = 0L

    private val setFailureStates = Tally()
    private val violations = Tally()
    private val largest = mutableListOf<DosingDivergence>()

    init {
        require(topN > 0) { "topN is $topN, not positive" }
    }

    fun add(record: ShadowCycleRecord) {
        require(lastMs.let { it == null || record.timestampMs > it }) { "The records are not in chronological order" }
        if (firstMs == null) firstMs = record.timestampMs
        lastMs = record.timestampMs
        total++
        countHealth(record.shadow)
        if (record.live.usable && record.shadow.usable) {
            compared++
            compare(record)
        }
        with(record.live) {
            if (usable && rateUph != null && durationMinutes != null) liveTemp = RunningTemp(rateUph, record.timestampMs + durationMinutes * MS_PER_MINUTE)
        }
    }

    private fun countHealth(shadow: ShadowDecisionSnapshot) {
        if (shadow.usable) valid++
        if (shadow.timedOut) timeouts++
        if (shadow.error != null) errors++
        if (!shadow.valid && !shadow.timedOut && shadow.error == null) otherInvalid++
        shadow.solverLatencyMs?.let(solver::add)
        shadow.wallClockMs?.let(wallClock::add)
        shadow.setFailureState?.let(setFailureStates::add)
        shadow.supervisorViolations.distinct().forEach(violations::add)
    }

    private fun compare(record: ShadowCycleRecord) {
        val liveSmb = record.live.bolusUnits ?: 0.0
        val shadowSmb = record.shadow.bolusUnits ?: 0.0
        when {
            liveSmb > 0.0 && shadowSmb > 0.0 -> smbBothPositive++
            shadowSmb > 0.0 -> smbShadowOnly++
            liveSmb > 0.0 -> smbLiveOnly++
            else -> smbBothZero++
        }
        smbDeltaSum += shadowSmb - liveSmb

        val live = basal(record.live, record)
        val shadow = basal(record.shadow, record)
        if (live == null || shadow == null) {
            unknownBasal++
            return
        }
        if (record.live.rateUph == null || record.shadow.rateUph == null) reconstructedBasal++
        val rateDelta = shadow.rateUph - live.rateUph
        absRateDeltas.add(abs(rateDelta))
        absRateDeltaSum += abs(rateDelta)
        rateDeltaSum += rateDelta
        if (abs(rateDelta) <= RATE_TOLERANCE_UPH + EPSILON) ratesAgreeing++

        record.scheduledBasalUph?.let { compareSuspends(it, live, liveSmb, shadow, shadowSmb) }
        rank(DosingDivergence(record, live.rateUph, shadow.rateUph, shadow.units + shadowSmb - live.units - liveSmb))
    }

    /** Null when it depends on a scheduled basal that the record does not hold. */
    private fun basal(decision: ShadowDecisionSnapshot, record: ShadowCycleRecord): Basal? {
        val scheduled = record.scheduledBasalUph
        val running = liveTemp?.takeIf { it.endMs > record.timestampMs }
        val rate: Double?
        val minutes: Double
        if (decision.rateUph != null && decision.durationMinutes != null) {
            rate = decision.rateUph
            minutes = decision.durationMinutes.toDouble()
        } else {
            rate = running?.rateUph
            minutes = if (running == null) 0.0 else (running.endMs - record.timestampMs) / MS_PER_MINUTE.toDouble()
        }
        if (rate != null && minutes >= HORIZON_MINUTES) return Basal(rate, rate * HORIZON_MINUTES / 60.0)
        if (scheduled == null) return null
        if (rate == null || minutes <= 0.0) return Basal(scheduled, scheduled * HORIZON_MINUTES / 60.0)
        return Basal(rate, (rate * minutes + scheduled * (HORIZON_MINUTES - minutes)) / 60.0)
    }

    private fun compareSuspends(scheduled: Double, live: Basal, liveSmb: Double, shadow: Basal, shadowSmb: Double) {
        fun suspended(basal: Basal, smb: Double) = basal.rateUph <= EPSILON && scheduled > EPSILON && smb <= 0.0
        fun above(basal: Basal, smb: Double) = smb > 0.0 || basal.rateUph > scheduled + EPSILON
        suspendCompared++
        val liveOff = suspended(live, liveSmb)
        val shadowOff = suspended(shadow, shadowSmb)
        if (liveOff) liveSuspended++
        if (shadowOff) shadowSuspended++
        if (liveOff && shadowOff) bothSuspended++
        if (shadowOff && above(live, liveSmb)) shadowSuspendedLiveAbove++
        if (liveOff && above(shadow, shadowSmb)) liveSuspendedShadowAbove++
    }

    /** Of two equally large ones the earlier ranks first. */
    private fun rank(divergence: DosingDivergence) {
        val size = abs(divergence.netUnits)
        if (size <= EPSILON || largest.size == topN && size <= abs(largest.last().netUnits) + EPSILON) return
        val place = largest.indexOfFirst { abs(it.netUnits) + EPSILON < size }
        largest.add(if (place < 0) largest.size else place, divergence)
        if (largest.size > topN) largest.removeAt(largest.lastIndex)
    }

    fun report(ingest: ShadowIngest = ShadowIngest()): ShadowDivergenceReport {
        val rates = absRateDeltas.count
        return ShadowDivergenceReport(
            ingest = ingest,
            totalCycles = total,
            validShadowCycles = valid,
            timeouts = timeouts,
            errors = errors,
            otherInvalidCycles = otherInvalid,
            comparedCycles = compared,
            firstTimestampMs = firstMs,
            lastTimestampMs = lastMs,
            solverLatency = latency(solver),
            wallClock = latency(wallClock),
            basal = BasalComparison(
                rates, unknownBasal, reconstructedBasal, ratesAgreeing, mean(absRateDeltaSum, rates), absRateDeltas.percentile(95), mean(rateDeltaSum, rates)
            ),
            smb = SmbComparison(smbBothZero, smbBothPositive, smbShadowOnly, smbLiveOnly, mean(smbDeltaSum, compared), smbDeltaSum),
            suspends = SuspendComparison(suspendCompared, bothSuspended, shadowSuspended, liveSuspended, shadowSuspendedLiveAbove, liveSuspendedShadowAbove),
            setFailureStates = setFailureStates.counts(),
            supervisorViolations = violations.counts(),
            largestDivergences = largest.toList()
        )
    }

    private fun mean(sum: Double, count: Long): Double? = if (count == 0L) null else sum / count
    private fun latency(sketch: PercentileSketch) = with(sketch) { LatencySummary(count, percentile(50), percentile(95), max) }

    /** Names come from the log, so their number is bounded here. */
    private class Tally {

        private val counts = linkedMapOf<String, Long>()

        fun add(name: String) {
            val key = if (name in counts || counts.size < MAX_NAMES) name else OTHER
            counts[key] = (counts[key] ?: 0L) + 1L
        }

        fun counts(): Map<String, Long> = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).associate { it.key to it.value }
    }

    companion object {

        const val DEFAULT_TOP = 20
        const val RATE_TOLERANCE_UPH = 0.10
        const val HORIZON_MINUTES = 30
        private const val EPSILON = 1e-9
        private const val MS_PER_MINUTE = 60_000L
        private const val MAX_NAMES = 100
        private const val OTHER = "(other)"
    }
}
