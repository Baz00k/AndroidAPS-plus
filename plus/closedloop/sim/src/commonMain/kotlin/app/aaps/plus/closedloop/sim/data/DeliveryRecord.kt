package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import kotlin.math.round

/** Basal that ran from [startMs] to [endMs]. [scheduledUph] is the rate the profile had there, where the source keeps it. */
internal data class BasalSpan(val startMs: Long, val endMs: Long, val rateUph: Double, val scheduledUph: Double? = null)

/**
 * Collects one subject of a study that recorded delivery but no profile, and turns it into a [HistoricalDataset].
 *
 * Each day gets a profile estimated from the seven days before it, never from later ones. A day whose predecessor has
 * too little basal on record gets none, so its cycles are skipped instead of replayed with a guess.
 */
internal class DeliveryRecord(private val source: DatasetSource, private val label: String, private val zoneId: String, private val utcOffsetMs: Long) {

    private val tally = linkedMapOf<Pair<DataGapKind, String>, Int>()
    private val glucose = linkedMapOf<Long, GV>()
    private val boluses = linkedMapOf<Long, BS>()
    private val carbs = linkedMapOf<Pair<Long, Double>, CA>()
    private val extended = linkedMapOf<Long, EB>()
    private val basal = hashMapOf<Long, BasalSpan>()

    fun note(kind: DataGapKind, detail: String, count: Int = 1) {
        tally[kind to detail] = (tally[kind to detail] ?: 0) + count
    }

    fun glucose(timeMs: Long, mgdl: Double) {
        if (timeMs in glucose) return note(DataGapKind.DUPLICATES_DROPPED, "Repeated glucose readings of one moment; the first counts")
        glucose[timeMs] = GV(
            timestamp = timeMs, utcOffset = utcOffsetMs, raw = null, value = mgdl, trendArrow = TrendArrow.NONE, noise = null, sourceSensor = SourceSensor.UNKNOWN
        )
    }

    /** Of several boluses at one moment the largest counts: a pump gives one, and exports repeat rows. */
    fun bolus(timeMs: Long, units: Double, type: BS.Type = BS.Type.NORMAL) {
        if (units == 0.0) return
        if (units < 0.0) return note(DataGapKind.MALFORMED_ROWS_DROPPED, "Boluses with a negative amount")
        val known = boluses[timeMs]
        if (known != null) note(DataGapKind.DUPLICATES_DROPPED, "Repeated boluses of one moment; the largest counts")
        if (known == null || units > known.amount) boluses[timeMs] = BS(timestamp = timeMs, utcOffset = utcOffsetMs, amount = units, type = type, iCfg = INSULIN)
    }

    /** Of several at one moment the largest counts, as with [bolus]. */
    fun extendedBolus(timeMs: Long, units: Double, durationMs: Long) {
        if (units == 0.0) return
        if (units < 0.0 || durationMs !in 1..MAX_DURATION_MS) return note(DataGapKind.MALFORMED_ROWS_DROPPED, "Extended boluses with a negative amount, no duration or one over 24 h")
        val known = extended[timeMs]
        if (known != null) note(DataGapKind.DUPLICATES_DROPPED, "Repeated extended boluses of one moment; the largest counts")
        if (known == null || units > known.amount) extended[timeMs] = EB(timestamp = timeMs, utcOffset = utcOffsetMs, duration = durationMs, amount = units)
    }

    fun carbs(timeMs: Long, grams: Double) {
        if (grams == 0.0) return
        if (grams !in 0.0..MAX_CARBS_GRAMS) return note(DataGapKind.MALFORMED_ROWS_DROPPED, "Carb entries below 0 or over 400 g")
        if (carbs.put(timeMs to grams, CA(timestamp = timeMs, utcOffset = utcOffsetMs, duration = 0L, amount = grams)) != null) {
            note(DataGapKind.DUPLICATES_DROPPED, "Repeated carb entries of one moment")
        }
    }

    /** Of several records with one start the longest counts, because the others are cut short or incomplete. */
    fun basal(span: BasalSpan) {
        if (span.endMs <= span.startMs) return
        if (span.rateUph !in 0.0..MAX_PUMP_BASAL_UPH) return note(DataGapKind.MALFORMED_ROWS_DROPPED, "Basal rates no pump can deliver, over $MAX_PUMP_BASAL_UPH U/h")
        val known = basal[span.startMs]
        if (known != null) note(DataGapKind.DUPLICATES_DROPPED, "Repeated basal records of one moment; the longest counts")
        if (known == null || span.endMs > known.endMs) basal[span.startMs] = span
    }

    /** The window is the time in which both glucose and insulin are on record. */
    fun toDataset(joinEqualBasal: Boolean): HistoricalDataset {
        val spans = basal.values.sortedBy { it.startMs }.let { all -> all.mapIndexed { i, s -> all.getOrNull(i + 1)?.let { s.copy(endMs = minOf(s.endMs, it.startMs)) } ?: s } }
        require(glucose.isNotEmpty()) { "No glucose readings" }
        require(spans.isNotEmpty()) { "No basal insulin on record" }
        val startMs = maxOf(glucose.keys.min(), minOf(spans.first().startMs, boluses.keys.minOrNull() ?: Long.MAX_VALUE))
        val endMs = minOf(glucose.keys.max() + READING_SPAN_MS, maxOf(spans.last().endMs, boluses.keys.maxOrNull() ?: Long.MIN_VALUE))
        require(endMs > startMs) { "Glucose and insulin were never recorded at the same time" }

        note(DataGapKind.INSULIN_CONFIG_ASSUMED, "The insulin curve is not used from the source; DIA 5 h and peak 75 min are assumed", boluses.size)
        val covered = spans.sumOf { (minOf(it.endMs, endMs) - maxOf(it.startMs, startMs)).coerceAtLeast(0L) }
        val unknownMinutes = ((endMs - startMs - covered) / MS_PER_MINUTE).toInt()
        if (unknownMinutes > 0) note(DataGapKind.BASAL_NOT_RECORDED, "Minutes without a basal record; the estimated schedule stands in where there is one", unknownMinutes)

        return HistoricalDataset(
            source = source,
            label = label,
            zoneId = zoneId,
            windowStartMs = startMs,
            windowEndMs = endMs,
            glucose = glucose.values.toList(),
            boluses = boluses.values.toList(),
            carbs = carbs.values.toList(),
            tempBasals = (if (joinEqualBasal) joined(spans) else spans).map {
                TB(timestamp = it.startMs, utcOffset = utcOffsetMs, type = TB.Type.NORMAL, isAbsolute = true, rate = it.rateUph, duration = it.endMs - it.startMs)
            },
            extendedBoluses = extended.values.toList(),
            derivedProfiles = dailyProfiles(spans, startMs, endMs),
            readerGaps = tally.map { (key, n) -> DataGap(key.first, key.second, n) }
        )
    }

