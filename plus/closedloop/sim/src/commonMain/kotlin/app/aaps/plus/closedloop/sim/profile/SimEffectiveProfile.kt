package app.aaps.plus.closedloop.sim.profile

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.PureProfile
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import kotlinx.serialization.json.JsonObject

class SimEffectiveProfile(
    private val config: ProfileConfig,
    private val clock: VirtualClock
) : EffectiveProfile, PumpProfile {

    private val sortedBasal = config.basalSchedule.sortedBy { it.timeAsSeconds }

    override val iCfg: ICfg = ICfg(
        insulinLabel = "SimInsulin",
        peak = config.peakMinutes,
        dia = config.diaHours,
        concentration = 1.0
    )

    override val units: GlucoseUnit = GlucoseUnit.MGDL
    override val percentage: Int = 100
    override val timeshift: Int = 0

    override fun toPump(): PumpProfile = this

    override fun isValid(
        from: String,
        pump: Pump,
        config: Config,
        rh: TextResolver,
        notificationManager: NotificationManager,
        hardLimits: HardLimits,
        sendNotifications: Boolean
    ): Profile.ValidityCheck = Profile.ValidityCheck(isValid = true)

    override fun isEqual(profile: Profile, ignoreName: Boolean): Boolean = profile === this

    override fun getBasal(): Double = getBasal(clock.nowMs)

    override fun getBasal(timestamp: Long): Double =
        getBasalTimeFromMidnight(clock.secondsFromMidnight(timestamp))

    override fun getBasalTimeFromMidnight(timeAsSeconds: Int): Double {
        if (sortedBasal.isEmpty()) return 0.0
        var chosen = sortedBasal.first().value
        for (entry in sortedBasal) {
            if (entry.timeAsSeconds <= timeAsSeconds) chosen = entry.value else break
        }
        return chosen
    }

    override fun getIc(): Double = config.carbRatio
    override fun getIc(timestamp: Long): Double = config.carbRatio
    override fun getIcTimeFromMidnight(timeAsSeconds: Int): Double = config.carbRatio

    override fun getIsfMgdl(caller: String): Double = config.isfMgdl
    override fun getProfileIsfMgdl(): Double = config.isfMgdl
    override fun getIsfMgdlTimeFromMidnight(timeAsSeconds: Int): Double = config.isfMgdl

    override fun getTargetMgdl(): Double = (config.targetMinMgdl + config.targetMaxMgdl) / 2.0
    override fun getTargetLowMgdl(): Double = config.targetMinMgdl
    override fun getTargetLowMgdl(timestamp: Long): Double = config.targetMinMgdl
    override fun getTargetHighMgdl(): Double = config.targetMaxMgdl
    override fun getTargetHighMgdl(timestamp: Long): Double = config.targetMaxMgdl
    override fun getTargetLowMgdlTimeFromMidnight(timeAsSeconds: Int): Double = config.targetMinMgdl
    override fun getTargetHighMgdlTimeFromMidnight(timeAsSeconds: Int): Double = config.targetMaxMgdl

    override fun getIcList(rh: TextResolver, dateUtil: DateUtil): String = ""
    override fun getIsfList(rh: TextResolver, dateUtil: DateUtil): String = ""
    override fun getBasalList(rh: TextResolver, dateUtil: DateUtil): String = ""
    override fun getTargetList(rh: TextResolver, dateUtil: DateUtil): String = ""

    override fun convertToNonCustomizedProfile(dateUtil: DateUtil): PureProfile =
        throw UnsupportedOperationException("SimEffectiveProfile does not export PureProfile")

    override fun toPureNsJson(dateUtil: DateUtil): JsonObject = JsonObject(emptyMap())

    override fun getMaxDailyBasal(): Double = config.resolvedMaxDailyBasalUph()

    override fun baseBasalSum(): Double {
        if (sortedBasal.isEmpty()) return 0.0
        var total = 0.0
        for (i in sortedBasal.indices) {
            val start = sortedBasal[i].timeAsSeconds
            val end = if (i + 1 < sortedBasal.size) sortedBasal[i + 1].timeAsSeconds else 86_400
            total += sortedBasal[i].value * (end - start) / 3600.0
        }
        return total
    }

    override fun percentageBasalSum(): Double = baseBasalSum()

    override fun getBasalValues(): Array<Profile.ProfileValue> =
        sortedBasal.map { Profile.ProfileValue(it.timeAsSeconds, it.value) }.toTypedArray()

    override fun getIcsValues(): Array<Profile.ProfileValue> =
        arrayOf(Profile.ProfileValue(0, config.carbRatio))

    override fun getIsfsMgdlValues(): Array<Profile.ProfileValue> =
        arrayOf(Profile.ProfileValue(0, config.isfMgdl))

    override fun getSingleTargetsMgdl(): Array<Profile.ProfileValue> =
        arrayOf(Profile.ProfileValue(0, getTargetMgdl()))
}
