package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.data.ProfileSchedule
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry

/** Basal by timestamp over the whole history: insulin on board spans hours in which another profile may have run. */
class BasalHistory(private val basalUphAt: (Long) -> Double?, private val changesWithinMinute: (Long) -> Boolean) {

    private val byMinute = HashMap<Long, Double?>()

    fun at(timeMs: Long): Double? {
        val minute = timeMs / VirtualClock.MS_PER_MINUTE
        return if (changesWithinMinute(minute)) basalUphAt(timeMs) else byMinute.getOrPut(minute) { basalUphAt(timeMs) }
    }
}

/**
 * The profile active at [nowMs]. It answers earlier timestamps from [basalHistory], and later ones from its own
 * schedule, because the cycle cannot know of a switch still to come.
 */
class HistoricalEffectiveProfile(
    private val active: SimEffectiveProfile,
    private val basalHistory: BasalHistory,
    override val iCfg: ICfg,
    private val nowMs: Long
) : EffectiveProfile by active {

    override fun getBasal(timestamp: Long): Double = (if (timestamp > nowMs) null else basalHistory.at(timestamp)) ?: active.getBasal(timestamp)
    override fun insulinConcentration(): Double = iCfg.concentration
}

internal fun ProfileSchedule.toProfileConfig(secondsFromMidnight: Int, targetsMgdl: Pair<Double, Double>?, limits: ProfileConfig): ProfileConfig =
    limits.copy(
        basalSchedule = basalSteps().map { (start, rate) -> ScheduleEntry(start, rate) },
        isfMgdl = isfMgdl(secondsFromMidnight),
        carbRatio = carbRatio(secondsFromMidnight),
        targetMinMgdl = targetsMgdl?.first ?: targetLowMgdl(secondsFromMidnight),
        targetMaxMgdl = targetsMgdl?.second ?: targetHighMgdl(secondsFromMidnight),
        diaHours = iCfg.dia,
        peakMinutes = iCfg.peak
    )
