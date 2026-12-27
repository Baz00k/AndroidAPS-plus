package app.aaps.plus.closedloop.sim.data

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * Reads one subject of MetaboNet (Wolff et al. 2026, arXiv:2601.11505), exported from its Parquet file to CSV as
 * docs/closed-loop/replay.md describes.
 *
 * Column names, units and the 5-minute convention: the data dictionary on https://metabo-net.org, which matches
 * `expected_order` in github.com/replicahealth/metabonet_processor `run.py`.
 */
object MetaboNetReader {

    /** What the export has to select. */
    val COLUMNS = listOf("date", "CGM", "basal", "bolus", "insulin", "carbs", "insulin_delivery_modality", "insulin_delivery_device")

    private const val STEP_MS = 300_000L
    private const val STEPS_PER_HOUR = 12

    fun read(tables: List<DelimitedTable>, label: String): HistoricalDataset {
        // `date` is local wall-clock time without a zone, so UTC serves as the coordinate that has no clock changes.
        val record = DeliveryRecord(DatasetSource.METABONET, label, "UTC", 0L)
        record.note(DataGapKind.TIME_ZONE_ASSUMED, "Times are local without a zone; days follow them as written")
        record.note(DataGapKind.SOURCE_PREPROCESSED, "Resampled to 5 min by the publisher; user boluses and automatic ones are one column")
        var unsplit = 0
        tables.forEach { table ->
            table.rows(*COLUMNS.toTypedArray()).forEach { cells ->
                val (date, glucose, basal, bolus, insulin) = cells
                val timeMs = localTimeOrNull(date)?.toInstant(TimeZone.UTC)?.toEpochMilliseconds()
                if (timeMs == null) {
                    record.note(DataGapKind.MALFORMED_ROWS_DROPPED, "Rows without a readable time")
                    return@forEach
                }
                require(cells[6] != "MDI" && cells[7] != "Multiple Daily Injections") { "On injections; long-acting insulin cannot be replayed as basal" }
                glucose.finiteOrNull()?.let { record.glucose(timeMs, it) }
                // A row sums what was given in the 5 minutes up to its time.
                val fromMs = timeMs - STEP_MS
                cells[5].finiteOrNull()?.let { record.carbs(fromMs, it) }
                bolus.finiteOrNull()?.let { record.bolus(fromMs, it) }
                val units = basal.finiteOrNull()
                if (units != null) record.basal(BasalSpan(fromMs, timeMs, units * STEPS_PER_HOUR)) else if ((insulin.finiteOrNull() ?: 0.0) > 0.0 && bolus == null) unsplit++
            }
        }
        if (unsplit > 0) record.note(DataGapKind.UNSUPPORTED_RECORDS_IGNORED, "Rows whose insulin is not split into basal and bolus", unsplit)
        return record.toDataset(joinEqualBasal = true)
    }
}
