package app.aaps.plus.closedloop.sim.shadow

/** What became of the lines that are not in the analysis. */
data class ShadowIngest(
    val files: Int = 0,
    val malformedLines: Long = 0,
    /** The first few, as `file:line: reason`. */
    val malformedExamples: List<String> = emptyList(),
    val duplicates: Long = 0,
    /** Those of [duplicates] whose content differs from the record that was kept. */
    val conflictingDuplicates: Long = 0,
    /** Records too far out of order to be put back in place, which were left out. */
    val lateRecords: Long = 0,
    /** Files that could not be read to their end, as `file: reason`. */
    val damagedFiles: List<String> = emptyList()
)

data class LatencySummary(val samples: Long, val p50Ms: Double?, val p95Ms: Double?, val maxMs: Double?)

/** Deltas are shadow minus live. */
data class BasalComparison(
    val cycles: Long,
    /** Cycles left out because the basal in force is unknown without a scheduled basal. */
    val unknownCycles: Long,
    /** Of [cycles], those where at least one side left the running basal alone, so that its rate was reconstructed. */
    val reconstructedCycles: Long,
    val agreeing: Long,
    val meanAbsDeltaUph: Double?,
    val p95AbsDeltaUph: Double?,
    val meanDeltaUph: Double?
)

/** Deltas are shadow minus live. */
data class SmbComparison(
    val bothZero: Long,
    val bothPositive: Long,
    val shadowOnly: Long,
    val liveOnly: Long,
    val meanDeltaUnits: Double?,
    val totalDeltaUnits: Double
) {

    val cycles: Long get() = bothZero + bothPositive + shadowOnly + liveOnly
}

/**
 * A side is suspended when its basal is 0 U/h, the scheduled one is not, and it gives no SMB. It doses above basal with
 * an SMB or a basal over the scheduled one.
 */
data class SuspendComparison(
    val cycles: Long,
    val bothSuspended: Long,
    val shadowSuspended: Long,
    val liveSuspended: Long,
    val shadowSuspendedLiveAbove: Long,
    val liveSuspendedShadowAbove: Long
)

/** [netUnits] is the insulin of the next 30 min, SMB included, shadow minus live. The rates are those in force. */
data class DosingDivergence(
    val record: ShadowCycleRecord,
    val liveRateUph: Double,
    val shadowRateUph: Double,
    val netUnits: Double
)

data class ShadowDivergenceReport(
    val ingest: ShadowIngest,
    val totalCycles: Long,
    val validShadowCycles: Long,
    val timeouts: Long,
    val errors: Long,
    /** Neither timed out nor failed, but marked invalid by the shadow controller itself. */
    val otherInvalidCycles: Long,
    /** Both sides usable. The comparisons are over these. */
    val comparedCycles: Long,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
    val solverLatency: LatencySummary,
    val wallClock: LatencySummary,
    val basal: BasalComparison,
    val smb: SmbComparison,
    val suspends: SuspendComparison,
    /** Cycles by state, over all cycles. */
    val setFailureStates: Map<String, Long>,
    /** Cycles in which the supervisor stepped in for this reason, over all cycles. */
    val supervisorViolations: Map<String, Long>,
    /** Largest first. */
    val largestDivergences: List<DosingDivergence>
) {

    val spanDays: Double get() = if (firstTimestampMs == null || lastTimestampMs == null) 0.0 else (lastTimestampMs - firstTimestampMs) / 86_400_000.0
}
