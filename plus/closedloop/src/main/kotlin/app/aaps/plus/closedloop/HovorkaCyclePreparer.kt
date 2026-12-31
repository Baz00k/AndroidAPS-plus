package app.aaps.plus.closedloop

import app.aaps.core.data.model.getPassedDurationToTimeInMinutes
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.SmbSwitch
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.interfaces.utils.MidnightTime
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.extensions.target
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleRequest
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaPersonalization
import app.aaps.plus.closedloop.core.model.InsulinFormulation
import app.aaps.plus.closedloop.core.model.SubjectPersonalizationInput
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal sealed interface CyclePreparationResult {

    data class Ready(val cycle: PreparedHovorkaCycle) : CyclePreparationResult

    data class Aborted(val reason: String) : CyclePreparationResult
}

internal data class PreparedHovorkaCycle(
    val nowMs: Long,
    val glucoseStatus: GlucoseStatusSMB,
    val scheduledBasalUph: Double,
    val targetBgMgdl: Double,
    val currentTemp: CurrentTemp,
    val iobTotal: IobTotal,
    val mealData: MealData,
    val inputConstraints: ConstraintObject<Double>,
    val constraints: MpcConstraints,
    val request: HovorkaCycleRequest,
    val latestSiteChangeMs: Long?,
    /** Why this cycle runs on the safe fallback (basal capped, no SMB), or null when it does not. */
    val safeFallbackReason: String? = null
)

/**
 * Read-only cycle input assembly and post-quantisation command validation shared between
 * [HovorkaMpcPlugin] and [app.aaps.plus.closedloop.shadow.HovorkaMpcShadowPlugin].
 */
