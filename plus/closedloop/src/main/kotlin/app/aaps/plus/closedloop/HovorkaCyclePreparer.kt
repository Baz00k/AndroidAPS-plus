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
    val latestSiteChangeMs: Long?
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

        val constraints = MpcConstraints(
            scheduledBasalUph = pumpBaseBasalUph,
            maxBasalUph = maxBasal,
            maxDailyBasalUph = maxDailyBasal,
            maxDailySafetyMultiplier = maxDailyMultiplier,
            currentBasalSafetyMultiplier = maxCurrentBasalMultiplier,
            maxBolusUnits = maxBolus,
            maxIobUnits = maxIob,
            currentAppIobUnits = iobTotal.iob,
            basalStepUph = basalStepUph,
            bolusStepUnits = bolusStepUnits,
            smbAllowed = smbAllowed && !tempBasalFallback,
            tempBasalFallback = tempBasalFallback,
            smbIntervalMinutes = smbIntervalMinutes,
            lastBolusTimeMs = lastBolusTimeMs,
            maxSmbBasalMinutes = maxSmbBasalMinutes,
            currentTempRateUph = currentTemp.rate,
            currentTempRemainingMinutes = currentTemp.duration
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
                gapActive = false,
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
                latestSiteChangeMs = historySnapshot.latestSiteChangeMs
            )
        )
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
