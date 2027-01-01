package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import kotlin.math.round
import kotlin.time.Instant

object DatasetAuditor {

    const val ATTD_MIN_DAYS = 14.0
    const val ATTD_MIN_ACTIVE_PCT = 70.0

    private const val MS_PER_MINUTE = 60_000L
    private const val MS_PER_DAY = 86_400_000.0
    private const val PROFILE_SCAN_STEP_MS = 5 * MS_PER_MINUTE

    fun audit(dataset: HistoricalDataset): DataAuditReport {
        val readings = dataset.inWindow(dataset.usableGlucose)
        val coverage = coverage(readings, dataset.windowStartMs, dataset.windowEndMs)
        val gaps = buildList {
            addAll(dataset.readerGaps)
            addAll(cgmGaps(readings, dataset, coverage))
            addAll(profileGaps(dataset))
            addAll(recordGaps(dataset))
        }
        return DataAuditReport(
            source = dataset.source,
            label = dataset.label,
            zoneId = dataset.zoneId,
            windowStartMs = dataset.windowStartMs,
            windowEndMs = dataset.windowEndMs,
            cgm = coverage,
            counts = counts(dataset, readings.size),
            gaps = gaps
        )
    }

    /** Time covered by a reading runs to the next one, but never past 1.5 sensor intervals. */
    fun coverage(readings: List<GV>, startMs: Long, endMs: Long): CgmCoverage {
        val nominalMs = nominalIntervalMs(readings)
        var activeMs = 0L
        readings.forEachIndexed { i, gv ->
            val until = (readings.getOrNull(i + 1)?.timestamp ?: endMs) - gv.timestamp
            activeMs += if (until <= nominalMs * 3 / 2) until else nominalMs
        }
        val spans = spansWithoutReading(readings, startMs, endMs)
        val days = (endMs - startMs) / MS_PER_DAY
        val activePct = (100.0 * activeMs / (endMs - startMs)).coerceAtMost(100.0)
        return CgmCoverage(
            readingCount = readings.size,
            nominalIntervalMinutes = (nominalMs / MS_PER_MINUTE).toInt(),
            activePct = round2(activePct),
            windowDays = round2(days),
            gapsOver7Min = spans.count { it.durationMinutes > 7.0 },
            gapsOver15Min = spans.count { it.durationMinutes > 15.0 },
            longestGapMinutes = round2(spans.maxOfOrNull { it.durationMinutes } ?: 0.0),
            attdSufficient = isAttdSufficient(days, activePct)
        )
    }

    fun isAttdSufficient(days: Double, activePct: Double): Boolean = days >= ATTD_MIN_DAYS && activePct >= ATTD_MIN_ACTIVE_PCT

    fun spansWithoutReading(readings: List<GV>, startMs: Long, endMs: Long): List<CgmGap> {
        val marks = listOf(startMs) + readings.map { it.timestamp } + endMs
        return marks.zipWithNext { a, b -> CgmGap(a, b) }
    }

    private fun nominalIntervalMs(readings: List<GV>): Long {
        val deltas = readings.zipWithNext { a, b -> b.timestamp - a.timestamp }.sorted()
        val median = deltas.getOrNull(deltas.size / 2) ?: return 5 * MS_PER_MINUTE
        return if (median > 10 * MS_PER_MINUTE) 15 * MS_PER_MINUTE else 5 * MS_PER_MINUTE
    }

