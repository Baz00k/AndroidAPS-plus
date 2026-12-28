package app.aaps.plus.closedloop.sim.mpc

import app.aaps.core.data.model.BS
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.extensions.toTemporaryBasal
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleRequest
import app.aaps.plus.closedloop.core.HovorkaCycleResult
import app.aaps.plus.closedloop.core.HovorkaMpcController
import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment
import app.aaps.plus.closedloop.core.estimator.DeliveredBolus
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.model.InsulinFormulation
import app.aaps.plus.closedloop.core.model.SubjectPersonalizationInput
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.pump.AppVisibleLedgerSnapshot
import app.aaps.plus.closedloop.sim.pump.IobLedgerBuilder
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import kotlin.math.max

class HovorkaMpcControllerAdapter(
    private val bodyWeightKg: Double = DEFAULT_BODY_WEIGHT_KG,
    private val config: HovorkaControllerConfig = HovorkaControllerConfig(),
    private val allowOldData: Boolean = false,
    private val rerunOnStaleGap: Boolean = false,
    private val unknownPriorHistory: Boolean = false,
    nanoTimeProvider: () -> Long = { System.nanoTime() }
) : ControllerUnderTest {

    private val core = HovorkaMpcController(config, nanoTimeProvider)
    var lastCycleResult: HovorkaCycleResult? = null
        private set

    override val id: String = ID

    override fun onRestart() {
        core.onRestart()
    }

    fun onInfusionSetChanged() {
        core.onInfusionSetChanged()
    }

    override fun decide(input: CycleInput): ControllerDecision {
        if (!isInputFinite(input)) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "INVALID_INPUT",
                reason = "Hovorka MPC adapter rejected non-finite or invalid input"
            )
        }

        val nowMs = input.evaluationTimeMs
        val ageMs = nowMs - input.glucoseStatus.date
        val futureDated = input.glucoseStatus.date > nowMs + config.safety.maxFutureSkewMs
        val staleReading = !allowOldData && !rerunOnStaleGap &&
            (input.glucoseStatus.date <= 0L || ageMs > PROVIDER_STALE_CUTOFF_MS || futureDated)
        val noNewBg = !rerunOnStaleGap && (input.gapActive || !input.isNewReading)

        if (noNewBg) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "NO_NEW_BG",
                reason = "No new CGM reading (gap or already processed)"
            )
        }
        if (staleReading) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "STALE_PROVIDER_CUTOFF",
                reason = "CGM reading older than 7m GlucoseStatusCalculatorSMB cutoff"
            )
        }

        val cfg = input.profileConfig
        val ctrl = input.controllerConfig
        val iCfg = input.effectiveProfile.iCfg
        val peakMin = if (iCfg.isUsable) iCfg.peak else cfg.peakMinutes
        val diaHours = if (iCfg.isUsable) iCfg.dia else cfg.diaHours
        val targetMid = 0.5 * (cfg.targetMinMgdl + cfg.targetMaxMgdl)
        val configuredTdd = if (ctrl.tdd.isFinite() && ctrl.tdd > 0.0) {
            ctrl.tdd
        } else {
            24.0 * input.scheduledBasalUph + 180.0 / max(1.0, cfg.carbRatio)
        }

        val insulinHistory = buildDeliveredHistory(
            nowMs = nowMs,
            ledger = input.deliveredLedger,
            profile = input.effectiveProfile,
            historyStartMs = input.historyStartMs
        )
        val carbs = input.announcedCarbs
            .filter { it.timeMs <= nowMs && it.grams.isFinite() && it.grams > 0.0 }
            .map { AnnouncedCarb(it.timeMs, it.grams) }

        val lastBolusTime = input.iobArray.firstOrNull()?.lastBolusTime ?: 0L
        val currentAppIob = input.iobArray.firstOrNull()?.iob ?: 0.0
        val currentAppIobActivity = input.iobArray.firstOrNull()?.activity ?: 0.0
        val smbEnabled = input.microBolusAllowed &&
            !input.tempBasalFallback &&
            (ctrl.enableSmbAlways ||
                (ctrl.enableSmbWithCob && (input.mealData.mealCOB > 0.0 || carbs.any { nowMs - it.timeMs <= 4L * 3_600_000L })) ||
                (ctrl.enableSmbAfterCarbs && input.mealData.carbs > 0.0))

        val request = HovorkaCycleRequest(
            nowMs = nowMs,
            personalization = SubjectPersonalizationInput(
                bodyWeightKg = bodyWeightKg,
                configuredTddUnits = configuredTdd,
                scheduledBasalUph = input.scheduledBasalUph,
                isfMgdlPerU = cfg.isfMgdl,
                carbRatioGPerU = cfg.carbRatio,
                targetGlucoseMgdl = targetMid,
                insulinFormulation = InsulinFormulation(
                    peakMinutes = peakMin,
                    diaHours = diaHours,
                    concentration = if (iCfg.concentration.isFinite() && iCfg.concentration > 0.0) iCfg.concentration else 1.0
                )
            ),
            measurement = EstimatorMeasurement(
                timeMs = nowMs,
                glucoseMgdl = if (input.gapActive) null else input.glucoseStatus.glucose,
                isNewReading = input.isNewReading,
                gapActive = input.gapActive,
                flatBGsDetected = input.flatBGsDetected,
                readingTimeMs = input.glucoseStatus.date.takeIf { it > 0L },
                deltaMgdlPer5Min = if (input.gapActive) null else input.glucoseStatus.delta,
                shortAvgDeltaMgdlPer5Min = if (input.gapActive) null else input.glucoseStatus.shortAvgDelta
            ),
            insulinHistory = insulinHistory,
            announcedCarbs = carbs,
            targetMinMgdl = cfg.targetMinMgdl,
            targetMaxMgdl = cfg.targetMaxMgdl,
            constraints = MpcConstraints(
                scheduledBasalUph = input.scheduledBasalUph,
                maxBasalUph = cfg.maxBasalUph,
                maxDailyBasalUph = cfg.resolvedMaxDailyBasalUph(),
                maxDailySafetyMultiplier = cfg.maxDailySafetyMultiplier,
                currentBasalSafetyMultiplier = cfg.currentBasalSafetyMultiplier,
                maxBolusUnits = cfg.maxBolusUnits,
                maxIobUnits = cfg.maxIobUnits,
                currentAppIobUnits = currentAppIob,
                basalStepUph = cfg.basalStepUph,
                bolusStepUnits = cfg.bolusStepUnits,
                smbAllowed = smbEnabled,
                tempBasalFallback = input.tempBasalFallback,
                smbIntervalMinutes = ctrl.smbIntervalMinutes,
                lastBolusTimeMs = lastBolusTime,
                maxSmbBasalMinutes = ctrl.maxSmbBasalMinutes,
                currentTempRateUph = input.currentTemp.rate,
                currentTempRemainingMinutes = input.currentTemp.duration
            ),
            unknownPriorHistory = unknownPriorHistory,
            appIobActivityUPerMin = currentAppIobActivity
        )

        val result = core.step(request)
        lastCycleResult = result
        val cmd = result.command
        return ControllerDecision(
            rateUph = cmd.rateUph,
            durationMinutes = cmd.durationMinutes,
            bolusUnits = cmd.bolusUnits,
            eventualBg = cmd.eventualBgMgdl,
            targetBg = cmd.targetBgMgdl,
            insulinReq = cmd.insulinReqUnits,
            limitingFactor = cmd.limitingFactor,
            reason = cmd.reason,
            valid = cmd.valid
        )
    }

    internal fun buildDeliveredHistory(
        nowMs: Long,
        ledger: AppVisibleLedgerSnapshot?,
        profile: EffectiveProfile,
        historyStartMs: Long?
    ): DeliveredInsulinHistory {
        val scheduledLookup: (Long) -> Double = { t -> profile.getBasal(t) }
        if (ledger == null) {
            return DeliveredInsulinHistory(
                boluses = emptyList(),
                basalSegments = emptyList(),
                scheduledBasalLookup = scheduledLookup,
                historyStartMs = historyStartMs
            )
        }

        val lookbackStartMs = nowMs - (config.estimator.historyLookbackMinutes.toLong() + 30L) * VirtualClock.MS_PER_MINUTE
        val normalizedBoluses = IobLedgerBuilder.normalizeBolusesForClockSkew(nowMs, ledger.boluses)
            .filter { bs ->
                bs.isValid &&
                    bs.type != BS.Type.PRIMING &&
                    bs.amount.isFinite() &&
                    bs.amount > 0.0 &&
                    bs.timestamp in lookbackStartMs..nowMs
            }
            .map { bs -> DeliveredBolus(bs.timestamp, bs.amount, bs.type == BS.Type.SMB) }

        val clampedTbs = IobLedgerBuilder.clampTempBasalsToNow(nowMs, ledger.tempBasals)
            .filter { it.isValid && it.end > lookbackStartMs && it.timestamp < nowMs }
        val clampedEbs = IobLedgerBuilder.clampExtendedBolusesToNow(nowMs, ledger.extendedBoluses)
            .filter { it.isValid && it.end > lookbackStartMs && it.timestamp < nowMs }
        val emulatingEbs = clampedEbs.filter { it.isEmulatingTempBasal }
        val normalEbs = clampedEbs.filterNot { it.isEmulatingTempBasal }

        // Build non-overlapping segments ONLY where a TBR or extended bolus overrides/augments
        // the scheduled basal; pure scheduled-basal gaps stay delegated to scheduledBasalLookup.
        val boundaries = sortedSetOf<Long>()
        for (tb in clampedTbs) {
            boundaries += max(lookbackStartMs, tb.timestamp)
            boundaries += minOf(nowMs, tb.end)
        }
        for (eb in clampedEbs) {
            boundaries += max(lookbackStartMs, eb.timestamp)
            boundaries += minOf(nowMs, eb.end)
        }
        val pts = boundaries.toList()
        val segments = mutableListOf<DeliveredBasalSegment>()
        for (i in 0 until pts.size - 1) {
            val s = pts[i]
            val e = pts[i + 1]
            if (e <= s) continue
            val mid = s + (e - s) / 2L
            val activeTb = clampedTbs
                .filter { mid >= it.timestamp && mid < it.end }
                .maxByOrNull { it.timestamp }
            val activeEmul = emulatingEbs
                .filter { mid >= it.timestamp && mid < it.end }
                .maxByOrNull { it.timestamp }
            val extraEbRate = normalEbs
                .filter { mid >= it.timestamp && mid < it.end }
                .sumOf { it.rate }
            if (activeTb == null && activeEmul == null && extraEbRate <= 0.0) continue

            val useEmul = activeEmul != null && (activeTb == null || activeEmul.timestamp >= activeTb.timestamp)
            val dependsOnSchedule = useEmul || (activeTb != null && !activeTb.isAbsolute) || (activeTb == null && extraEbRate > 0.0)
            fun rateAt(t: Long): Double {
                val baseRate = when {
                    useEmul -> activeEmul.toTemporaryBasal(profile).convertedToAbsolute(t, profile)
                    activeTb != null -> activeTb.convertedToAbsolute(t, profile)
                    else -> profile.getBasal(t)
                }
                return max(0.0, baseRate + extraEbRate)
            }

            if (!dependsOnSchedule) {
                val totalRate = rateAt(mid)
                if (totalRate.isFinite()) segments += DeliveredBasalSegment(s, e, totalRate)
            } else {
                // Split schedule-dependent overrides (percent TBR, emulating or additive EB) across
                // diurnal basal boundaries so each minute uses its true scheduled basal.
                var segStart = s
                var segRate = rateAt(s)
                var cursor = s + VirtualClock.MS_PER_MINUTE
                while (cursor < e) {
                    val r = rateAt(cursor)
                    if (kotlin.math.abs(r - segRate) > 1e-9) {
                        if (segRate.isFinite()) segments += DeliveredBasalSegment(segStart, cursor, segRate)
                        segStart = cursor
                        segRate = r
                    }
                    cursor += VirtualClock.MS_PER_MINUTE
                }
                if (segRate.isFinite()) segments += DeliveredBasalSegment(segStart, e, segRate)
            }
        }

        return DeliveredInsulinHistory(
            boluses = normalizedBoluses,
            basalSegments = segments,
            scheduledBasalLookup = scheduledLookup,
            historyStartMs = historyStartMs
        )
    }

    private fun isInputFinite(input: CycleInput): Boolean {
        if (input.iobArray.isEmpty()) return false
        val gs = input.glucoseStatus
        if (!gs.glucose.isFinite() || !gs.delta.isFinite() || !gs.shortAvgDelta.isFinite() ||
            !gs.longAvgDelta.isFinite() || !gs.noise.isFinite()
        ) return false
        if (!input.gapActive && gs.glucose <= 0.0) return false
        if (!input.scheduledBasalUph.isFinite() || input.scheduledBasalUph < 0.0) return false
        if (!input.autosensRatio.isFinite() || input.autosensRatio <= 0.0) return false
        if (!input.profileConfig.isfMgdl.isFinite() || input.profileConfig.isfMgdl <= 0.0) return false
        if (!input.profileConfig.carbRatio.isFinite() || input.profileConfig.carbRatio <= 0.0) return false
        if (!input.currentTemp.rate.isFinite()) return false
        if (!input.mealData.carbs.isFinite() || !input.mealData.mealCOB.isFinite()) return false
        return input.iobArray.all { tick ->
            tick.iob.isFinite() && tick.activity.isFinite() &&
                (tick.iobWithZeroTemp?.let { zt -> zt.iob.isFinite() && zt.activity.isFinite() } ?: true)
        }
    }

    companion object {

        const val ID: String = "hovorka-mpc-v1"
        const val DEFAULT_BODY_WEIGHT_KG: Double = 75.0
        const val PROVIDER_STALE_CUTOFF_MS: Long = 7 * VirtualClock.MS_PER_MINUTE
    }
}
