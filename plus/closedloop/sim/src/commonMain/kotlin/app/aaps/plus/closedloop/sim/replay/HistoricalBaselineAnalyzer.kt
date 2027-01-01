package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.data.CgmCoverage
import app.aaps.plus.closedloop.sim.data.DataAuditReport
import app.aaps.plus.closedloop.sim.data.DatasetAuditor
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.LocalDays
import app.aaps.plus.closedloop.sim.data.TimeSpan
import app.aaps.plus.closedloop.sim.metrics.ConsensusMetrics
import app.aaps.plus.closedloop.sim.metrics.TraceMetrics
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** [metrics] is null without a single reading: zeros would read as a perfect or a terrible day. */
@Serializable
data class PeriodReport(
    val label: String,
    val startMs: Long,
    val endMs: Long,
    val carbsAnnounced: Boolean,
    val carbEntries: Int,
    val carbGrams: Double,
    val metrics: TraceMetrics?,
    val cgm: CgmCoverage,
    val insulin: InsulinTotals
)

/** Readings of all periods of one kind pooled together, weighted by reading and not by period. */
@Serializable
data class GroupReport(
    val periods: Int,
    val days: Double,
    val activePct: Double,
    val attdSufficient: Boolean,
    val metrics: TraceMetrics?,
    val insulin: InsulinTotals,
    val carbGrams: Double
)

@Serializable
data class BaselineReport(
    val datasetLabel: String,
    val window: PeriodReport,
    val announcedCarbs: GroupReport,
    val zeroCarbs: GroupReport,
    val periods: List<PeriodReport>,
    val audit: DataAuditReport
) {

    fun toJson(): String = json.encodeToString(serializer(), this)

    private companion object {

        val json = Json {
            prettyPrint = true
            encodeDefaults = true
        }
    }
}

object HistoricalBaselineAnalyzer {

    private const val MS_PER_DAY = 86_400_000.0

    fun analyzeByDay(dataset: HistoricalDataset): BaselineReport =
        analyze(dataset, LocalDays.split(dataset.windowStartMs, dataset.windowEndMs, dataset.zoneId))

    fun analyzeByWeek(dataset: HistoricalDataset): BaselineReport =
        analyze(dataset, LocalDays.split(dataset.windowStartMs, dataset.windowEndMs, dataset.zoneId, daysPerSpan = 7))

    /** [spans] may be any ranges; what falls outside the dataset's window is cut off. */
    fun analyze(dataset: HistoricalDataset, spans: List<TimeSpan>): BaselineReport {
        val delivery = InsulinDelivery(dataset)
        val periods = spans
            .map { it.copy(startMs = maxOf(it.startMs, dataset.windowStartMs), endMs = minOf(it.endMs, dataset.windowEndMs)) }
            .filter { it.endMs > it.startMs }
            .map { period(dataset, delivery, it) }
        return BaselineReport(
            datasetLabel = dataset.label,
            window = period(dataset, delivery, TimeSpan("whole window", dataset.windowStartMs, dataset.windowEndMs)),
            announcedCarbs = group(dataset, periods.filter { it.carbsAnnounced }),
            zeroCarbs = group(dataset, periods.filterNot { it.carbsAnnounced }),
            periods = periods,
            audit = DatasetAuditor.audit(dataset)
        )
    }

    private fun period(dataset: HistoricalDataset, delivery: InsulinDelivery, span: TimeSpan): PeriodReport {
        val readings = dataset.usableGlucose.filter { it.timestamp in span.startMs until span.endMs }
        val carbs = dataset.usableCarbs.filter { it.timestamp in span.startMs until span.endMs }
        return PeriodReport(
            label = span.label,
            startMs = span.startMs,
            endMs = span.endMs,
            carbsAnnounced = carbs.isNotEmpty(),
            carbEntries = carbs.size,
            carbGrams = carbs.sumOf { it.amount },
            metrics = metrics(readings.map { it.value }),
            cgm = DatasetAuditor.coverage(readings, span.startMs, span.endMs),
            insulin = delivery.totals(span.startMs, span.endMs)
        )
    }

    private fun group(dataset: HistoricalDataset, periods: List<PeriodReport>): GroupReport {
        val totalMs = periods.sumOf { it.endMs - it.startMs }
        val days = totalMs / MS_PER_DAY
        val activePct = if (totalMs == 0L) 0.0 else periods.sumOf { it.cgm.activePct * (it.endMs - it.startMs) } / totalMs
        return GroupReport(
            periods = periods.size,
            days = days,
            activePct = activePct,
            attdSufficient = DatasetAuditor.isAttdSufficient(days, activePct),
            metrics = metrics(periods.flatMap { p -> dataset.usableGlucose.filter { it.timestamp in p.startMs until p.endMs }.map { it.value } }),
            insulin = InsulinTotals(
                basalUnits = periods.sumOf { it.insulin.basalUnits },
                bolusUnits = periods.sumOf { it.insulin.bolusUnits },
                smbUnits = periods.sumOf { it.insulin.smbUnits },
                extendedUnits = periods.sumOf { it.insulin.extendedUnits },
                basalUnknownMinutes = periods.sumOf { it.insulin.basalUnknownMinutes }
            ),
            carbGrams = periods.sumOf { it.carbGrams }
        )
    }

    private fun metrics(values: List<Double>): TraceMetrics? = if (values.isEmpty()) null else ConsensusMetrics.compute(values)
}
