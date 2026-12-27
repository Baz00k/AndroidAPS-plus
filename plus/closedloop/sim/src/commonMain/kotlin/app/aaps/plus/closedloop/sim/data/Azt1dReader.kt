package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * Reads `CGM Records/Subject N/Subject N.csv` of AZT1D 2025 (doi:10.17632/gk9m674wcx.1, CC BY 4.0): 25 adults on
 * Tandem Control-IQ.
 *
 * Columns and units: arXiv:2506.14789 section III-B. Time zone: the README.txt in the archive. Checked against all 25
 * files, see docs/closed-loop/replay.md.
 */
object Azt1dReader {

    /** "All times are in local time (Arizona)", which has no daylight saving. */
    const val ZONE_ID = "America/Phoenix"
    private const val UTC_OFFSET_MS = -7 * DeliveryRecord.MS_PER_HOUR

    /** Subject 14 has this column instead, and does not say which rows are fingersticks. */
    private const val MIXED_GLUCOSE = "Readings (CGM / BGM)"

    /** The t:slim X2's own limit. Higher values lost their decimal point when the authors read them from PDFs. */
    private const val MAX_BASAL_UPH = 15.0
    private val EXTENDED = Regex("""Extended\S*\s+([\d.]+)%/([\d.]+)""")

    fun read(csv: String, label: String): HistoricalDataset {
        val table = DelimitedTable.of(csv, ',')
        val record = DeliveryRecord(DatasetSource.AZT1D, label, ZONE_ID, UTC_OFFSET_MS)
        val glucoseColumn = if ("CGM" in table) "CGM" else MIXED_GLUCOSE
        if (glucoseColumn == MIXED_GLUCOSE) record.note(DataGapKind.SOURCE_PREPROCESSED, "Glucose mixes CGM and fingerstick values without saying which is which")
        record.note(DataGapKind.SOURCE_PREPROCESSED, "Basal is an hourly value read from PDF reports; doses and carbs were moved to the time of a glucose reading")

        val zone = TimeZone.of(ZONE_ID)
        val basal = mutableListOf<Pair<Long, Double>>()
        table.rows("EventDateTime", "DeviceMode", "BolusType", "Basal", "TotalBolusInsulinDelivered", "CarbSize", glucoseColumn).forEach { (time, mode, bolusType, rate, bolus, carbs, glucose) ->
            val timeMs = localTimeOrNull(time)?.toInstant(zone)?.toEpochMilliseconds()
            if (timeMs == null) {
                record.note(DataGapKind.MALFORMED_ROWS_DROPPED, "Rows without a readable time")
                return@forEach
            }
            glucose.finiteOrNull()?.let { record.glucose(timeMs, it) }
            carbs.finiteOrNull()?.let { record.carbs(timeMs, it) }
            bolus.finiteOrNull()?.let { record.bolus(timeMs, it, if (bolusType?.startsWith("Automatic") == true) BS.Type.SMB else BS.Type.NORMAL) }
            EXTENDED.find(bolusType.orEmpty())?.let { match ->
                val (nowPct, total) = match.destructured
                if ((nowPct.toDoubleOrNull() ?: 100.0) < 100.0 && (total.toDoubleOrNull() ?: 0.0) > 0.0) {
                    record.note(DataGapKind.UNSUPPORTED_RECORDS_IGNORED, "Extended boluses, of which the file holds only the part given at once")
                }
            }
            if (mode != null && mode != "0") record.note(DataGapKind.UNSUPPORTED_RECORDS_IGNORED, "Rows in sleep or exercise mode, whose own targets are not modelled")
            val uph = rate.finiteOrNull() ?: return@forEach
            if (uph in 0.0..MAX_BASAL_UPH) basal += timeMs to uph
            else record.note(DataGapKind.MALFORMED_ROWS_DROPPED, "Basal values over $MAX_BASAL_UPH U/h, which lost their decimal point")
        }
        // The hourly value holds until its hour ends, also where a reading is missing.
        val sorted = basal.sortedBy { it.first }
        sorted.forEachIndexed { i, (timeMs, uph) ->
            val hourEnd = (timeMs.floorDiv(DeliveryRecord.MS_PER_HOUR) + 1) * DeliveryRecord.MS_PER_HOUR
            val next = sorted.getOrNull(i + 1)?.first ?: Long.MAX_VALUE
            record.basal(BasalSpan(timeMs, if (next == timeMs) hourEnd else minOf(next, hourEnd), uph))
        }
        return record.toDataset(joinEqualBasal = true)
    }

    private operator fun <T> List<T>.component6(): T = this[5]
    private operator fun <T> List<T>.component7(): T = this[6]
}
