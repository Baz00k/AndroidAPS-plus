package app.aaps.plus.closedloop

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment
import app.aaps.plus.closedloop.core.estimator.DeliveredBolus
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.abs

@SingleIn(AppScope::class)
@Inject
class AapsHistoryReader(
    private val persistenceLayer: PersistenceLayer
) {

    suspend fun read(
        nowMs: Long,
        profile: EffectiveProfile,
        lookbackMinutes: Int,
        includeAnnouncedCarbs: Boolean,
        maxFutureSkewMs: Long = MAX_CLOCK_SKEW_MS
    ): AapsHistorySnapshot {
        require(maxFutureSkewMs >= 0L) { "maxFutureSkewMs must be non-negative" }
        val lookbackStartMs = nowMs - (lookbackMinutes.toLong() + EXTRA_LOOKBACK_MINUTES) * MS_PER_MINUTE

        val profileTimeline = loadProfileTimeline(lookbackStartMs, nowMs)
        val profileAt: (Long) -> EffectiveProfile = { t -> resolveProfileAt(t, profileTimeline, profile) }
        val profileSwitchBoundaries = profileTimeline
            .map { it.first }
            .filter { it in (lookbackStartMs + 1L) until nowMs }

        val boluses = persistenceLayer.getBolusesFromTime(lookbackStartMs, ascending = true)
        val normalizedBoluses = boluses.mapNotNull { bs ->
            if (!bs.isValid || bs.type == BS.Type.PRIMING || !bs.amount.isFinite() || bs.amount <= 0.0) {
                null
            } else {
                when {
                    bs.timestamp <= nowMs -> bs
                    bs.timestamp <= nowMs + maxFutureSkewMs -> bs.copy(timestamp = nowMs)
                    else -> null
                }
            }
        }
        val deliveredBoluses = normalizedBoluses
            .filter { it.timestamp in lookbackStartMs..nowMs }
            .map { DeliveredBolus(it.timestamp, it.amount, it.type == BS.Type.SMB) }
            .sortedBy { it.timeMs }
        val lastBolusTimeMs = normalizedBoluses.maxOfOrNull { it.timestamp } ?: 0L

        val rawTempBasals = (
            persistenceLayer.getTemporaryBasalsActiveAt(lookbackStartMs) +
                persistenceLayer.getTemporaryBasalsStartingFromTime(lookbackStartMs, ascending = true)
            ).distinct()
        val rawExtendedBoluses = (
            persistenceLayer.getExtendedBolusesActiveAt(lookbackStartMs) +
                persistenceLayer.getExtendedBolusesStartingFromTime(lookbackStartMs, ascending = true)
            ).distinct()

        val validTempBasals = rawTempBasals.filter { tb ->
            tb.isValid && tb.duration > 0L && tb.rate.isFinite() && tb.rate >= 0.0
        }
        val validExtendedBoluses = rawExtendedBoluses.filter { eb ->
            eb.isValid && eb.duration > 0L && eb.amount.isFinite() && eb.amount >= 0.0 && eb.rate.isFinite()
        }
        val emulatingEbTimestamps = validExtendedBoluses
            .filter { it.isEmulatingTempBasal }
            .map { it.timestamp }
            .toSet()
        val deduplicatedTempBasals = validTempBasals.filterNot { tb ->
            tb.type == TB.Type.FAKE_EXTENDED && tb.timestamp in emulatingEbTimestamps
        }
        val clampedTempBasals = clampTempBasals(nowMs, lookbackStartMs, deduplicatedTempBasals, maxFutureSkewMs)
        val clampedExtendedBoluses = clampExtendedBoluses(nowMs, lookbackStartMs, validExtendedBoluses)

        val basalSegments = buildBasalSegments(
            profileAt = profileAt,
            profileSwitchBoundaries = profileSwitchBoundaries,
            tempBasals = clampedTempBasals,
            extendedBoluses = clampedExtendedBoluses
        )

        val announcedCarbs = if (includeAnnouncedCarbs) {
            val carbs = persistenceLayer.getCarbsFromTimeNotExpanded(lookbackStartMs, ascending = true)
            buildAnnouncedCarbs(nowMs, lookbackStartMs, carbs)
        } else {
            emptyList()
        }

        val latestSiteChangeMs = persistenceLayer
            .getTherapyEventDataFromTime(lookbackStartMs, TE.Type.CANNULA_CHANGE, ascending = false)
            .asSequence()
            .filter { te ->
                te.isValid &&
                    te.type == TE.Type.CANNULA_CHANGE &&
                    te.timestamp in lookbackStartMs..(nowMs + maxFutureSkewMs)
            }
            .maxOfOrNull { it.timestamp }

        // Fail closed on empty/fresh DBs: coverage starts at nowMs until >= coldStartWindowMinutes accumulate.
        val oldestKnownMs = listOfNotNull(
            persistenceLayer.getOldestBolus()?.timestamp,
            persistenceLayer.getOldestTemporaryBasalRecord()?.timestamp,
            persistenceLayer.getOldestExtendedBolusRecord()?.timestamp,
            persistenceLayer.getOldestEffectiveProfileSwitch()?.timestamp
        ).minOrNull()
        val historyStartMs = oldestKnownMs?.coerceAtMost(nowMs) ?: nowMs
        val unknownPriorHistory = true

        return AapsHistorySnapshot(
            insulinHistory = DeliveredInsulinHistory(
                boluses = deliveredBoluses,
                basalSegments = basalSegments,
                scheduledBasalLookup = { t -> safeScheduledBasal(profileAt(t), t) },
                historyStartMs = historyStartMs
            ),
            announcedCarbs = announcedCarbs,
            lastBolusTimeMs = lastBolusTimeMs,
            unknownPriorHistory = unknownPriorHistory,
            latestSiteChangeMs = latestSiteChangeMs
        )
    }

    suspend fun deliveredBolusSummary(
        nowMs: Long,
        profile: EffectiveProfile,
        lookbackMinutes: Int
    ): Pair<Int, Double> {
        val boluses = read(nowMs, profile, lookbackMinutes, includeAnnouncedCarbs = false).insulinHistory.boluses
        return boluses.size to boluses.sumOf { it.units }
    }

    private suspend fun loadProfileTimeline(
        lookbackStartMs: Long,
        nowMs: Long
    ): List<Pair<Long, EffectiveProfile>> {
        val activeAtStart = persistenceLayer.getEffectiveProfileSwitchActiveAt(lookbackStartMs)
        val startedInWindow = persistenceLayer.getEffectiveProfileSwitchesFromTime(lookbackStartMs, ascending = true)
        return (listOfNotNull(activeAtStart) + startedInWindow)
            .filter { it.isValid && it.timestamp <= nowMs }
            .distinctBy { it.timestamp }
            .sortedBy { it.timestamp }
            .map { eps -> eps.timestamp to ProfileSealed.EPS(eps, activePlugin = null) }
    }

    private fun resolveProfileAt(
        timeMs: Long,
        timeline: List<Pair<Long, EffectiveProfile>>,
        fallback: EffectiveProfile
    ): EffectiveProfile {
        var resolved: EffectiveProfile? = null
        for ((switchTime, epsProfile) in timeline) {
            if (switchTime <= timeMs) {
                resolved = epsProfile
            } else {
                break
            }
        }
        return resolved ?: fallback
    }

    private fun clampTempBasals(
        nowMs: Long,
        lookbackStartMs: Long,
        tempBasals: List<TB>,
        maxFutureSkewMs: Long
    ): List<TB> {
        val result = mutableListOf<TB>()
        for (tb in tempBasals) {
            val skewMs = if (tb.timestamp > nowMs) tb.timestamp - nowMs else 0L
            if (skewMs > maxFutureSkewMs) continue
            val shiftedStart = tb.timestamp - skewMs
            val shiftedEnd = tb.end - skewMs
            val start = maxOf(shiftedStart, lookbackStartMs)
            val end = minOf(shiftedEnd, nowMs)
            if (end <= start) continue
            result += tb.copy(timestamp = start, duration = end - start)
        }
        return result
    }

    private fun clampExtendedBoluses(nowMs: Long, lookbackStartMs: Long, extendedBoluses: List<EB>): List<EB> {
        val result = mutableListOf<EB>()
        for (eb in extendedBoluses) {
            if (eb.timestamp > nowMs) continue
            val start = maxOf(eb.timestamp, lookbackStartMs)
            val end = minOf(eb.end, nowMs)
            if (end <= start) continue
            val clampedDuration = end - start
            val fraction = clampedDuration.toDouble() / eb.duration.toDouble()
            result += eb.copy(
                timestamp = start,
                duration = clampedDuration,
                amount = eb.amount * fraction
            )
        }
        return result
    }

    private fun buildBasalSegments(
        profileAt: (Long) -> EffectiveProfile,
        profileSwitchBoundaries: List<Long>,
        tempBasals: List<TB>,
        extendedBoluses: List<EB>
    ): List<DeliveredBasalSegment> {
        val emulatingEbs = extendedBoluses.filter { it.isEmulatingTempBasal }
        val normalEbs = extendedBoluses.filterNot { it.isEmulatingTempBasal }

        val boundaries = sortedSetOf<Long>()
        for (tb in tempBasals) {
            boundaries += tb.timestamp
            boundaries += tb.end
        }
        for (eb in extendedBoluses) {
            boundaries += eb.timestamp
            boundaries += eb.end
        }
        if (boundaries.isNotEmpty()) {
            val minBoundary = boundaries.first()
            val maxBoundary = boundaries.last()
            for (switchTime in profileSwitchBoundaries) {
                if (switchTime in (minBoundary + 1L) until maxBoundary) {
                    boundaries += switchTime
                }
            }
        }
        val points = boundaries.toList()
        val segments = mutableListOf<DeliveredBasalSegment>()
        for (i in 0 until points.size - 1) {
            val start = points[i]
            val end = points[i + 1]
            if (end <= start) continue
            val mid = start + (end - start) / 2L
            val activeTb = tempBasals
                .filter { mid >= it.timestamp && mid < it.end }
                .maxByOrNull { it.timestamp }
            val activeEmulatingEb = emulatingEbs
                .filter { mid >= it.timestamp && mid < it.end }
                .maxByOrNull { it.timestamp }
            val extraEbRate = normalEbs
                .filter { mid >= it.timestamp && mid < it.end }
                .sumOf { it.rate }
            if (activeTb == null && activeEmulatingEb == null && extraEbRate <= 0.0) continue

            val useEmulatingEb = activeEmulatingEb != null &&
                (activeTb == null || activeEmulatingEb.timestamp >= activeTb.timestamp)
            val dependsOnSchedule = useEmulatingEb ||
                (activeTb != null && !activeTb.isAbsolute) ||
                (activeTb == null && extraEbRate > 0.0)
            fun rateAt(t: Long): Double {
                val p = profileAt(t)
                val baseRate = when {
                    useEmulatingEb -> safeScheduledBasal(p, t) + activeEmulatingEb.rate
                    activeTb != null -> if (activeTb.isAbsolute) activeTb.rate else safeScheduledBasal(p, t) * activeTb.rate / 100.0
                    else -> safeScheduledBasal(p, t)
                }
                return maxOf(0.0, baseRate + extraEbRate)
            }

            if (!dependsOnSchedule) {
                val totalRate = rateAt(mid)
                if (totalRate.isFinite()) segments += DeliveredBasalSegment(start, end, totalRate)
            } else {
                var segmentStart = start
                var segmentRate = rateAt(start)
                var cursor = nextMinuteBoundary(start)
                while (cursor < end) {
                    val rate = rateAt(cursor)
                    val changed = if (rate.isFinite() && segmentRate.isFinite()) {
                        abs(rate - segmentRate) > RATE_EPSILON
                    } else {
                        rate != segmentRate
                    }
                    if (changed) {
                        if (segmentRate.isFinite()) segments += DeliveredBasalSegment(segmentStart, cursor, segmentRate)
                        segmentStart = cursor
                        segmentRate = rate
                    }
                    cursor += MS_PER_MINUTE
                }
                if (segmentRate.isFinite()) segments += DeliveredBasalSegment(segmentStart, end, segmentRate)
            }
        }
        return segments
    }

    private fun buildAnnouncedCarbs(nowMs: Long, lookbackStartMs: Long, carbs: List<CA>): List<AnnouncedCarb> {
        val result = mutableListOf<AnnouncedCarb>()
        for (ca in carbs) {
            if (!ca.isValid || !ca.amount.isFinite() || ca.amount <= 0.0 || ca.timestamp > nowMs) continue
            if (ca.duration <= 0L) {
                if (ca.timestamp in lookbackStartMs..nowMs) {
                    result += AnnouncedCarb(ca.timestamp, ca.amount)
                }
            } else {
                val endMs = minOf(nowMs, ca.timestamp + ca.duration)
                var cursor = ca.timestamp
                while (cursor < endMs) {
                    val next = minOf(endMs, cursor + FIVE_MINUTES_MS)
                    val sliceGrams = ca.amount * ((next - cursor).toDouble() / ca.duration.toDouble())
                    if (next > lookbackStartMs && sliceGrams > 0.0) {
                        result += AnnouncedCarb(cursor, sliceGrams)
                    }
                    cursor = next
                }
            }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun safeScheduledBasal(profile: EffectiveProfile, timeMs: Long): Double =
        profile.getBasal(timeMs).let { if (it.isFinite() && it >= 0.0) it else 0.0 }

    private fun nextMinuteBoundary(timeMs: Long): Long {
        val remainder = ((timeMs % MS_PER_MINUTE) + MS_PER_MINUTE) % MS_PER_MINUTE
        return timeMs - remainder + MS_PER_MINUTE
    }

    internal companion object {

        const val MS_PER_MINUTE = 60_000L
        const val FIVE_MINUTES_MS = 5 * MS_PER_MINUTE
        const val MAX_CLOCK_SKEW_MS = 15 * MS_PER_MINUTE
        const val EXTRA_LOOKBACK_MINUTES = 30L
        const val RATE_EPSILON = 1e-9
    }
}
