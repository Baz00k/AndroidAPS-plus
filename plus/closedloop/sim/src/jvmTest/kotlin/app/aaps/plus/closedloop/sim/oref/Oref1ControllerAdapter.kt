package app.aaps.plus.closedloop.sim.oref

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.utils.Round
import app.aaps.plugins.aps.openAPSSMB.DetermineBasalSMB
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.fakes.FakeProfileUtil
import app.aaps.plus.closedloop.sim.fakes.NoOpFabricPrivacy
import app.aaps.plus.closedloop.sim.fakes.inZone
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import java.util.Locale
import kotlin.math.ln

class Oref1ControllerAdapter(
    private val profileUtil: FakeProfileUtil = FakeProfileUtil(),
    private val fabricPrivacy: NoOpFabricPrivacy = NoOpFabricPrivacy(),
    private val allowOldData: Boolean = false,
    private val rerunOnStaleGap: Boolean = false,
    private val min5mCarbImpact: Double = 0.0
) : ControllerUnderTest {

    private val determineBasalSmb = DetermineBasalSMB(profileUtil, fabricPrivacy)

    override val id: String = "oref1-smb-kotlin"

    override fun decide(input: CycleInput): ControllerDecision {
        if (!isInputFinite(input)) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "INVALID_INPUT",
                reason = "Oref1 adapter rejected non-finite or invalid input"
            )
        }

        // Matches PostCalculationRunner.invokeLoop: AAPS does not re-run APS when no new BG arrived.
        if (!rerunOnStaleGap && (input.gapActive || !input.isNewReading)) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "NO_NEW_BG",
                reason = "No new CGM reading (gap or already processed)"
            )
        }

        // Matches GlucoseStatusCalculatorSMB.getGlucoseStatusData(allowOldData=false): 7-minute cutoff.
        val ageMs = input.evaluationTimeMs - input.glucoseStatus.date
        if (!allowOldData && (input.glucoseStatus.date <= 0L || ageMs > PROVIDER_STALE_CUTOFF_MS)) {
            return ControllerDecision(
                valid = false,
                limitingFactor = "STALE_PROVIDER_CUTOFF",
                reason = "CGM reading older than 7m GlucoseStatusCalculatorSMB cutoff"
            )
        }

        val cfg = input.profileConfig
        val ctrl = input.controllerConfig
        profileUtil.units = if (ctrl.outUnits.equals("mmol/L", ignoreCase = true)) {
            GlucoseUnit.MMOL
        } else {
            GlucoseUnit.MGDL
        }

        val divisor = ctrl.insulinDivisor ?: when {
            cfg.peakMinutes > 65 -> 55
            cfg.peakMinutes > 50 -> 65
            else -> 75
        }
        val variableSens = if (ctrl.dynIsfMode && ctrl.tdd > 0.0 && input.glucoseStatus.glucose > 0.0) {
            Round.roundTo(1800.0 / (ctrl.tdd * ln((input.glucoseStatus.glucose / divisor.toDouble()) + 1.0)), 0.1)
        } else {
            0.0
        }

        val oapsProfile = OapsProfile(
            dia = cfg.diaHours,
            min_5m_carbimpact = min5mCarbImpact,
            max_iob = cfg.maxIobUnits,
            max_daily_basal = cfg.resolvedMaxDailyBasalUph(),
            max_basal = cfg.maxBasalUph,
            min_bg = cfg.targetMinMgdl,
            max_bg = cfg.targetMaxMgdl,
            target_bg = (cfg.targetMinMgdl + cfg.targetMaxMgdl) / 2.0,
            carb_ratio = cfg.carbRatio,
            sens = cfg.isfMgdl,
            autosens_adjust_targets = false,
            max_daily_safety_multiplier = cfg.maxDailySafetyMultiplier,
            current_basal_safety_multiplier = cfg.currentBasalSafetyMultiplier,
            high_temptarget_raises_sensitivity = false,
            low_temptarget_lowers_sensitivity = false,
            sensitivity_raises_target = false,
            resistance_lowers_target = false,
            adv_target_adjustments = false,
            exercise_mode = false,
            half_basal_exercise_target = 160,
            maxCOB = 120,
            skip_neutral_temps = ctrl.skipNeutralTemps,
            remainingCarbsCap = 90,
            enableUAM = ctrl.enableUam,
            A52_risk_enable = false,
            SMBInterval = ctrl.smbIntervalMinutes,
            enableSMB_with_COB = ctrl.enableSmbWithCob,
            enableSMB_with_temptarget = false,
            allowSMB_with_high_temptarget = false,
            enableSMB_always = ctrl.enableSmbAlways,
            enableSMB_after_carbs = ctrl.enableSmbAfterCarbs,
            maxSMBBasalMinutes = ctrl.maxSmbBasalMinutes,
            maxUAMSMBBasalMinutes = ctrl.maxUamSmbBasalMinutes,
            bolus_increment = cfg.bolusStepUnits,
            carbsReqThreshold = 1,
            current_basal = input.scheduledBasalUph,
            temptargetSet = false,
            autosens_max = 1.2,
            out_units = ctrl.outUnits,
            lgsThreshold = null,
            variable_sens = variableSens,
            insulinDivisor = divisor,
            TDD = ctrl.tdd
        )

        val rt = inZone(input.zoneId, Locale.US) {
            determineBasalSmb.determine_basal(
                glucose_status = input.glucoseStatus,
                currenttemp = input.currentTemp,
                iob_data_array = input.iobArray,
                profile = oapsProfile,
                autosens_data = AutosensResult(ratio = input.autosensRatio),
                meal_data = input.mealData,
                microBolusAllowed = input.microBolusAllowed && !input.tempBasalFallback,
                currentTime = input.evaluationTimeMs,
                flatBGsDetected = input.flatBGsDetected,
                dynIsfMode = ctrl.dynIsfMode
            )
        }

        val limiting = when {
            rt.reason.toString().contains("Aborting run:") -> "ABORTED"
            rt.reason.toString().contains("BG data is too old") -> "STALE_CGM"
            rt.reason.toString().contains("CGM data is unchanged") -> "FLAT_CGM"
            rt.reason.toString().contains("CGM is calibrating") -> "INVALID_CGM"
            rt.units != null && rt.units!! > 0.0 -> "SMB"
            rt.rate != null -> "TBR"
            else -> "NO_CHANGE"
        }

        return ControllerDecision(
            rateUph = rt.rate,
            durationMinutes = rt.duration,
            bolusUnits = rt.units,
            eventualBg = rt.eventualBG,
            targetBg = rt.targetBG,
            insulinReq = rt.insulinReq,
            limitingFactor = limiting,
            reason = rt.reason.toString(),
            valid = true
        )
    }

    private fun isInputFinite(input: CycleInput): Boolean {
        if (input.iobArray.isEmpty()) return false
        val gs = input.glucoseStatus
        if (!gs.glucose.isFinite() || !gs.delta.isFinite() || !gs.shortAvgDelta.isFinite() ||
            !gs.longAvgDelta.isFinite() || !gs.noise.isFinite()
        ) return false
        if (!input.scheduledBasalUph.isFinite() || !input.autosensRatio.isFinite() || input.autosensRatio <= 0.0) return false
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

        const val PROVIDER_STALE_CUTOFF_MS = 7 * VirtualClock.MS_PER_MINUTE
    }
}