    private fun joined(spans: List<BasalSpan>): List<BasalSpan> = spans.fold(mutableListOf()) { runs, span ->
        val last = runs.lastOrNull()
        if (last != null && last.endMs == span.startMs && last.rateUph == span.rateUph) runs[runs.lastIndex] = last.copy(endMs = span.endMs) else runs += span
        runs
    }

    private class Day {

        var basalUnits = 0.0
        var basalMs = 0L
        var bolusUnits = 0.0
        val scheduledRateMs = DoubleArray(24)
        val scheduledMs = LongArray(24)

        val dailyUnits: Double?
            get() = if (basalMs >= MIN_BASAL_ON_RECORD_MS) basalUnits / basalMs * MS_PER_DAY + bolusUnits else null
    }

    private fun dailyProfiles(spans: List<BasalSpan>, startMs: Long, endMs: Long): List<DatedProfile> {
        val days = hashMapOf<Long, Day>()
        fun dayOf(timeMs: Long) = (timeMs + utcOffsetMs).floorDiv(MS_PER_DAY)
        spans.forEach { span ->
            var t = span.startMs
            while (t < span.endMs) {
                val hourEnd = ((t + utcOffsetMs).floorDiv(MS_PER_HOUR) + 1) * MS_PER_HOUR - utcOffsetMs
                val until = minOf(span.endMs, hourEnd)
                val hour = ((t + utcOffsetMs).mod(MS_PER_DAY) / MS_PER_HOUR).toInt()
                with(days.getOrPut(dayOf(t), ::Day)) {
                    basalUnits += span.rateUph * (until - t) / MS_PER_HOUR
                    basalMs += until - t
                    scheduledRateMs[hour] += (span.scheduledUph ?: span.rateUph) * (until - t)
                    scheduledMs[hour] += until - t
                }
                t = until
            }
        }
        boluses.values.forEach { days[dayOf(it.timestamp)]?.run { bolusUnits += it.amount } }
        // What runs after midnight is still in the future for the profile of the day that starts there.
        extended.values.forEach { eb ->
            var t = eb.timestamp
            while (t < eb.end) {
                val until = minOf(eb.end, (dayOf(t) + 1) * MS_PER_DAY - utcOffsetMs)
                days[dayOf(t)]?.run { bolusUnits += eb.amount * (until - t) / eb.duration }
                t = until
            }
        }

        return (dayOf(startMs)..dayOf(endMs - 1)).mapNotNull { day ->
            if (days[day - 1]?.dailyUnits == null) return@mapNotNull null
            val before = (day - DAYS_BACK until day).mapNotNull { days[it] }.filter { it.dailyUnits != null }
            val units = before.map { it.dailyUnits!! }.average().takeIf { it > 0.0 } ?: return@mapNotNull null
            val hourly = (0..23).map { hour -> before.filter { it.scheduledMs[hour] > 0 }.map { it.scheduledRateMs[hour] / it.scheduledMs[hour] }.sorted().let { it.getOrNull(it.size / 2) } }
            val typical = hourly.filterNotNull().average()
            val dayStartMs = day * MS_PER_DAY - utcOffsetMs
            DatedProfile(
                startMs = dayStartMs,
                endMs = dayStartMs + MS_PER_DAY,
                schedule = ProfileSchedule(
                    name = "estimated from delivered insulin",
                    basalBlocks = hourly.map { Block(MS_PER_HOUR, it ?: typical) },
                    isfBlocks = listOf(Block(MS_PER_DAY, round(1800.0 / units))),
                    icBlocks = listOf(Block(MS_PER_DAY, round(5000.0 / units) / 10.0)),
                    targetBlocks = listOf(TargetBlock(MS_PER_DAY, 100.0, 120.0)),
                    glucoseUnit = GlucoseUnit.MGDL,
                    iCfg = INSULIN
                )
            )
        }
    }

    companion object {

        /** The highest rate of any pump in these studies, the Medtronic 5xx and 7xx. */
        const val MAX_PUMP_BASAL_UPH = 35.0

        /** `CA` refuses more. */
        const val MAX_CARBS_GRAMS = 400.0
        const val READING_SPAN_MS = 300_000L
        const val MS_PER_MINUTE = 60_000L
        const val MS_PER_HOUR = 3_600_000L
        const val MS_PER_DAY = 24 * MS_PER_HOUR
        const val MAX_DURATION_MS = MS_PER_DAY
        const val MIN_BASAL_ON_RECORD_MS = 18 * MS_PER_HOUR
        const val DAYS_BACK = 7

        val INSULIN = ICfg("assumed rapid-acting", peak = 75, dia = 5.0, concentration = 1.0)
    }
}
