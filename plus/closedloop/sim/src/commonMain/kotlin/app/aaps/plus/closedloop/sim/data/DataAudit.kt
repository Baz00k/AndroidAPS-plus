package app.aaps.plus.closedloop.sim.data

import kotlinx.serialization.Serializable

@Serializable
enum class DataGapKind {
    MISSING_EFFECTIVE_PROFILE,
    REQUESTED_PROFILE_FALLBACK,
    STATIC_PROFILE_FALLBACK,
    DERIVED_PROFILE_FALLBACK,
    UNREADABLE_PROFILE,
    COMMANDED_DELIVERED_COLLAPSED,
    CGM_GAP_OVER_7_MIN,
    CGM_GAP_OVER_15_MIN,
    CGM_INSUFFICIENT_FOR_ATTD,
    CGM_OUT_OF_RANGE_EXCLUDED,
    ZERO_CARB_WINDOW,
    INVALID_RECORDS_EXCLUDED,
    PRIMING_EXCLUDED,
    DUPLICATES_DROPPED,
    MALFORMED_ROWS_DROPPED,
    UNSUPPORTED_RECORDS_IGNORED,
    OVERLAPPING_DELIVERY_TRUNCATED,
    INSULIN_CONFIG_ASSUMED,
    BASAL_NOT_RECORDED,
    UNIT_AMBIGUITY,
    TIME_ZONE_ASSUMED,
    MISSING_RECORDED_DECISIONS,
    UNREADABLE_RECORDED_DECISIONS,
    DECISION_TIME_IS_UPLOAD,
    SOURCE_PREPROCESSED,
    UNRECORDED_DISTURBANCES
}

/** Something the source does not say. A reader reports it here and never fills it in unannounced. */
@Serializable
data class DataGap(
    val kind: DataGapKind,
    val detail: String,
    val count: Int = 1,
    val startMs: Long? = null,
    val endMs: Long? = null
)

@Serializable
data class CgmGap(
    val startMs: Long,
    val endMs: Long
) {

    val durationMinutes: Double
        get() = (endMs - startMs) / 60_000.0
}

@Serializable
data class CgmCoverage(
    val readingCount: Int,
    val nominalIntervalMinutes: Int,
    val activePct: Double,
    val windowDays: Double,
    val gapsOver7Min: Int,
    val gapsOver15Min: Int,
    val longestGapMinutes: Double,
    val attdSufficient: Boolean
)

@Serializable
data class RecordCounts(
    val glucose: Int,
    val boluses: Int,
    val smbs: Int,
    val carbs: Int,
    val tempBasals: Int,
    val extendedBoluses: Int,
    val effectiveProfiles: Int,
    val profileSwitches: Int,
    val tempTargets: Int,
    val therapyEvents: Int,
    val decisions: Int,
    val invalidExcluded: Int,
    val primingExcluded: Int
)

@Serializable
data class DataAuditReport(
    val source: DatasetSource,
    val label: String,
    val zoneId: String,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val cgm: CgmCoverage,
    val counts: RecordCounts,
    val gaps: List<DataGap>
) {

    fun gaps(kind: DataGapKind): List<DataGap> = gaps.filter { it.kind == kind }
}