    private fun cgmGaps(readings: List<GV>, dataset: HistoricalDataset, coverage: CgmCoverage): List<DataGap> = buildList {
        val spans = spansWithoutReading(readings, dataset.windowStartMs, dataset.windowEndMs)
        val short = spans.filter { it.durationMinutes > 7.0 && it.durationMinutes <= 15.0 }
        if (short.isNotEmpty()) {
            add(
                DataGap(
                    DataGapKind.CGM_GAP_OVER_7_MIN,
                    "Spans of 7-15 min without a reading, past the 7 min after which AAPS stops using one",
                    short.size, short.first().startMs, short.last().endMs
                )
            )
        }
        spans.filter { it.durationMinutes > 15.0 }.forEach {
            add(DataGap(DataGapKind.CGM_GAP_OVER_15_MIN, "${round(it.durationMinutes).toInt()} min without a reading", 1, it.startMs, it.endMs))
        }
        if (!coverage.attdSufficient) {
            add(
                DataGap(
                    DataGapKind.CGM_INSUFFICIENT_FOR_ATTD,
                    "${coverage.windowDays} days at ${coverage.activePct}% active; the consensus asks for 14 days at 70%",
                    1, dataset.windowStartMs, dataset.windowEndMs
                )
            )
        }
        val outOfRange = dataset.inWindow(dataset.glucose).count {
            it.isValid && (!it.value.isFinite() || it.value !in HistoricalDataset.MIN_GLUCOSE_MGDL..HistoricalDataset.MAX_GLUCOSE_MGDL)
        }
        if (outOfRange > 0) add(DataGap(DataGapKind.CGM_OUT_OF_RANGE_EXCLUDED, "Readings outside 39-600 mg/dL, such as sensor error codes", outOfRange))
    }

    private fun profileGaps(dataset: HistoricalDataset): List<DataGap> {
        val gaps = mutableListOf<DataGap>()
        var runStart = dataset.windowStartMs
        var runOrigin = dataset.profiles.activeAt(runStart)?.origin
        fun close(endMs: Long) {
            val gap = when (runOrigin) {
                ProfileOrigin.EFFECTIVE -> return
                ProfileOrigin.REQUESTED -> DataGapKind.REQUESTED_PROFILE_FALLBACK to "No pump-confirmed profile; the requested profile switch is used"
                ProfileOrigin.STATIC -> DataGapKind.STATIC_PROFILE_FALLBACK to "No pump-confirmed profile; the static profile document is used" + futureDocument(dataset, runStart)
                ProfileOrigin.DERIVED -> DataGapKind.DERIVED_PROFILE_FALLBACK to "No profile recorded; basal, ISF and carb ratio are estimated from the insulin of the days before"
                null -> DataGapKind.MISSING_EFFECTIVE_PROFILE to "No profile at all; these cycles cannot be replayed"
            }
            gaps += DataGap(gap.first, gap.second, 1, runStart, endMs)
        }
        var t = runStart + PROFILE_SCAN_STEP_MS
        while (t < dataset.windowEndMs) {
            val origin = dataset.profiles.activeAt(t)?.origin
            if (origin != runOrigin) {
                close(t)
                runStart = t
                runOrigin = origin
            }
            t += PROFILE_SCAN_STEP_MS
        }
        close(dataset.windowEndMs)
        return gaps
    }

    private fun futureDocument(dataset: HistoricalDataset, timeMs: Long): String {
        val firstMs = dataset.profiles.firstStaticMs?.takeIf { it > timeMs } ?: return ""
        return ". The earliest one starts only at ${Instant.fromEpochMilliseconds(firstMs)}, so what ran before is a guess"
    }

