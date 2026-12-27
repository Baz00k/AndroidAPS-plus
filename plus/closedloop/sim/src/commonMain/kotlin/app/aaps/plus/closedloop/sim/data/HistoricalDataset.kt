package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TimeStamped
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import kotlinx.serialization.Serializable

@Serializable
enum class DatasetSource { NIGHTSCOUT, AAPS_DATABASE, AZT1D, JAEB_LOOP, METABONET, OTHER, SYNTHETIC }

@Serializable
enum class DecisionOrigin { APS_RESULT, NIGHTSCOUT_SUGGESTED, NIGHTSCOUT_ENACTED }

/**
 * What the recorded controller asked for in one cycle. A null [rateUph] means it left the running basal alone.
 * [mealData] and [oapsProfile] are its own recorded inputs, which only `apsResults` keeps. [timeIsUpload] marks a
 * document that names no time of its own: [timestampMs] is then when it was uploaded, after anything it led to.
 */
data class RecordedDecision(
    val timestampMs: Long,
    val origin: DecisionOrigin,
    val algorithm: String? = null,
    val rateUph: Double? = null,
    val durationMinutes: Int? = null,
    val smbUnits: Double? = null,
    val eventualBgMgdl: Double? = null,
    val iobUnits: Double? = null,
    val cobGrams: Double? = null,
    val sensitivityRatio: Double? = null,
    val variableSensMgdl: Double? = null,
    val mealData: MealData? = null,
    val oapsProfile: OapsProfile? = null,
    val reason: String = "",
    val timeIsUpload: Boolean = false
)

/**
 * Therapy history in AAPS' own models: glucose in mg/dL, insulin in U, durations in ms. Lists are sorted by time and
 * keep invalid and priming records, so that the audit can count them; dosing arithmetic reads the `usable*` views.
 *
 * Records from before [windowStartMs] stay in the lists, because the first cycles need their insulin on board.
 */
