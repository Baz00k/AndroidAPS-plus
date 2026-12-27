package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.iobCalc
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.objects.extensions.combine
import app.aaps.core.objects.extensions.iobCalc
import app.aaps.core.objects.extensions.plus
import app.aaps.core.objects.extensions.round
import app.aaps.plus.closedloop.sim.clock.VirtualClock

data class AppVisibleLedgerSnapshot(
    val boluses: List<BS>,
    val tempBasals: List<TB>,
    val extendedBoluses: List<EB>
)

object IobLedgerBuilder {

    const val SMB_IOB_TICK_COUNT = 48
    const val DEFAULT_BOLUS_SNOOZE_DIVISOR = 2.0
    const val MAX_CLOCK_SKEW_MS = 15 * VirtualClock.MS_PER_MINUTE

    fun buildIobArray(
        nowMs: Long,
        ledger: AppVisibleLedgerSnapshot,
        profile: EffectiveProfile,
        autosensResult: AutosensResult = AutosensResult(ratio = 1.0),
        exerciseMode: Boolean = false,
        halfBasalExerciseTarget: Int = 160,
        isTempTarget: Boolean = false,
        tickCount: Int = SMB_IOB_TICK_COUNT,
        bolusSnoozeDivisor: Double = DEFAULT_BOLUS_SNOOZE_DIVISOR
    ): Array<IobTotal> {
        val normalizedBoluses = normalizeBolusesForClockSkew(nowMs, ledger.boluses)
        val clampedTbs = clampTempBasalsToNow(nowMs, ledger.tempBasals)
        val clampedEbs = clampExtendedBolusesToNow(nowMs, ledger.extendedBoluses)
        val normalEbs = clampedEbs.filter { !it.isEmulatingTempBasal }
        val emulatingEbs = clampedEbs.filter { it.isEmulatingTempBasal }

        val lastBolusTime = normalizedBoluses
            .filter { it.isValid && it.type != BS.Type.PRIMING && it.amount > 0.0 }
            .maxOfOrNull { it.timestamp }
            ?: 0L

        val profileDiaHours = maxOf(5.0, profile.iCfg.dia)
        val snoozeScale = if (bolusSnoozeDivisor > 0.0 && bolusSnoozeDivisor < 1.0) 1.0 / bolusSnoozeDivisor else 1.0
        val profileCutoffMs = nowMs - (profileDiaHours * snoozeScale * 3_600_000.0).toLong() - 30 * VirtualClock.MS_PER_MINUTE
        // Respect each bolus's own iCfg.dia so a historical 9h-DIA bolus survives a switch to a 5h-DIA profile.
        val activeBoluses = normalizedBoluses.filter { bs ->
            val bsDiaHours = maxOf(5.0, bs.iCfg.dia)
            val bsCutoffMs = nowMs - (bsDiaHours * snoozeScale * 3_600_000.0).toLong() - 30 * VirtualClock.MS_PER_MINUTE
            bs.timestamp >= bsCutoffMs
        }
        val activeTbs = clampedTbs.filter { it.end >= profileCutoffMs }
        val activeNormalEbs = normalEbs.filter { it.end >= profileCutoffMs }
        val activeEmulatingEbs = emulatingEbs.filter { it.end >= profileCutoffMs }

        return Array(tickCount) { index ->
            val tickTime = nowMs + index * VirtualClock.MS_PER_FIVE_MINUTES
            val bolusIob = computeBolusAndNormalEbIobAt(
                tickTime = tickTime,
                boluses = activeBoluses,
                normalExtendedBoluses = activeNormalEbs,
                profile = profile,
                bolusSnoozeDivisor = bolusSnoozeDivisor,
                lastBolusTime = lastBolusTime
            ).round()

            val basalIob = computeBasalIobAt(
                tickTime = tickTime,
                tempBasals = activeTbs,
                emulatingExtendedBoluses = activeEmulatingEbs,
                profile = profile,
                autosensResult = autosensResult,
                exerciseMode = exerciseMode,
                halfBasalExerciseTarget = halfBasalExerciseTarget,
                isTempTarget = isTempTarget
            ).round()

            val basalWithZeroTemp = basalIob.copy()
            // Matches IobCobCalculatorPlugin.kt:350-363: expected zero temp starts at now + 1m for 240m.
            val zeroTempStart = nowMs + VirtualClock.MS_PER_MINUTE
            if (zeroTempStart < tickTime) {
                val futureZeroTemp = TB(
                    timestamp = zeroTempStart,
                    utcOffset = 0L,
                    type = TB.Type.NORMAL,
                    isAbsolute = true,
                    rate = 0.0,
                    duration = 240 * VirtualClock.MS_PER_MINUTE
                )
                basalWithZeroTemp.plus(
                    futureZeroTemp.iobCalc(
                        time = tickTime,
                        profile = profile,
                        lastAutosensResult = autosensResult,
                        exerciseMode = exerciseMode,
                        halfBasalExerciseTarget = halfBasalExerciseTarget,
                        isTempTarget = isTempTarget
                    )
                )
            }

            basalIob.iobWithZeroTemp = IobTotal.combine(bolusIob, basalWithZeroTemp).round()
            IobTotal.combine(bolusIob, basalIob).round()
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
        lastBolusTime: Long = 0L,
        bolusSnoozeDivisor: Double = DEFAULT_BOLUS_SNOOZE_DIVISOR
    ): IobTotal {
        val bolusIob = computeBolusAndNormalEbIobAt(
            tickTime = tickTime,
            boluses = boluses.filter { it.timestamp <= tickTime },
            normalExtendedBoluses = extendedBoluses.filter { !it.isEmulatingTempBasal },
            profile = profile,
            bolusSnoozeDivisor = bolusSnoozeDivisor,
            lastBolusTime = lastBolusTime
        ).round()
        val basalIob = computeBasalIobAt(
            tickTime = tickTime,
            tempBasals = tempBasals,
            emulatingExtendedBoluses = extendedBoluses.filter { it.isEmulatingTempBasal },
            profile = profile,
            autosensResult = autosensResult,
            exerciseMode = exerciseMode,
            halfBasalExerciseTarget = halfBasalExerciseTarget,
            isTempTarget = isTempTarget
        ).round()
        return IobTotal.combine(bolusIob, basalIob).round()
    }

    private fun computeBolusAndNormalEbIobAt(
        tickTime: Long,
        boluses: List<BS>,
        normalExtendedBoluses: List<EB>,
        profile: EffectiveProfile,
        bolusSnoozeDivisor: Double,
        lastBolusTime: Long
    ): IobTotal {
        val total = IobTotal(time = tickTime, lastBolusTime = lastBolusTime)
        for (bs in boluses) {
            if (!bs.isValid || bs.type == BS.Type.PRIMING || bs.timestamp > tickTime) continue
            val contrib = bs.iobCalc(tickTime)
            total.iob += contrib.iobContrib
            total.activity += contrib.activityContrib
            if (bs.type != BS.Type.SMB && bolusSnoozeDivisor > 0.0) {
                val snoozeTime = bs.timestamp + ((tickTime - bs.timestamp) * bolusSnoozeDivisor).toLong()
                total.bolussnooze += bs.iobCalc(snoozeTime).iobContrib
            }
        }
        for (eb in normalExtendedBoluses) {
            if (!eb.isValid || eb.timestamp >= tickTime) continue
            total.plus(eb.iobCalc(tickTime, profile))
        }
        return total
    }

    private fun computeBasalIobAt(
        tickTime: Long,
        tempBasals: List<TB>,
        emulatingExtendedBoluses: List<EB>,
        profile: EffectiveProfile,
        autosensResult: AutosensResult,
        exerciseMode: Boolean,
        halfBasalExerciseTarget: Int,
        isTempTarget: Boolean
    ): IobTotal {
        val total = IobTotal(time = tickTime)
        for (tb in tempBasals) {
            if (!tb.isValid || tb.timestamp >= tickTime) continue
            total.plus(
                tb.iobCalc(
                    time = tickTime,
                    profile = profile,
                    lastAutosensResult = autosensResult,
                    exerciseMode = exerciseMode,
                    halfBasalExerciseTarget = halfBasalExerciseTarget,
                    isTempTarget = isTempTarget
                )
            )
        }
        for (eb in emulatingExtendedBoluses) {
            if (!eb.isValid || eb.timestamp >= tickTime) continue
            if (tempBasals.any { it.isValid && it.timestamp == eb.timestamp && it.type == TB.Type.FAKE_EXTENDED }) {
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
            total.basaliob += ebIob.iob
            total.activity += ebIob.activity
            total.netbasalinsulin += ebIob.extendedBolusInsulin
            total.hightempinsulin += ebIob.extendedBolusInsulin
            total.netInsulin += ebIob.extendedBolusInsulin
        }
        return total
    }

    /**
     * Reconciled boluses from a slightly fast pump clock (<= MAX_CLOCK_SKEW_MS ahead of nowMs) are
     * clamped to nowMs once so iobArray[0] and lastBolusTime stay consistent across all 48 ticks.
     * Records further in the future are excluded uniformly across every tick.
     */
    internal fun normalizeBolusesForClockSkew(nowMs: Long, boluses: List<BS>): List<BS> =
        boluses.mapNotNull { bs ->
            when {
                bs.timestamp <= nowMs -> bs
                bs.timestamp <= nowMs + MAX_CLOCK_SKEW_MS -> bs.copy(timestamp = nowMs)
                else -> null
            }
        }

    internal fun clampTempBasalsToNow(nowMs: Long, tempBasals: List<TB>): List<TB> {
        val result = mutableListOf<TB>()
        for (tb in tempBasals) {
            if (!tb.isValid) continue
            val effectiveStart = when {
                tb.timestamp < nowMs -> tb.timestamp
                tb.timestamp <= nowMs + MAX_CLOCK_SKEW_MS -> {
                    val shiftedStart = tb.timestamp - (tb.timestamp - nowMs)
                    val endClamped = minOf(tb.end - (tb.timestamp - nowMs), nowMs)
                    if (endClamped <= shiftedStart) continue else shiftedStart
                }
                else -> continue
            }
            val clampedDuration = minOf(tb.end, nowMs) - effectiveStart
            if (clampedDuration > 0L) {
                result += tb.copy(timestamp = effectiveStart, duration = clampedDuration)
            }
        }
        return result
    }

    internal fun clampExtendedBolusesToNow(nowMs: Long, extendedBoluses: List<EB>): List<EB> {
        val result = mutableListOf<EB>()
        for (eb in extendedBoluses) {
            if (!eb.isValid || eb.timestamp >= nowMs) continue
            val clampedDuration = minOf(eb.end, nowMs) - eb.timestamp
            if (clampedDuration > 0L) {
                val fraction = clampedDuration.toDouble() / eb.duration.toDouble()
                result += eb.copy(duration = clampedDuration, amount = eb.amount * fraction)
            }
        }
        return result
    }
}
