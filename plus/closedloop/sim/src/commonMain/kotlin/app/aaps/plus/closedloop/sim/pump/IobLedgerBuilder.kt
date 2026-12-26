package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.iobCalc
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.objects.extensions.iobCalc
import app.aaps.plus.closedloop.sim.clock.VirtualClock

data class AppVisibleLedgerSnapshot(
    val boluses: List<BS>,
    val tempBasals: List<TB>,
    val extendedBoluses: List<EB>
)

object IobLedgerBuilder {

    const val SMB_IOB_TICK_COUNT = 48

    fun buildIobArray(
        nowMs: Long,
        ledger: AppVisibleLedgerSnapshot,
        profile: EffectiveProfile,
        autosensResult: AutosensResult = AutosensResult(ratio = 1.0),
        exerciseMode: Boolean = false,
        halfBasalExerciseTarget: Int = 160,
        isTempTarget: Boolean = false,
        tickCount: Int = SMB_IOB_TICK_COUNT
    ): Array<IobTotal> {
        val lastBolusTime = ledger.boluses
            .filter { it.isValid && it.type != BS.Type.PRIMING && it.amount > 0.0 && it.timestamp <= nowMs }
            .maxOfOrNull { it.timestamp }
            ?: 0L

        return Array(tickCount) { index ->
            val tickTime = nowMs + index * VirtualClock.MS_PER_FIVE_MINUTES
            val normal = computeIobAt(
                tickTime = tickTime,
                boluses = ledger.boluses,
                tempBasals = ledger.tempBasals,
                extendedBoluses = ledger.extendedBoluses,
                profile = profile,
                autosensResult = autosensResult,
                exerciseMode = exerciseMode,
                halfBasalExerciseTarget = halfBasalExerciseTarget,
                isTempTarget = isTempTarget,
                lastBolusTime = lastBolusTime
            )
            val zeroTempTbs = buildZeroTempBasals(nowMs, tickTime, ledger.tempBasals)
            val zeroTempEbs = buildZeroTempExtendedBoluses(nowMs, ledger.extendedBoluses)
            normal.iobWithZeroTemp = computeIobAt(
                tickTime = tickTime,
                boluses = ledger.boluses,
                tempBasals = zeroTempTbs,
                extendedBoluses = zeroTempEbs,
                profile = profile,
                autosensResult = autosensResult,
                exerciseMode = exerciseMode,
                halfBasalExerciseTarget = halfBasalExerciseTarget,
                isTempTarget = isTempTarget,
                lastBolusTime = lastBolusTime
            )
            normal
        }
    }

    fun computeIobAt(
        tickTime: Long,
        boluses: List<BS>,
        tempBasals: List<TB>,
        extendedBoluses: List<EB>,
        profile: EffectiveProfile,
        autosensResult: AutosensResult = AutosensResult(ratio = 1.0),
        exerciseMode: Boolean = false,
        halfBasalExerciseTarget: Int = 160,
        isTempTarget: Boolean = false,
        lastBolusTime: Long = 0L
    ): IobTotal {
        val total = IobTotal(time = tickTime, lastBolusTime = lastBolusTime)

        for (bs in boluses) {
            // ICfg.iobCalcForTreatment checks only t < td, not t >= 0, so future boluses must be excluded here.
            if (bs.timestamp > tickTime) continue
            val contrib = bs.iobCalc(tickTime)
            total.iob += contrib.iobContrib
            total.activity += contrib.activityContrib
        }

        for (tb in tempBasals) {
            if (tb.timestamp >= tickTime) continue
            val tbIob = tb.iobCalc(
                time = tickTime,
                profile = profile,
                lastAutosensResult = autosensResult,
                exerciseMode = exerciseMode,
                halfBasalExerciseTarget = halfBasalExerciseTarget,
                isTempTarget = isTempTarget
            )
            total.basaliob += tbIob.basaliob
            total.iob += tbIob.basaliob
            total.activity += tbIob.activity
            total.netbasalinsulin += tbIob.netbasalinsulin
            total.hightempinsulin += tbIob.hightempinsulin
            total.netInsulin += tbIob.netInsulin
        }

        for (eb in extendedBoluses) {
            if (eb.timestamp >= tickTime) continue
            // Extended boluses that emulate a temp basal are accounted once through tempBasals when converted.
            if (eb.isEmulatingTempBasal && tempBasals.any { it.isValid && it.timestamp == eb.timestamp && it.type == TB.Type.FAKE_EXTENDED }) {
                continue
            }
            val ebIob = eb.iobCalc(
                time = tickTime,
                profile = profile,
                lastAutosensResult = autosensResult,
                exerciseMode = exerciseMode,
                halfBasalExerciseTarget = halfBasalExerciseTarget,
                isTempTarget = isTempTarget
            )
            total.iob += ebIob.iob
            total.activity += ebIob.activity
            total.extendedBolusInsulin += ebIob.extendedBolusInsulin
        }

        return total
    }

    private fun buildZeroTempBasals(nowMs: Long, tickTime: Long, tempBasals: List<TB>): List<TB> {
        val result = mutableListOf<TB>()
        for (tb in tempBasals) {
            if (!tb.isValid || tb.timestamp >= nowMs) continue
            val clampedEnd = minOf(tb.end, nowMs)
            val clampedDuration = clampedEnd - tb.timestamp
            if (clampedDuration > 0L) {
                result += tb.copy(duration = clampedDuration)
            }
        }
        val futureDuration = tickTime - nowMs
        if (futureDuration > 0L) {
            result += TB(
                timestamp = nowMs,
                utcOffset = 0L,
                type = TB.Type.NORMAL,
                isAbsolute = true,
                rate = 0.0,
                duration = futureDuration
            )
        }
        return result
    }

    private fun buildZeroTempExtendedBoluses(nowMs: Long, extendedBoluses: List<EB>): List<EB> {
        val result = mutableListOf<EB>()
        for (eb in extendedBoluses) {
            if (!eb.isValid || eb.timestamp >= nowMs) continue
            val clampedEnd = minOf(eb.end, nowMs)
            val clampedDuration = clampedEnd - eb.timestamp
            if (clampedDuration > 0L) {
                val fraction = clampedDuration.toDouble() / eb.duration.toDouble()
                result += eb.copy(duration = clampedDuration, amount = eb.amount * fraction)
            }
        }
        return result
    }
}
