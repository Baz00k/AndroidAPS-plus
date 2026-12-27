package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.lastStarted
import kotlinx.serialization.Serializable

/** [basalUnknownMinutes] had neither a temporary basal nor a profile, so [basalUnits] is too low by their share. */
@Serializable
data class InsulinTotals(
    val basalUnits: Double,
    val bolusUnits: Double,
    val smbUnits: Double,
    val extendedUnits: Double,
    val basalUnknownMinutes: Int
) {

    val totalUnits: Double
        get() = basalUnits + bolusUnits + smbUnits + extendedUnits
}

/** A temporary basal or an extended bolus standing in for one, as an absolute rate. */
data class RunningBasal(
    val rateUph: Double,
    val startMs: Long,
    val endMs: Long
)

/** What the history says was infused, minute by minute. */
class InsulinDelivery(private val dataset: HistoricalDataset) {

    val basalHistory = BasalHistory(dataset.profiles::basalUphAt, dataset.profiles::changesWithinMinute)

    private val tempBasals = dataset.usableTempBasals
    private val emulating = dataset.usableExtendedBoluses.filter { it.isEmulatingTempBasal }
    private val extended = dataset.usableExtendedBoluses.filterNot { it.isEmulatingTempBasal }

    private val firstDeliveryMs: Long? =
        listOfNotNull(tempBasals.firstOrNull()?.timestamp, dataset.usableBoluses.firstOrNull()?.timestamp, dataset.usableExtendedBoluses.firstOrNull()?.timestamp).minOrNull()

    fun runningAt(timeMs: Long): RunningBasal? {
        val tb = tempBasalAt(timeMs)
        val eb = activeExtended(emulating, timeMs)
        if (eb != null && (tb == null || eb.timestamp >= tb.timestamp)) {
            return basalHistory.at(timeMs)?.let { RunningBasal(it + eb.rate, eb.timestamp, eb.end) }
        }
        return tb?.let { absoluteRate(it, timeMs) }?.let { RunningBasal(it, tb.timestamp, tb.end) }
    }

    fun tempBasalAt(timeMs: Long): TB? = lastStarted(tempBasals, timeMs) { it.timestamp }?.takeIf { it.end > timeMs }

    /** When the last temporary basal, or extended bolus standing in for one, started from [startMs] up to but not including [endMs]. */
    fun lastStart(startMs: Long, endMs: Long): Long? =
        listOfNotNull(lastStarted(tempBasals, endMs - 1) { it.timestamp }?.timestamp, lastStarted(emulating, endMs - 1) { it.timestamp }?.timestamp).maxOrNull()?.takeIf { it >= startMs }

    fun basalRateAt(timeMs: Long): Double? = runningAt(timeMs)?.rateUph ?: basalHistory.at(timeMs)

    fun totals(startMs: Long, endMs: Long): InsulinTotals {
        var basal = 0.0
        var unknown = 0
        var extendedUnits = 0.0
        var t = startMs
        while (t < endMs) {
            val step = minOf(VirtualClock.MS_PER_MINUTE, endMs - t)
            val probe = t + step / 2
            val rate = basalRateAt(probe)
            if (rate == null) unknown++ else basal += rate * step / MS_PER_HOUR
            activeExtended(extended, probe)?.let { extendedUnits += it.rate * step / MS_PER_HOUR }
            t += step
        }
        val boluses = dataset.usableBoluses.filter { it.timestamp in startMs until endMs }
        return InsulinTotals(
            basalUnits = basal,
            bolusUnits = boluses.filter { it.type != BS.Type.SMB }.sumOf { it.amount },
            smbUnits = boluses.filter { it.type == BS.Type.SMB }.sumOf { it.amount },
            extendedUnits = extendedUnits,
            basalUnknownMinutes = unknown
        )
    }

    private val dailyTotals = HashMap<Long, Double?>()

    /**
     * The TDD of `OpenAPSSMBPlugin.calculateRawDynIsf`, from nothing later than [timeMs]. Days are rolling here and
     * calendar days there, and a history shorter than the 7 days AAPS insists on is averaged over what it has.
     */
    fun dynamicIsfTdd(timeMs: Long): Double? {
        val first = firstDeliveryMs ?: return null
        val hour = timeMs / MS_PER_HOUR * MS_PER_HOUR
        val days = ((hour - first) / MS_PER_DAY).coerceAtMost(TDD_DAYS)
        if (days < 1) return null
        val dayTotals = (1..days).map { back -> dayTotal(hour - back * MS_PER_DAY) ?: return null }
        val last4h = totals(timeMs - 4 * MS_PER_HOUR, timeMs).totalUnits
        val previous4h = totals(timeMs - 8 * MS_PER_HOUR, timeMs - 4 * MS_PER_HOUR).totalUnits
        val weightedLast8h = (1.4 * last4h + 0.6 * previous4h) * 3
        return (weightedLast8h * 0.33 + dayTotals.average() * 0.34 + dayTotals.first() * 0.33).takeIf { it > 0.0 }
    }

    private fun dayTotal(startMs: Long): Double? = dailyTotals.getOrPut(startMs) {
        totals(startMs, startMs + MS_PER_DAY).takeIf { it.basalUnknownMinutes == 0 }?.totalUnits
    }

    private fun activeExtended(records: List<EB>, timeMs: Long): EB? = lastStarted(records, timeMs) { it.timestamp }?.takeIf { it.end > timeMs }

    private fun absoluteRate(tb: TB, timeMs: Long): Double? =
        if (tb.isAbsolute) tb.rate else basalHistory.at(timeMs)?.let { it * tb.rate / 100.0 }

    private companion object {

        const val MS_PER_HOUR = 3_600_000L
        const val MS_PER_DAY = 24 * MS_PER_HOUR
        const val TDD_DAYS = 7L
    }
}
