package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import kotlinx.datetime.TimeZone
import kotlin.math.abs

/** The rows of one participant in each `Data Tables` file. A table split over several files is several entries. */
class JaebLoopSubject(
    val utcOffsetHours: Double?,
    val cgm: List<DelimitedTable>,
    val basal: List<DelimitedTable>,
    val bolus: List<DelimitedTable>,
    val food: List<DelimitedTable>,
    val wizard: List<DelimitedTable>
)

/**
 * Reads the Loop Observational Study (https://public.jaeb.org/dataset/560, "Loop study public dataset 2023-01-31").
 *
 * The archive is handed out against a form with name and terms, so names and units come from projects that parsed it and quote its
 * DataGlossary.rtf, not from its bytes: github.com/nudgebg/babelbetes `docs/data_sets/LOOP.md` and
 * `babelbetes/studies/loop.py`, and github.com/Center-for-Diabetes-Technology/DIAX `scripts/loop.py`.
 */
object JaebLoopReader {

    fun read(subject: JaebLoopSubject, label: String): HistoricalDataset {
        val offsetMinutes = subject.utcOffsetHours?.takeIf { it in -14.0..14.0 }?.let { (it * 60).toInt() }
        val record = DeliveryRecord(DatasetSource.JAEB_LOOP, label, zoneId(offsetMinutes ?: 0), (offsetMinutes ?: 0) * DeliveryRecord.MS_PER_MINUTE)
        record.note(
            DataGapKind.TIME_ZONE_ASSUMED,
            if (offsetMinutes == null) "The roster names no offset, so days follow UTC" else "One offset from the roster for the whole study; travel and clock changes are not in it"
        )
        record.note(DataGapKind.SOURCE_PREPROCESSED, "Dates are shifted per participant; settings and temporary targets are not read")

        fun time(text: String?): Long? = parseTimeOrNull(text?.replace(' ', 'T'), TimeZone.UTC)
            .also { if (it == null) record.note(DataGapKind.MALFORMED_ROWS_DROPPED, "Rows without a readable time") }

        subject.cgm.rows("UTCDtTm", "RecordType", "CGMVal", "Units").forEach { (utc, kind, value, unit) ->
            if (kind != "CGM") return@forEach
            val timeMs = time(utc) ?: return@forEach
            val glucose = value.finiteOrNull()
            when (ProfileJson.unitOrNull(unit)) {
                null -> record.note(DataGapKind.UNIT_AMBIGUITY, "Glucose without a known unit, left out")
                GlucoseUnit.MGDL -> glucose?.let { record.glucose(timeMs, it) }
                GlucoseUnit.MMOL -> glucose?.let { record.glucose(timeMs, it * Constants.MMOLL_TO_MGDL) }
            }
        }
        subject.basal.rows("UTCDtTm", "BasalType", "Duration", "Rate", "SuprRate").forEach { (utc, type, durationMs, rate, suppressed) ->
            val timeMs = time(utc) ?: return@forEach
            // A suspend has no rate; any other row without one is broken.
            val uph = rate.finiteOrNull() ?: if (type == "suspend") 0.0 else null
            val duration = durationMs.finiteOrNull()?.toLong()?.takeIf { it in 1..DeliveryRecord.MAX_DURATION_MS }
            if (uph == null || duration == null) record.note(DataGapKind.MALFORMED_ROWS_DROPPED, "Basal rows without a rate, without a duration or with one over 24 h")
            else record.basal(BasalSpan(timeMs, timeMs + duration, uph, suppressed.finiteOrNull()?.takeIf { it in 0.0..DeliveryRecord.MAX_PUMP_BASAL_UPH }))
        }
        subject.bolus.rows("UTCDtTm", "Normal", "Extended", "Duration").forEach { (utc, normal, extended, durationMs) ->
            val timeMs = time(utc) ?: return@forEach
            normal.finiteOrNull()?.let { record.bolus(timeMs, it) }
            record.extendedBolus(timeMs, extended.finiteOrNull() ?: 0.0, durationMs.finiteOrNull()?.toLong() ?: 0L)
        }
        // Meals moved from the bolus calculator to HealthKit during the study, and some were sent through both.
        var firstFoodMs = Long.MAX_VALUE
        subject.food.rows("UTCDtTm", "CarbsNet").forEach { (utc, grams) ->
            val timeMs = time(utc) ?: return@forEach
            grams.finiteOrNull()?.takeIf { it > 0.0 }?.let {
                record.carbs(timeMs, it)
                firstFoodMs = minOf(firstFoodMs, timeMs)
            }
        }
        subject.wizard.rows("UTCDtTm", "CarbInput").forEach { (utc, grams) ->
            val timeMs = time(utc) ?: return@forEach
            if (timeMs < firstFoodMs) grams.finiteOrNull()?.let { record.carbs(timeMs, it) }
        }
        return record.toDataset(joinEqualBasal = false)
    }

    private fun List<DelimitedTable>.rows(vararg names: String): Sequence<List<String?>> = asSequence().flatMap { it.rows(*names) }

    private fun zoneId(offsetMinutes: Int): String {
        if (offsetMinutes == 0) return "UTC"
        val size = abs(offsetMinutes)
        return (if (offsetMinutes < 0) "-" else "+") + "${size / 60}".padStart(2, '0') + ":" + "${size % 60}".padStart(2, '0')
    }
}