internal class HovorkaCyclePreparer(
    private val aapsLogger: AAPSLogger,
    private val rh: TextResolver,
    private val preferences: Preferences,
    private val hardLimits: HardLimits,
    private val glucoseStatusCalculator: GlucoseStatusCalculatorSMB,
    private val constraintsChecker: ConstraintsChecker,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val iobCobCalculator: IobCobCalculator,
    private val dateUtil: DateUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val persistenceLayer: PersistenceLayer,
    private val bgQualityCheck: BgQualityCheck,
    private val ch: ConcentrationHelper,
    private val historyReader: AapsHistoryReader,
    private val controllerConfig: HovorkaControllerConfig,
    private val smbSwitch: SmbSwitch
) {

    fun getValidatedGlucoseStatus(allowOldData: Boolean): GlucoseStatusSMB? {
        val raw = try {
            glucoseStatusCalculator.getGlucoseStatusData(allowOldData)
        } catch (e: IllegalArgumentException) {
            aapsLogger.error(LTag.APS, "Rejected non-finite glucose status: ${e.message}")
            return null
        } ?: return null

        if (!raw.glucose.isFinite() || raw.glucose <= 0.0 ||
            !raw.delta.isFinite() || !raw.shortAvgDelta.isFinite() ||
            !raw.longAvgDelta.isFinite() || !raw.noise.isFinite()
        ) {
            aapsLogger.error(LTag.APS, "Rejected invalid glucose status: $raw")
            return null
        }
        return raw
    }

    fun currentPumpIdentity(): Pair<PumpType?, String?>? =
        runCatching { activePlugin.activePump.let { it.model() to it.serialNumber() } }.getOrNull()

    suspend fun prepare(
        tempBasalFallback: Boolean,
        lastProcessedGlucoseDateMs: Long,
        nowOverrideMs: Long? = null,
        readOnly: Boolean = false,
        maxFutureSkewMs: Long = AapsHistoryReader.MAX_CLOCK_SKEW_MS
    ): CyclePreparationResult {
        val profile = profileFunction.getProfile()
            ?: return CyclePreparationResult.Aborted(rh.gs(CoreUiStrings.no_profile_set))

        val glucoseStatus = getValidatedGlucoseStatus(allowOldData = false)
            ?: return CyclePreparationResult.Aborted(rh.gs(ApsStrings.openapsma_no_glucose_data))

        val now = nowOverrideMs ?: dateUtil.now()
        val readingAgeMs = now - glucoseStatus.date
        if (glucoseStatus.date <= 0L ||
            readingAgeMs > PROVIDER_STALE_CUTOFF_MS ||
            glucoseStatus.date > now + controllerConfig.safety.maxFutureSkewMs
        ) {
            return CyclePreparationResult.Aborted("Stale or future-dated CGM reading")
        }

        val pump = activePlugin.activePump

        val pumpBaseBasalUph = ch.fromPump(pump.baseBasalRate)
        // Always read static profile ISF and IC so shadow mode never invokes live OpenAPSSMBPlugin dynamic ISF/IC paths.
        val isfMgdl = profile.getProfileIsfMgdl()
        val secondsFromMidnight = MidnightTime.secondsFromMidnight(now, SystemTimeZone.current())
        val carbRatio = profile.getIcTimeFromMidnight(secondsFromMidnight)
        val maxDailyBasal = profile.getMaxDailyBasal()

        if (!pumpBaseBasalUph.isFinite() || !isfMgdl.isFinite() || !carbRatio.isFinite() ||
            !maxDailyBasal.isFinite() || !profile.iCfg.dia.isFinite()
        ) {
            return CyclePreparationResult.Aborted("Rejected non-finite profile or pump base basal")
        }

        if (!checkLimit(profile.iCfg.dia, InterfacesStrings.profile_dia, hardLimits.diaRange(), readOnly) ||
            !checkLimit(carbRatio, InterfacesStrings.profile_carbs_ratio_value, hardLimits.icRange(), readOnly) ||
            !checkLimit(isfMgdl, InterfacesStrings.profile_sensitivity_value, HardLimits.LIMIT_ISF, readOnly) ||
            !checkLimit(maxDailyBasal, CoreUiStrings.profile_max_daily_basal_value, 0.02, hardLimits.maxBasal(), readOnly) ||
            !checkLimit(pumpBaseBasalUph, CoreUiStrings.current_basal_value, 0.01, hardLimits.maxBasal(), readOnly)
        ) {
            return CyclePreparationResult.Aborted("Profile or pump base basal failed hard limits")
        }

        val rawTargetLow = profile.getTargetLowMgdl()
        val rawTargetHigh = profile.getTargetHighMgdl()
        val rawTargetMid = profile.getTargetMgdl()
        if (!rawTargetLow.isFinite() || !rawTargetHigh.isFinite() || !rawTargetMid.isFinite() ||
            rawTargetLow <= 0.0 || rawTargetHigh <= 0.0 || rawTargetMid <= 0.0
        ) {
            return CyclePreparationResult.Aborted("Rejected non-finite profile targets")
        }

        var minBg = verifyLimit(Round.roundTo(rawTargetLow, 0.1), InterfacesStrings.profile_low_target, HardLimits.LIMIT_MIN_BG, readOnly)
        var maxBg = verifyLimit(Round.roundTo(rawTargetHigh, 0.1), InterfacesStrings.profile_high_target, HardLimits.LIMIT_MAX_BG, readOnly)
        var targetBg = verifyLimit(rawTargetMid, CoreUiStrings.temp_target_value, HardLimits.LIMIT_TARGET_BG, readOnly)
        persistenceLayer.getTemporaryTargetActiveAt(now)?.let { tempTarget ->
            val ttLow = tempTarget.lowTarget
            val ttHigh = tempTarget.highTarget
            val ttMid = tempTarget.target()
            if (!ttLow.isFinite() || !ttHigh.isFinite() || !ttMid.isFinite() ||
                ttLow <= 0.0 || ttHigh <= 0.0 || ttMid <= 0.0
            ) {
                return CyclePreparationResult.Aborted("Rejected non-finite temporary target")
            }
            minBg = verifyLimit(ttLow, CoreUiStrings.temp_target_low_target, HardLimits.LIMIT_TEMP_MIN_BG, readOnly)
            maxBg = verifyLimit(ttHigh, CoreUiStrings.temp_target_high_target, HardLimits.LIMIT_TEMP_MAX_BG, readOnly)
            targetBg = verifyLimit(ttMid, CoreUiStrings.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG, readOnly)
        }
        if (maxBg < minBg) maxBg = minBg

        val tb = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)
        val remainingTempMinutes = tb?.let { max(0, ((it.end - now + 30_000L) / 60_000L).toInt()) } ?: 0
        val currentTemp = CurrentTemp(
            duration = remainingTempMinutes,
            rate = tb?.convertedToAbsolute(now, profile) ?: 0.0,
            minutesrunning = tb?.getPassedDurationToTimeInMinutes(now)
        )
        if (!currentTemp.rate.isFinite() || currentTemp.rate < 0.0) {
            return CyclePreparationResult.Aborted("Rejected invalid current temp basal rate")
        }

        val iobTotal = iobCobCalculator.calculateFromTreatmentsAndTemps(now, profile)
        val mealData = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
        if (!iobTotal.iob.isFinite() || !iobTotal.activity.isFinite() ||
            !mealData.carbs.isFinite() || !mealData.mealCOB.isFinite()
        ) {
            return CyclePreparationResult.Aborted("Rejected non-finite IOB or meal data")
        }

        val prefMaxIob = preferences.get(DoubleKey.ApsSmbMaxIob)
        val prefMaxBasal = preferences.get(DoubleKey.ApsMaxBasal)
        val prefMaxBolus = preferences.get(DoubleKey.SafetyMaxBolus)
        if (!prefMaxIob.isFinite() || prefMaxIob < 0.0 ||
            !prefMaxBasal.isFinite() || prefMaxBasal <= 0.0 ||
            !prefMaxBolus.isFinite() || prefMaxBolus < 0.0
        ) {
            return CyclePreparationResult.Aborted("Rejected non-finite or invalid safety preferences")
        }

        val inputConstraints = ConstraintObject(0.0, aapsLogger)
        val rawMaxIob = constraintsChecker.getMaxIOBAllowed().also { inputConstraints.copyReasons(it) }.value()
        val rawMaxBasal = constraintsChecker.getMaxBasalAllowed(profile).also { inputConstraints.copyReasons(it) }.value()
        // The switch in force, not the checkbox: a running scene can turn SMB off, and it never writes the checkbox.
        val smbSwitchedOn = smbSwitch.inForce().isOn
        val smbAllowed = smbSwitchedOn && constraintsChecker.isSMBModeEnabled(ConstraintObject(!tempBasalFallback, aapsLogger))
            .also { inputConstraints.copyReasons(it) }
            .value()
        val rawMaxBolus = constraintsChecker.applyBolusConstraints(ConstraintObject(prefMaxBolus, aapsLogger))
            .also { inputConstraints.copyReasons(it) }
            .value()

        val maxDailyMultiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier)
        val maxCurrentBasalMultiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)
        val smbIntervalMinutes = preferences.get(IntKey.ApsMaxSmbFrequency)
        val maxSmbBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb)
            .takeIf { it > 0 } ?: DEFAULT_MAX_SMB_BASAL_MINUTES
        val pumpDesc = pump.pumpDescription
        val basalStepUph = pumpDesc.tempAbsoluteStep
        val bolusStepUnits = pumpDesc.bolusStep

        if (!rawMaxIob.isFinite() || rawMaxIob >= Double.MAX_VALUE ||
            !rawMaxBasal.isFinite() || rawMaxBasal < 0.0 || rawMaxBasal >= Double.MAX_VALUE ||
            !rawMaxBolus.isFinite() || rawMaxBolus < 0.0 || rawMaxBolus >= Double.MAX_VALUE ||
            !maxDailyMultiplier.isFinite() || maxDailyMultiplier <= 0.0 ||
            !maxCurrentBasalMultiplier.isFinite() || maxCurrentBasalMultiplier <= 0.0 ||
            !basalStepUph.isFinite() || basalStepUph < 0.0 ||
            !bolusStepUnits.isFinite() || bolusStepUnits < 0.0
        ) {
            return CyclePreparationResult.Aborted("Rejected non-finite, unconstrained, or invalid constraint limits")
        }

        val maxIob = min(rawMaxIob, hardLimits.maxIobSMB())
        val maxBasal = min(rawMaxBasal, hardLimits.maxBasal())
        val maxBolus = min(rawMaxBolus, hardLimits.maxBolus())

        val rawBodyWeight = preferences.get(ClosedLoopDoubleKey.BodyWeight)
        val rawTdd = preferences.get(ClosedLoopDoubleKey.TotalDailyDose)
        if (!rawBodyWeight.isFinite() || rawBodyWeight <= 0.0 || !rawTdd.isFinite() || rawTdd < 0.0) {
            return CyclePreparationResult.Aborted("Rejected non-finite personalization preferences")
        }
        val bodyWeightKg = rawBodyWeight.coerceIn(HovorkaParameters.MIN_BW_KG, HovorkaParameters.MAX_BW_KG)
        val configuredTdd = if (rawTdd > 0.0) {
            rawTdd
        } else {
            HovorkaPersonalization.boundTdd(0.0, pumpBaseBasalUph, carbRatio, isfMgdl).first
        }

        val iCfg = profile.iCfg
        val formulation = InsulinFormulation(
            peakMinutes = if (iCfg.isUsable && iCfg.peak > 0) iCfg.peak else DEFAULT_PEAK_MINUTES,
            diaHours = if (iCfg.isUsable && iCfg.dia.isFinite() && iCfg.dia > 0.0) iCfg.dia else DEFAULT_DIA_HOURS,
            concentration = if (iCfg.concentration.isFinite() && iCfg.concentration > 0.0) iCfg.concentration else 1.0
        )

        val unannouncedMeals = preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)
        val historySnapshot = historyReader.read(
            nowMs = now,
            profile = profile,
            lookbackMinutes = controllerConfig.estimator.historyLookbackMinutes,
            includeAnnouncedCarbs = !unannouncedMeals,
            maxFutureSkewMs = maxFutureSkewMs
        )
        val effectiveIobLastBolus = iobTotal.lastBolusTime.takeIf { it <= now + maxFutureSkewMs } ?: 0L
        val lastBolusTimeMs = max(historySnapshot.lastBolusTimeMs, effectiveIobLastBolus)
        val isNewReading = glucoseStatus.date != lastProcessedGlucoseDateMs
        val flatBGsDetected = bgQualityCheck.state == BgQualityCheck.State.FLAT

        // What the readings behind this one allow. 4.0.2 runs the loop also when the last hour holds few
        // readings, so a cycle can sit right after a CGM gap.
        val stream = readingStreamState(glucoseStatus.date, now)
        val effectiveMaxIob = if (stream.holdsBasal) 0.0 else maxIob
        val constraints = MpcConstraints(
            scheduledBasalUph = pumpBaseBasalUph,
            maxBasalUph = maxBasal,
            maxDailyBasalUph = maxDailyBasal,
            maxDailySafetyMultiplier = maxDailyMultiplier,
            currentBasalSafetyMultiplier = maxCurrentBasalMultiplier,
            maxBolusUnits = maxBolus,
            maxIobUnits = effectiveMaxIob,
            currentAppIobUnits = iobTotal.iob,
            basalStepUph = basalStepUph,
            bolusStepUnits = bolusStepUnits,
            smbAllowed = smbAllowed && !tempBasalFallback && !stream.holdsSmb,
            tempBasalFallback = tempBasalFallback,
            smbIntervalMinutes = smbIntervalMinutes,
            lastBolusTimeMs = lastBolusTimeMs,
            maxSmbBasalMinutes = maxSmbBasalMinutes,
            currentTempRateUph = currentTemp.rate,
            currentTempRemainingMinutes = currentTemp.duration,
            basalHoldLabel = if (stream.holdsBasal) CGM_GAP_LABEL else null
        )

        val request = HovorkaCycleRequest(
            nowMs = now,
            personalization = SubjectPersonalizationInput(
                bodyWeightKg = bodyWeightKg,
                configuredTddUnits = configuredTdd,
                scheduledBasalUph = pumpBaseBasalUph,
                isfMgdlPerU = isfMgdl,
                carbRatioGPerU = carbRatio,
                targetGlucoseMgdl = targetBg,
                insulinFormulation = formulation
            ),
            measurement = EstimatorMeasurement(
                timeMs = now,
                glucoseMgdl = glucoseStatus.glucose,
                isNewReading = isNewReading,
                // A gap this long means the estimator must not assimilate this reading as one of a stream:
                // it also tells the UAM tracker, the set-failure detector and the supervisor that one ran.
                gapActive = stream.holdsBasal,
                flatBGsDetected = flatBGsDetected,
                readingTimeMs = glucoseStatus.date,
                deltaMgdlPer5Min = glucoseStatus.delta,
                shortAvgDeltaMgdlPer5Min = glucoseStatus.shortAvgDelta
            ),
            insulinHistory = historySnapshot.insulinHistory,
            announcedCarbs = historySnapshot.announcedCarbs,
            targetMinMgdl = minBg,
            targetMaxMgdl = maxBg,
            constraints = constraints,
            unknownPriorHistory = historySnapshot.unknownPriorHistory,
            appIobActivityUPerMin = iobTotal.activity
        )

        return CyclePreparationResult.Ready(
            PreparedHovorkaCycle(
                nowMs = now,
                glucoseStatus = glucoseStatus,
                scheduledBasalUph = pumpBaseBasalUph,
                targetBgMgdl = targetBg,
                currentTemp = currentTemp,
                iobTotal = iobTotal,
                mealData = mealData,
                inputConstraints = inputConstraints,
                constraints = constraints,
                request = request,
                latestSiteChangeMs = historySnapshot.latestSiteChangeMs,
                safeFallbackReason = stream.reason
            )
        )
    }

    /**
     * What the readings behind the one this cycle runs on allow.
     *
     * @param holdsBasal delivery held at the scheduled basal, no SMB, and the cycle counts as one in a gap
     * @param holdsSmb no SMB this cycle; the basal authority is untouched
     * @param reason which rule holds it, for the result's reason text; null when nothing does
     */
    internal data class ReadingStreamState(
        val holdsBasal: Boolean = false,
        val holdsSmb: Boolean = false,
        val reason: String? = null
    )

    /**
     * Two rules, both of which only ever remove insulin.
     *
     * Above [BASAL_HOLD_GAP_MINUTES] with no reading, the readings the estimator and the deltas rest on are
     * gone: that cycle runs on the fallback the cold start uses, basal only.
     *
     * Above [SMB_HOLD_GAP_MINUTES], AAPS can make the readings in between up. `createBucketedData5min`
     * interpolates once the spacing passes 8 whole minutes and marks the points `filledGap`
     * (`AutosensDataStoreObject.kt`), and `DeltaCalculator` reads them unfiltered, so `delta` and
     * `shortAvgDelta` can be pure interpolation. Interpolation understates a fall, which is the direction that
     * would let an SMB go out against a drop, so no SMB goes out while any such spacing is inside the window
     * the deltas are averaged over ([SMB_HOLD_WINDOW_MINUTES], covering `shortAvgDelta`'s 17.5 minutes).
     * This also covers the cycles that follow a long gap, whose delta windows still reach into it. The
     * approved threshold is [SMB_HOLD_GAP_MINUTES] even though the 5-minute bucketing pass interpolates from
     * 8 whole minutes on.
     */
    private suspend fun readingStreamState(readingTimeMs: Long, nowMs: Long): ReadingStreamState {
        val queryFromMs = readingTimeMs - (GAP_LOOKBACK_MINUTES * 60_000L + BUCKET_AHEAD_MAX_MS)
        val queryToMs = readingTimeMs + BUCKET_BEHIND_MAX_MS
        val readings = try {
            persistenceLayer.getBgReadingsDataFromTimeToTime(queryFromMs, queryToMs, ascending = false)
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "Could not read the recent glucose values: ${e.message}")
            return ReadingStreamState(holdsBasal = true, holdsSmb = true, reason = "Recent glucose values unreadable: $CGM_GAP_LABEL")
        }
        val futureCutoffMs = nowMs + controllerConfig.safety.maxFutureSkewMs
        // Backfilled rows arrive in any order and a source can write the same time twice.
        val times = readings
            .filter {
                it.isValid && it.value.isFinite() && it.value > 0.0 &&
                    it.timestamp > 0L && it.timestamp <= futureCutoffMs
            }
            .map { it.timestamp }
            .distinct()
            .sortedDescending()

        // AAPS' bucketed timestamp (glucoseStatus.date) can sit up to BUCKET_AHEAD_MAX_MS after the newest raw
        // reading or BUCKET_BEHIND_MAX_MS before it. The row closest to it is the reading this cycle runs on;
        // ties prefer the older reading, and counting the row as a predecessor would hide a gap behind it.
        val currentMs = times
            .filter { it >= readingTimeMs - BUCKET_AHEAD_MAX_MS && it <= readingTimeMs + BUCKET_BEHIND_MAX_MS }
            .minWithOrNull(compareBy<Long> { abs(it - readingTimeMs) }.thenBy { it })
            ?: readingTimeMs
        val before = times.filter { it < currentMs }

        val newestBefore = before.firstOrNull()
            ?: return ReadingStreamState(holdsBasal = true, holdsSmb = true, reason = "No glucose reading before this one: $CGM_GAP_LABEL")
        val ageMinutes = (currentMs - newestBefore) / 60_000.0
        if (ageMinutes > BASAL_HOLD_GAP_MINUTES) {
            return ReadingStreamState(
                holdsBasal = true,
                holdsSmb = true,
                reason = "$CGM_GAP_LABEL of ${ceil(ageMinutes).toInt()} min: delivery held at or below scheduled basal, SMB suppressed"
            )
        }

        // Every spacing whose newer reading is inside the delta window, measured to its full predecessor:
        // clipping the last spacing at the window edge would undercount a hole starting inside the window.
        // Anchoring the window at the earlier of bucket and raw timestamp widens it, never narrows it.
        val windowEdgeMs = minOf(readingTimeMs, currentMs) - SMB_HOLD_WINDOW_MINUTES * 60_000L
        var previousMs = currentMs
        var widestGapMinutes = 0.0
        for (timestamp in before) {
            if (previousMs < windowEdgeMs) break
            widestGapMinutes = max(widestGapMinutes, (previousMs - timestamp) / 60_000.0)
            previousMs = timestamp
        }
        if (widestGapMinutes > SMB_HOLD_GAP_MINUTES) {
            return ReadingStreamState(
                holdsSmb = true,
                reason = "Readings ${ceil(widestGapMinutes).toInt()} min apart, so the deltas are partly made up: SMB suppressed"
            )
        }
        if (previousMs >= windowEdgeMs) {
            return ReadingStreamState(
                holdsSmb = true,
                reason = "No glucose reading before the delta window: deltas may be partly made up, SMB suppressed"
            )
        }
        return ReadingStreamState()
    }

    private fun checkLimit(
        value: Double,
        name: TextRef,
        range: ClosedFloatingPointRange<Double>,
        readOnly: Boolean
    ): Boolean = if (readOnly) value in range else hardLimits.checkHardLimits(value, name, range)

    private fun checkLimit(
        value: Double,
        name: TextRef,
        low: Double,
        high: Double,
        readOnly: Boolean
    ): Boolean = if (readOnly) value in low..high else hardLimits.checkHardLimits(value, name, low, high)

    private fun verifyLimit(
        value: Double,
        name: TextRef,
        range: ClosedFloatingPointRange<Double>,
        readOnly: Boolean
    ): Double = if (readOnly) value.coerceIn(range.start, range.endInclusive) else hardLimits.verifyHardLimits(value, name, range)

    companion object {

        private const val PROVIDER_STALE_CUTOFF_MS = 7 * 60_000L
        private const val DEFAULT_PEAK_MINUTES = 55
        private const val DEFAULT_DIA_HOURS = 5.0
        private const val DEFAULT_MAX_SMB_BASAL_MINUTES = 30
        private const val GAP_LOOKBACK_MINUTES = 45L

        /**
         * How far the bucketed `GlucoseStatusSMB.date` can sit after the newest raw DB reading. The 5-minute
         * pass moves the grid by up to 90 s and tolerates up to 90 s of spacing drift; the recalculated pass
         * stamps the newest bucket at most 30 s after the reading it holds.
         */
        private const val BUCKET_AHEAD_MAX_MS = 4 * 60_000L

        /**
         * How far the bucketed timestamp can sit before the newest raw reading. The recalculated pass steps a
         * whole grid point back when its grid point is more than 30 s after the newest reading, so the bucket
         * can trail the reading by up to 4.5 minutes.
         */
        private const val BUCKET_BEHIND_MAX_MS = 5 * 60_000L

        /** Above this, with no reading at all, delivery is held at the scheduled basal. */
        internal const val BASAL_HOLD_GAP_MINUTES = 20.0

        /** Above this, AAPS interpolates the readings in between, so no SMB goes out. */
        internal const val SMB_HOLD_GAP_MINUTES = 10.0

        /** How far back the SMB rule looks: `shortAvgDelta` averages over the last 17.5 minutes. */
        internal const val SMB_HOLD_WINDOW_MINUTES = 20L

        internal const val CGM_GAP_LABEL = "CGM_GAP"
        private const val TOLERANCE = 1e-6

        fun validateCommand(
            cmd: ActuationCommand,
            constraints: MpcConstraints,
            tempBasalFallback: Boolean
        ): String? {
            if (!cmd.valid) return cmd.reason.ifBlank { "Controller returned invalid command" }
            val rate = cmd.rateUph
            val duration = cmd.durationMinutes
            val bolus = cmd.bolusUnits
            if ((rate == null) != (duration == null)) return "Mismatched rate/duration pair"
            if (rate != null && (!rate.isFinite() || rate < 0.0)) return "Non-finite or negative TBR rate"
            if (duration != null && duration < 0) return "Negative TBR duration"
            if (rate != null && rate > 0.0 && (duration ?: 0) <= 0) return "Non-zero TBR with non-positive duration"
            if (bolus != null && (!bolus.isFinite() || bolus < 0.0)) return "Non-finite or negative SMB"
            val eventualBg = cmd.eventualBgMgdl
            if (eventualBg == null || !eventualBg.isFinite()) return "Missing or non-finite eventualBG"
            val targetBg = cmd.targetBgMgdl
            if (targetBg != null && !targetBg.isFinite()) return "Non-finite targetBG"
            val insulinReq = cmd.insulinReqUnits
            if (insulinReq != null && !insulinReq.isFinite()) return "Non-finite insulinReq"

            val smbUnits = bolus ?: 0.0
            if (tempBasalFallback && smbUnits > 0.0) return "SMB emitted during tempBasalFallback"
            if (!constraints.smbAllowed && smbUnits > 0.0) return "SMB emitted while disallowed"
            if (smbUnits > constraints.maxBolusUnits + TOLERANCE) return "SMB exceeds maxBolus"
            if (rate != null && rate > constraints.maxBasalUph + TOLERANCE) return "TBR exceeds maxBasal"

            if (constraints.maxIobUnits <= 0.0) {
                if (smbUnits > 0.0) return "SMB emitted in LGS mode"
                if (rate != null && rate > constraints.scheduledBasalUph + TOLERANCE) return "Above-basal TBR in LGS mode"
            } else {
                val positiveTbrDev = if (rate != null && duration != null && duration > 0) {
                    max(0.0, (rate - constraints.scheduledBasalUph) * (duration / 60.0))
                } else {
                    0.0
                }
                val remainingCapacity = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
                if (positiveTbrDev + smbUnits > remainingCapacity + TOLERANCE) {
                    return "Post-quantisation joint TBR+SMB exposure exceeded maxIOB"
                }
            }
            return null
        }
    }
}