    private fun recordGaps(dataset: HistoricalDataset): List<DataGap> = buildList {
        val startMs = dataset.windowStartMs
        val endMs = dataset.windowEndMs
        val boluses = dataset.inWindow(dataset.boluses)
        val tempBasals = dataset.inWindow(dataset.tempBasals)
        val extended = dataset.inWindow(dataset.extendedBoluses)
        val delivered = boluses.size + tempBasals.size + extended.size
        if (delivered > 0) {
            add(
                DataGap(
                    DataGapKind.COMMANDED_DELIVERED_COLLAPSED,
                    "Each record holds one settled amount; whether it was provisional, partial or uncertain is not kept",
                    delivered, startMs, endMs
                )
            )
        }
        val days = LocalDays.split(startMs, endMs, dataset.zoneId)
        val carbs = dataset.usableCarbs
        days.filter { day -> carbs.none { it.timestamp in day.startMs until day.endMs } }.forEach {
            add(DataGap(DataGapKind.ZERO_CARB_WINDOW, "${it.label}: no carbs recorded; not eaten and not entered look the same", 1, it.startMs, it.endMs))
        }
        val invalid = invalidCount(dataset)
        if (invalid > 0) add(DataGap(DataGapKind.INVALID_RECORDS_EXCLUDED, "Records marked invalid", invalid, startMs, endMs))
        val priming = boluses.count { it.isValid && it.type == BS.Type.PRIMING }
        if (priming > 0) add(DataGap(DataGapKind.PRIMING_EXCLUDED, "Priming boluses, which never reached the body", priming, startMs, endMs))
        val overlaps = overlapCount(tempBasals.filter { it.isValid }.map { it.timestamp to it.end }) +
            overlapCount(extended.filter { it.isValid }.map { it.timestamp to it.end })
        if (overlaps > 0) {
            add(DataGap(DataGapKind.OVERLAPPING_DELIVERY_TRUNCATED, "Temporary basals or extended boluses cut at the start of their successor", overlaps, startMs, endMs))
        }
        val unusableInsulin = boluses.count { it.isValid && !it.iCfg.isUsable }
        if (unusableInsulin > 0) {
            add(DataGap(DataGapKind.INSULIN_CONFIG_ASSUMED, "Boluses without a usable insulin curve take the active profile's", unusableInsulin, startMs, endMs))
        }
        if (dataset.decisionsInWindow.isEmpty()) {
            add(DataGap(DataGapKind.MISSING_RECORDED_DECISIONS, "No apsResults or devicestatus; replay can compare with treatments only", 1, startMs, endMs))
        } else {
            days.filter { day -> dataset.decisions.none { it.timestampMs in day.startMs until day.endMs } }.forEach {
                add(DataGap(DataGapKind.MISSING_RECORDED_DECISIONS, "${it.label}: no recorded decisions", 1, it.startMs, it.endMs))
            }
        }
        val uploadTimed = dataset.decisionsInWindow.count { it.timeIsUpload }
        if (uploadTimed > 0) {
            add(
                DataGap(
                    DataGapKind.DECISION_TIME_IS_UPLOAD,
                    "Recorded decisions without a time of their own; the upload time stands in, and they are replayed at the reading before it", uploadTimed, startMs, endMs
                )
            )
        }
        add(
            DataGap(
                DataGapKind.UNRECORDED_DISTURBANCES,
                "Exercise, illness, missed meal entries, set failures and pump-side actions are not reconstructable", 1, startMs, endMs
            )
        )
    }

    private fun overlapCount(spans: List<Pair<Long, Long>>): Int = spans.zipWithNext().count { (a, b) -> a.second > b.first }

    private fun invalidCount(dataset: HistoricalDataset): Int = with(dataset) {
        listOf(glucose, boluses, carbs, tempBasals, extendedBoluses, effectiveProfiles, profileSwitches, tempTargets, therapyEvents)
            .sumOf { records -> records.count { !it.isValid && it.timestamp in windowStartMs until windowEndMs } }
    }

    private fun counts(dataset: HistoricalDataset, glucose: Int): RecordCounts = with(dataset) {
        val usable = inWindow(usableBoluses)
        RecordCounts(
            glucose = glucose,
            boluses = usable.count { it.type != BS.Type.SMB },
            smbs = usable.count { it.type == BS.Type.SMB },
            carbs = inWindow(usableCarbs).size,
            tempBasals = inWindow(usableTempBasals).size,
            extendedBoluses = inWindow(usableExtendedBoluses).size,
            effectiveProfiles = inWindow(effectiveProfiles).count { it.isValid },
            profileSwitches = inWindow(profileSwitches).count { it.isValid },
            tempTargets = inWindow(usableTempTargets).size,
            therapyEvents = inWindow(therapyEvents).count { it.isValid },
            decisions = decisionsInWindow.size,
            invalidExcluded = invalidCount(dataset),
            primingExcluded = inWindow(boluses).count { it.isValid && it.type == BS.Type.PRIMING }
        )
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
}