class HistoricalDataset(
    val source: DatasetSource,
    val label: String,
    val zoneId: String,
    val windowStartMs: Long,
    val windowEndMs: Long,
    glucose: List<GV> = emptyList(),
    boluses: List<BS> = emptyList(),
    carbs: List<CA> = emptyList(),
    tempBasals: List<TB> = emptyList(),
    extendedBoluses: List<EB> = emptyList(),
    effectiveProfiles: List<EPS> = emptyList(),
    profileSwitches: List<PS> = emptyList(),
    tempTargets: List<TT> = emptyList(),
    therapyEvents: List<TE> = emptyList(),
    decisions: List<RecordedDecision> = emptyList(),
    staticProfiles: List<DatedProfile> = emptyList(),
    derivedProfiles: List<DatedProfile> = emptyList(),
    val readerGaps: List<DataGap> = emptyList()
) {

    init {
        require(windowEndMs > windowStartMs) { "Empty dataset window: $windowStartMs..$windowEndMs" }
    }

    val glucose: List<GV> = glucose.sortedBy { it.timestamp }
    val boluses: List<BS> = boluses.sortedBy { it.timestamp }
    val carbs: List<CA> = carbs.sortedBy { it.timestamp }
    val tempBasals: List<TB> = tempBasals.sortedBy { it.timestamp }
    val extendedBoluses: List<EB> = extendedBoluses.sortedBy { it.timestamp }
    val effectiveProfiles: List<EPS> = effectiveProfiles.sortedBy { it.timestamp }
    val profileSwitches: List<PS> = profileSwitches.sortedBy { it.timestamp }
    val tempTargets: List<TT> = tempTargets.sortedBy { it.timestamp }
    val therapyEvents: List<TE> = therapyEvents.sortedBy { it.timestamp }
    val decisions: List<RecordedDecision> = decisions.sortedBy { it.timestampMs }
    val staticProfiles: List<DatedProfile> = staticProfiles.sortedBy { it.startMs }
    val derivedProfiles: List<DatedProfile> = derivedProfiles.sortedBy { it.startMs }

    /** Where glucose or delivery records begin; what was infused before is unknown. */
    val historyStartMs: Long? =
        listOfNotNull(this.glucose.firstOrNull(), this.boluses.firstOrNull(), this.tempBasals.firstOrNull(), this.extendedBoluses.firstOrNull()).minOfOrNull { it.timestamp }

    val profiles: ProfileTimeline by lazy { ProfileTimeline(this) }

    /** Readings the loop could have used, at most one per [MIN_READING_SPACING_MS]: 1-minute sensors are thinned. */
    val usableGlucose: List<GV> by lazy {
        val kept = ArrayList<GV>()
        for (gv in this.glucose) {
            if (!gv.isValid || !gv.value.isFinite() || gv.value !in MIN_GLUCOSE_MGDL..MAX_GLUCOSE_MGDL) continue
            if (kept.isEmpty() || gv.timestamp - kept.last().timestamp >= MIN_READING_SPACING_MS) kept += gv
        }
        kept
    }

    val usableBoluses: List<BS> by lazy {
        this.boluses.filter { it.isValid && it.type != BS.Type.PRIMING && it.amount.isFinite() && it.amount > 0.0 }
    }

    val usableCarbs: List<CA> by lazy { this.carbs.filter { it.isValid && it.amount.isFinite() && it.amount > 0.0 } }

    /** The pump runs one temporary basal at a time, so each one ends when the next begins. */
    val usableTempBasals: List<TB> by lazy {
        endAtSuccessor(
            this.tempBasals.filter { it.isValid && it.type != TB.Type.FAKE_EXTENDED && it.rate.isFinite() && it.rate >= 0.0 },
            { it.end }, { tb, duration -> tb.copy(duration = duration) }
        )
    }

    val usableExtendedBoluses: List<EB> by lazy {
        endAtSuccessor(
            this.extendedBoluses.filter { it.isValid && it.amount.isFinite() && it.amount > 0.0 },
            { it.end },
            { eb, duration -> eb.copy(duration = duration, amount = eb.amount * duration / eb.duration) }
        )
    }

    /** Setting a target ends the one before it for good. */
    val usableTempTargets: List<TT> by lazy {
        endAtSuccessor(this.tempTargets.filter { it.isValid && it.duration > 0 && isTargetRange(it.lowTarget, it.highTarget) }, { it.end }, { tt, duration -> tt.copy(duration = duration) })
    }

    fun <T : TimeStamped> inWindow(records: List<T>): List<T> =
        records.filter { it.timestamp in windowStartMs until windowEndMs }

    val decisionsInWindow: List<RecordedDecision>
        get() = decisions.filter { it.timestampMs in windowStartMs until windowEndMs }

    /** The same history with a narrower window; earlier records stay available as lookback. */
    fun window(startMs: Long = windowStartMs, endMs: Long = windowEndMs): HistoricalDataset =
        HistoricalDataset(
            source, label, zoneId, maxOf(startMs, windowStartMs), minOf(endMs, windowEndMs), glucose, boluses, carbs, tempBasals,
            extendedBoluses, effectiveProfiles, profileSwitches, tempTargets, therapyEvents, decisions, staticProfiles, derivedProfiles, readerGaps
        )

    private fun <T : TimeStamped> endAtSuccessor(records: List<T>, end: (T) -> Long, withDuration: (T, Long) -> T): List<T> {
        // Of two records with one start, the last written is the one the pump ran.
        val distinct = records.filterIndexed { i, r -> i == records.lastIndex || records[i + 1].timestamp != r.timestamp }
        return distinct.mapIndexed { i, r ->
            val next = distinct.getOrNull(i + 1)
            if (next != null && end(r) > next.timestamp) withDuration(r, next.timestamp - r.timestamp) else r
        }
    }

    companion object {

        internal fun isTargetRange(low: Double, high: Double) = low.isFinite() && high.isFinite() && low > 0.0 && high >= low

        /** `GlucoseValueDao` treats anything lower as a sensor error code. */
        const val MIN_GLUCOSE_MGDL = 39.0
        const val MAX_GLUCOSE_MGDL = 600.0
        const val MIN_READING_SPACING_MS = 270_000L
    }
}
