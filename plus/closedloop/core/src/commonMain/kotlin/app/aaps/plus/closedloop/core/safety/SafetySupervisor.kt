package app.aaps.plus.closedloop.core.safety

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

class SafetySupervisor(
    private val config: SafetySupervisorConfig = SafetySupervisorConfig()
) {

    fun maxSafeBasalUph(constraints: MpcConstraints): Double {
        val c = constraints
        if (!c.scheduledBasalUph.isFinite() ||
            !c.maxBasalUph.isFinite() ||
            !c.maxDailyBasalUph.isFinite() ||
            !c.maxDailySafetyMultiplier.isFinite() ||
            !c.currentBasalSafetyMultiplier.isFinite()
        ) {
            return 0.0
        }
        val raw = min(
            c.maxBasalUph,
            min(
                c.maxDailySafetyMultiplier * c.maxDailyBasalUph,
                c.currentBasalSafetyMultiplier * c.scheduledBasalUph
            )
        )
        return if (raw.isFinite()) max(0.0, raw) else 0.0
    }

    fun supervise(input: SafetySupervisionInput): SafetySupervisionResult {
        val validationError = validateInput(input)
        if (validationError != null) {
            return SafetySupervisionResult(
                command = ActuationCommand(
                    valid = false,
                    limitingFactor = "NON_FINITE_INPUT",
                    reason = validationError
                ),
                violations = listOf(SafetyViolation.NON_FINITE_OR_INVALID_INPUT),
                overridden = true,
                reason = validationError
            )
        }

        val candidate = input.candidate
        if (!candidate.valid) {
            return SafetySupervisionResult(
                command = candidate.copy(
                    rateUph = null,
                    durationMinutes = null,
                    bolusUnits = null,
                    eventualBgMgdl = candidate.eventualBgMgdl?.takeIf { it.isFinite() },
                    targetBgMgdl = candidate.targetBgMgdl?.takeIf { it.isFinite() },
                    insulinReqUnits = candidate.insulinReqUnits?.takeIf { it.isFinite() },
                    valid = false,
                    smbAllowed = false
                ),
                violations = listOf(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND),
                overridden = false,
                reason = candidate.reason.ifBlank { "Invalid candidate command" }
            )
        }

        val constraints = input.constraints
        val glucose = input.glucose
        val violations = mutableListOf<SafetyViolation>()
        fun addViolation(violation: SafetyViolation) {
            if (!violations.contains(violation)) violations.add(violation)
        }

        val maxSafeBasal = maxSafeBasalUph(constraints)
        val scheduled = constraints.scheduledBasalUph
        val effectiveBasalCap = min(scheduled, maxSafeBasal)

        var rate: Double
        var durationMinutes: Int
        var bolus: Double?
        var effectiveRateCap = maxSafeBasal

        val candidateRate = candidate.rateUph
        val candidateDuration = candidate.durationMinutes
        val candidateBolus = candidate.bolusUnits
        val rateInvalid = candidateRate == null ||
            !candidateRate.isFinite() ||
            candidateRate < 0.0
        val durationInvalid = candidateDuration == null || candidateDuration <= 0
        val bolusInvalid = candidateBolus != null &&
            (!candidateBolus.isFinite() || candidateBolus < 0.0)
        val rawEventualBg = candidate.eventualBgMgdl
        val rawTargetBg = candidate.targetBgMgdl
        val rawInsulinReq = candidate.insulinReqUnits
        val telemetryInvalid = (rawEventualBg != null && !rawEventualBg.isFinite()) ||
            (rawTargetBg != null && !rawTargetBg.isFinite()) ||
            (rawInsulinReq != null && !rawInsulinReq.isFinite())

        val eventualBgMgdl = rawEventualBg?.takeIf { it.isFinite() }
        val targetBgMgdl = rawTargetBg?.takeIf { it.isFinite() }
        val insulinReqUnits = rawInsulinReq?.takeIf { it.isFinite() }

        // Whether an SMB was allowed at all this run, whether or not one was asked for. Only shown, see
        // ActuationCommand.smbAllowed: every branch below that blocks a bolus clears it too.
        var smbAllowed = candidate.smbAllowed &&
            constraints.smbAllowed &&
            !constraints.tempBasalFallback &&
            constraints.maxIobUnits > 0.0 &&
            constraints.maxBolusUnits > 0.0 &&
            !input.solverUsedFallback

        if (rateInvalid || durationInvalid || bolusInvalid || telemetryInvalid) {
            addViolation(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND)
            smbAllowed = false
            val availableGlucose = listOfNotNull(
                glucose.estimatedPlasmaMmolL,
                glucose.measuredCgmMmolL,
                glucose.lastKnownCgmMmolL
            ).minOrNull()
            val observedTrend = glucose.cgmShortAvgDeltaMmolLPer5Min
                ?: glucose.cgmDeltaMmolLPer5Min
                ?: glucose.lastKnownCgmDeltaMmolLPer5Min
                ?: 0.0
            val lowOrFalling = (availableGlucose != null && availableGlucose <= config.hypoFloorMmolL) ||
                observedTrend < -0.05
            if (lowOrFalling) {
                rate = 0.0
                effectiveRateCap = 0.0
            } else {
                rate = effectiveBasalCap
                effectiveRateCap = min(effectiveRateCap, effectiveBasalCap)
            }
            bolus = null
            durationMinutes = candidateDuration?.takeIf { it > 0 }
                ?: input.tbrDurationMinutes
        } else {
            rate = candidateRate
            durationMinutes = candidateDuration
            bolus = candidateBolus
        }

        fun capRate(cap: Double): Boolean {
            val boundedCap = max(0.0, cap)
            effectiveRateCap = min(effectiveRateCap, boundedCap)
            if (rate > boundedCap + 1e-9) {
                rate = boundedCap
                return true
            }
            if (rate > boundedCap) {
                rate = boundedCap
            }
            return false
        }

        val readingTimeMs = glucose.measuredReadingTimeMs
        val futureSkewed = readingTimeMs != null && readingTimeMs > input.nowMs + config.maxFutureSkewMs
        val stale = glucose.gapActive ||
            glucose.measuredCgmMmolL == null ||
            readingTimeMs == null ||
            readingTimeMs <= 0L ||
            futureSkewed ||
            (input.nowMs - readingTimeMs) > config.staleCgmCutoffMinutes.toLong() * 60_000L

        var staleSuspend = false
        if (stale) {
            // Any trustworthy low reading must be able to suspend, including a stale reading that the
            // controller kept out of its lastKnown state. Future-dated readings stay excluded.
            val lastBg = listOfNotNull(
                glucose.lastKnownCgmMmolL,
                if (!futureSkewed) glucose.measuredCgmMmolL else null,
                glucose.estimatedPlasmaMmolL
            ).minOrNull()
            val lastDelta = listOfNotNull(
                glucose.lastKnownCgmDeltaMmolLPer5Min,
                if (!futureSkewed) glucose.cgmShortAvgDeltaMmolLPer5Min else null,
                if (!futureSkewed) glucose.cgmDeltaMmolLPer5Min else null
            ).minOrNull() ?: 0.0
            val fallingTowardHypo = lastBg != null &&
                lastDelta < -0.15 &&
                lastBg + 3.0 * lastDelta <= config.hardHypoSuspendMmolL
            if (lastBg == null || lastBg <= config.staleSuspendGlucoseMmolL || fallingTowardHypo) {
                staleSuspend = true
                rate = 0.0
                effectiveRateCap = 0.0
            } else {
                capRate(effectiveBasalCap)
            }
            bolus = null
            smbAllowed = false
            addViolation(SafetyViolation.STALE_OR_MISSING_CGM)
        }

        val safetyGlucoseMmolL = if (!stale) {
            listOfNotNull(glucose.estimatedPlasmaMmolL, glucose.measuredCgmMmolL).minOrNull()
        } else {
            glucose.estimatedPlasmaMmolL
        }

        var hardSuspended = false
        if (safetyGlucoseMmolL != null && safetyGlucoseMmolL <= config.hardHypoSuspendMmolL) {
            hardSuspended = true
            if (rate > 1e-9 || (bolus != null && bolus > 1e-9)) {
                addViolation(SafetyViolation.HARD_HYPO_SUSPEND)
            }
            rate = 0.0
            effectiveRateCap = 0.0
            bolus = null
            smbAllowed = false
        } else if (safetyGlucoseMmolL != null && safetyGlucoseMmolL <= config.hypoFloorMmolL) {
            val rateReduced = capRate(effectiveBasalCap)
            val bolusSuppressed = bolus != null && bolus > 0.0
            bolus = null
            smbAllowed = false
            if (rateReduced || bolusSuppressed) {
                addViolation(SafetyViolation.HYPO_FLOOR_BASAL_CAP)
            }
        }

        val measuredGlucose = glucose.measuredCgmMmolL
        if (!stale && !hardSuspended) {
            val measured = measuredGlucose
            val trend5m = glucose.cgmShortAvgDeltaMmolLPer5Min
                ?: glucose.cgmDeltaMmolLPer5Min
                ?: 0.0
            val fallingSlopePerMin = min(0.0, trend5m / 5.0)
                .coerceAtLeast(-config.predictiveLowMaxSlopeMmolPerMin)
            val isfMmolPerU = glucose.isfMgdlPerU / HovorkaUnits.MMOLL_TO_MGDL
            val activeIobDrop = max(0.0, glucose.appIobActivityUPerMin) *
                config.predictiveLowHorizonMinutes *
                isfMmolPerU *
                config.predictiveLowIobDropWeight
            val projectedMmolL = measured +
                fallingSlopePerMin * config.predictiveLowHorizonMinutes -
                activeIobDrop
            if (trend5m <= 0.05 && projectedMmolL <= config.predictiveLowSuspendMmolL) {
                if (rate > 1e-9 || (bolus != null && bolus > 1e-9)) {
                    addViolation(SafetyViolation.PREDICTIVE_LOW_SUSPEND)
                }
                rate = 0.0
                effectiveRateCap = 0.0
                bolus = null
                smbAllowed = false
            }
        }

        if (input.setFailureStatus.state == SetFailureState.DETECTED ||
            input.setFailureStatus.capsDeliveryAtScheduledBasal
        ) {
            val rateReduced = capRate(effectiveBasalCap)
            val bolusSuppressed = bolus != null && bolus > 0.0
            bolus = null
            smbAllowed = false
            if (rateReduced || bolusSuppressed) {
                addViolation(SafetyViolation.SET_FAILURE_CAP)
            }
        }

        if (constraints.maxIobUnits <= 0.0) {
            val rateReduced = capRate(effectiveBasalCap)
            val bolusSuppressed = bolus != null && bolus > 0.0
            bolus = null
            smbAllowed = false
            if (rateReduced || bolusSuppressed) {
                addViolation(SafetyViolation.LGS_VIOLATION)
            }
        }

        if (!constraints.smbAllowed && bolus != null && bolus > 0.0) {
            bolus = null
            addViolation(SafetyViolation.SMB_DISALLOWED)
        }

        if (constraints.tempBasalFallback && bolus != null && bolus > 0.0) {
            bolus = null
            addViolation(SafetyViolation.TEMP_BASAL_FALLBACK_SMB)
        }

        if (input.solverUsedFallback && bolus != null && bolus > 0.0) {
            bolus = null
            addViolation(SafetyViolation.SOLVER_FALLBACK_SMB)
        }

        if (constraints.lastBolusTimeMs > 0L) {
            val elapsedMs = input.nowMs - constraints.lastBolusTimeMs
            val askedForBolus = bolus != null && bolus > 0.0
            if (elapsedMs <= 0L || elapsedMs < config.minInterBolusLockoutMs) {
                bolus = null
                smbAllowed = false
                if (askedForBolus) addViolation(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
            } else if (constraints.smbIntervalMinutes > 0) {
                val toleranceMs = if (constraints.smbIntervalMinutes >= 2) SMB_INTERVAL_TOLERANCE_MS else 0L
                val gateMs = max(
                    config.minInterBolusLockoutMs,
                    constraints.smbIntervalMinutes.toLong() * 60_000L - toleranceMs
                )
                if (elapsedMs < gateMs) {
                    bolus = null
                    smbAllowed = false
                    if (askedForBolus) addViolation(SafetyViolation.SMB_INTERVAL_GATE)
                }
            }
        }

        if (rate > maxSafeBasal + 1e-9) {
            rate = maxSafeBasal
            effectiveRateCap = min(effectiveRateCap, maxSafeBasal)
            addViolation(SafetyViolation.MAX_SAFE_BASAL_EXCEEDED)
        } else if (rate > maxSafeBasal) {
            rate = maxSafeBasal
        }

        val rateBeforeQuantization = rate
        val quantizedRate = quantizeRate(rateBeforeQuantization, constraints.basalStepUph, effectiveRateCap)
        if (constraints.basalStepUph > 0.0 && abs(rateBeforeQuantization - quantizedRate) > 1e-9) {
            addViolation(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        }
        rate = quantizedRate

        val durationHours = durationMinutes.toDouble() / 60.0
        var positiveTbrDeviation = max(0.0, (rate - scheduled) * durationHours)
        val exposureCapacity = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)

        if (constraints.maxIobUnits > 0.0 && positiveTbrDeviation > exposureCapacity + 1e-9) {
            val allowedRate = scheduled + exposureCapacity / durationHours
            rate = quantizeRateDown(allowedRate, constraints.basalStepUph, min(effectiveRateCap, maxSafeBasal))
            positiveTbrDeviation = max(0.0, (rate - scheduled) * durationHours)
            bolus = null
            smbAllowed = false
            addViolation(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        }
        if (constraints.maxIobUnits > 0.0 && positiveTbrDeviation >= exposureCapacity - 1e-9) {
            smbAllowed = false
        }

        val currentBolus = bolus
        if (currentBolus != null && currentBolus > 0.0) {
            var b = currentBolus
            if (b > constraints.maxBolusUnits + 1e-9) {
                b = constraints.maxBolusUnits
                addViolation(SafetyViolation.MAX_BOLUS_EXCEEDED)
            } else if (b > constraints.maxBolusUnits) {
                b = constraints.maxBolusUnits
            }
            if (constraints.maxSmbBasalMinutes > 0) {
                val basalMinCap = max(0.0, scheduled) * constraints.maxSmbBasalMinutes.toDouble() / 60.0
                if (b > basalMinCap + 1e-9) {
                    b = basalMinCap
                    addViolation(SafetyViolation.MAX_SMB_BASAL_MINUTES_EXCEEDED)
                } else if (b > basalMinCap) {
                    b = basalMinCap
                }
            }
            val remainingSmbExposure = max(0.0, exposureCapacity - positiveTbrDeviation)
            if (b > remainingSmbExposure + 1e-9) {
                b = remainingSmbExposure
                addViolation(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
            } else if (b > remainingSmbExposure) {
                b = remainingSmbExposure
            }
            val bolusBeforeQuantization = b
            val quantizedBolus = quantizeBolusDown(
                bolusBeforeQuantization,
                constraints.bolusStepUnits,
                bolusBeforeQuantization
            )
            if (constraints.bolusStepUnits > 0.0 &&
                abs(bolusBeforeQuantization - quantizedBolus) > 1e-9
            ) {
                addViolation(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
            }
            bolus = if (quantizedBolus <= 0.0 ||
                (constraints.bolusStepUnits > 0.0 && quantizedBolus + 1e-9 < constraints.bolusStepUnits)
            ) {
                null
            } else {
                quantizedBolus
            }
            if (bolus == null && currentBolus > 0.0) {
                addViolation(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
            }
        }

        if (violations.isEmpty()) {
            return SafetySupervisionResult(
                command = candidate.copy(smbAllowed = smbAllowed),
                violations = emptyList(),
                overridden = false,
                reason = "OK"
            )
        }

        val limitingFactor = limitingFactorFor(violations, stale, staleSuspend || hardSuspended)
        val reason = reasonFor(limitingFactor, violations)
        val finalPositiveTbrDev = max(0.0, (rate - scheduled) * durationHours)
        val finalBolus = bolus ?: 0.0
        val invariantsHold = rate.isFinite() &&
            rate >= 0.0 &&
            rate <= maxSafeBasal + 1e-9 &&
            finalBolus.isFinite() &&
            finalBolus >= 0.0 &&
            finalBolus <= constraints.maxBolusUnits + 1e-9 &&
            (constraints.maxIobUnits <= 0.0 || finalPositiveTbrDev + finalBolus <= exposureCapacity + 1e-9)
        if (!invariantsHold) {
            val safeFallback = ActuationCommand(
                rateUph = 0.0,
                durationMinutes = durationMinutes,
                bolusUnits = null,
                eventualBgMgdl = eventualBgMgdl,
                targetBgMgdl = targetBgMgdl,
                insulinReqUnits = 0.0,
                limitingFactor = "SAFETY_POST_CHECK_SUSPEND",
                reason = "Post-quantization safety invariant check failed; suspended delivery",
                valid = true,
                smbAllowed = false
            )
            return SafetySupervisionResult(
                command = safeFallback,
                violations = violations.toList(),
                overridden = true,
                reason = safeFallback.reason
            )
        }
        val command = ActuationCommand(
            rateUph = rate,
            durationMinutes = durationMinutes,
            bolusUnits = bolus,
            eventualBgMgdl = eventualBgMgdl,
            targetBgMgdl = targetBgMgdl,
            insulinReqUnits = insulinReqUnits,
            limitingFactor = limitingFactor,
            reason = reason,
            valid = true,
            smbAllowed = smbAllowed
        )
        return SafetySupervisionResult(
            command = command,
            violations = violations.toList(),
            overridden = true,
            reason = reason
        )
    }

    private fun validateInput(input: SafetySupervisionInput): String? {
        val c = input.constraints
        if (!c.scheduledBasalUph.isFinite() || c.scheduledBasalUph < 0.0) {
            return "scheduledBasalUph must be finite and >= 0"
        }
        if (!c.maxBasalUph.isFinite() || c.maxBasalUph < 0.0) {
            return "maxBasalUph must be finite and >= 0"
        }
        if (!c.maxDailyBasalUph.isFinite() || c.maxDailyBasalUph < 0.0) {
            return "maxDailyBasalUph must be finite and >= 0"
        }
        if (!c.maxDailySafetyMultiplier.isFinite() || c.maxDailySafetyMultiplier <= 0.0) {
            return "maxDailySafetyMultiplier must be finite and > 0"
        }
        if (!c.currentBasalSafetyMultiplier.isFinite() || c.currentBasalSafetyMultiplier <= 0.0) {
            return "currentBasalSafetyMultiplier must be finite and > 0"
        }
        if (!c.maxBolusUnits.isFinite() || c.maxBolusUnits < 0.0) {
            return "maxBolusUnits must be finite and >= 0"
        }
        if (!c.maxIobUnits.isFinite()) {
            return "maxIobUnits must be finite"
        }
        if (!c.currentAppIobUnits.isFinite()) {
            return "currentAppIobUnits must be finite"
        }
        if (!c.basalStepUph.isFinite() || c.basalStepUph < 0.0) {
            return "basalStepUph must be finite and >= 0"
        }
        if (!c.bolusStepUnits.isFinite() || c.bolusStepUnits < 0.0) {
            return "bolusStepUnits must be finite and >= 0"
        }
        if (!c.currentTempRateUph.isFinite() || c.currentTempRateUph < 0.0) {
            return "currentTempRateUph must be finite and >= 0"
        }

        val g = input.glucose
        if (!g.isfMgdlPerU.isFinite() || g.isfMgdlPerU <= 0.0) {
            return "isfMgdlPerU must be finite and > 0"
        }
        if (!g.appIobActivityUPerMin.isFinite()) {
            return "appIobActivityUPerMin must be finite"
        }
        g.estimatedPlasmaMmolL?.let {
            if (!it.isFinite() || it <= 0.0) return "estimatedPlasmaMmolL must be finite and > 0"
        }
        g.measuredCgmMmolL?.let {
            if (!it.isFinite() || it <= 0.0) return "measuredCgmMmolL must be finite and > 0"
        }
        g.lastKnownCgmMmolL?.let {
            if (!it.isFinite() || it <= 0.0) return "lastKnownCgmMmolL must be finite and > 0"
        }
        g.cgmDeltaMmolLPer5Min?.let {
            if (!it.isFinite()) return "cgmDeltaMmolLPer5Min must be finite"
        }
        g.cgmShortAvgDeltaMmolLPer5Min?.let {
            if (!it.isFinite()) return "cgmShortAvgDeltaMmolLPer5Min must be finite"
        }
        g.lastKnownCgmDeltaMmolLPer5Min?.let {
            if (!it.isFinite()) return "lastKnownCgmDeltaMmolLPer5Min must be finite"
        }

        val cfg = config
        if (!cfg.hardHypoSuspendMmolL.isFinite() || cfg.hardHypoSuspendMmolL <= 0.0) {
            return "hardHypoSuspendMmolL must be finite and > 0"
        }
        if (!cfg.hypoFloorMmolL.isFinite() || cfg.hypoFloorMmolL <= 0.0) {
            return "hypoFloorMmolL must be finite and > 0"
        }
        if (!cfg.predictiveLowSuspendMmolL.isFinite() || cfg.predictiveLowSuspendMmolL <= 0.0) {
            return "predictiveLowSuspendMmolL must be finite and > 0"
        }
        if (cfg.predictiveLowHorizonMinutes <= 0) {
            return "predictiveLowHorizonMinutes must be > 0"
        }
        if (!cfg.predictiveLowMaxSlopeMmolPerMin.isFinite() ||
            cfg.predictiveLowMaxSlopeMmolPerMin <= 0.0
        ) {
            return "predictiveLowMaxSlopeMmolPerMin must be finite and > 0"
        }
        if (!cfg.predictiveLowIobDropWeight.isFinite() || cfg.predictiveLowIobDropWeight <= 0.0) {
            return "predictiveLowIobDropWeight must be finite and > 0"
        }
        if (cfg.staleCgmCutoffMinutes <= 0) {
            return "staleCgmCutoffMinutes must be > 0"
        }
        if (cfg.maxFutureSkewMs < 0L) {
            return "maxFutureSkewMs must be >= 0"
        }
        if (!cfg.staleSuspendGlucoseMmolL.isFinite() || cfg.staleSuspendGlucoseMmolL <= 0.0) {
            return "staleSuspendGlucoseMmolL must be finite and > 0"
        }
        if (cfg.minInterBolusLockoutMs < 0L) {
            return "minInterBolusLockoutMs must be >= 0"
        }
        if (input.tbrDurationMinutes <= 0) {
            return "tbrDurationMinutes must be > 0"
        }
        return null
    }

    private fun limitingFactorFor(
        violations: List<SafetyViolation>,
        stale: Boolean,
        staleSuspend: Boolean
    ): String {
        if (stale) return if (staleSuspend) "STALE_CGM_SUSPEND" else "STALE_CGM_BASAL_CAP"
        return when {
            SafetyViolation.NON_FINITE_OR_INVALID_COMMAND in violations -> "NON_FINITE_COMMAND"
            SafetyViolation.HARD_HYPO_SUSPEND in violations -> "HYPO_SUSPEND"
            SafetyViolation.PREDICTIVE_LOW_SUSPEND in violations -> "PLGS_SUSPEND"
            SafetyViolation.HYPO_FLOOR_BASAL_CAP in violations -> "HYPO_FLOOR"
            SafetyViolation.SET_FAILURE_CAP in violations -> "SET_FAILURE_CAP"
            SafetyViolation.LGS_VIOLATION in violations -> "LGS"
            SafetyViolation.SMB_DISALLOWED in violations -> "SMB_DISALLOWED"
            SafetyViolation.TEMP_BASAL_FALLBACK_SMB in violations -> "TEMP_BASAL_FALLBACK"
            SafetyViolation.SOLVER_FALLBACK_SMB in violations -> "SOLVER_FALLBACK"
            SafetyViolation.MIN_INTER_BOLUS_LOCKOUT in violations -> "ET5604_LOCKOUT"
            SafetyViolation.SMB_INTERVAL_GATE in violations -> "SMB_INTERVAL_GATE"
            SafetyViolation.MAX_SAFE_BASAL_EXCEEDED in violations -> "MAX_SAFE_BASAL"
            SafetyViolation.MAX_BOLUS_EXCEEDED in violations -> "MAX_BOLUS"
            SafetyViolation.MAX_SMB_BASAL_MINUTES_EXCEEDED in violations -> "MAX_SMB_BASAL_MINUTES"
            SafetyViolation.JOINT_EXPOSURE_EXCEEDED in violations -> "JOINT_EXPOSURE"
            SafetyViolation.QUANTIZATION_NON_CONFORMANT in violations -> "QUANTIZATION"
            else -> violations.firstOrNull()?.name ?: "OK"
        }
    }

    private fun reasonFor(limitingFactor: String, violations: List<SafetyViolation>): String = when (limitingFactor) {
        "NON_FINITE_COMMAND" -> "Candidate command contained non-finite or invalid fields; safe fallback applied"
        "STALE_CGM_SUSPEND" -> "Stale or missing CGM: insulin suspended"
        "STALE_CGM_BASAL_CAP" -> "Stale or missing CGM: capped to scheduled basal with SMB suppressed"
        "HYPO_SUSPEND" -> "Hard low-glucose suspend at or below ${config.hardHypoSuspendMmolL} mmol/L"
        "PLGS_SUSPEND" -> "Predictive low-glucose suspend triggered"
        "HYPO_FLOOR" -> "Glucose at or below hypo floor ${config.hypoFloorMmolL} mmol/L: SMB suppressed and TBR capped"
        "SET_FAILURE_CAP" -> "Set failure detected: delivery capped at scheduled basal with SMB suppressed"
        "LGS" -> "Low-glucose suspend: TBR capped at scheduled basal with SMB suppressed"
        "SMB_DISALLOWED" -> "SMB not allowed by constraints"
        "TEMP_BASAL_FALLBACK" -> "Temp basal fallback active: SMB suppressed"
        "SOLVER_FALLBACK" -> "Solver fallback active: SMB suppressed"
        "ET5604_LOCKOUT" -> "Minimum inter-bolus lock-out active (FSCA ET5604)"
        "SMB_INTERVAL_GATE" -> "SMB interval gate active"
        "MAX_SAFE_BASAL" -> "Basal rate capped at independent max safe basal"
        "MAX_BOLUS" -> "Bolus capped at max bolus"
        "MAX_SMB_BASAL_MINUTES" -> "SMB capped at max SMB basal minutes"
        "JOINT_EXPOSURE" -> "Joint TBR + SMB IOB exposure cap enforced"
        "QUANTIZATION" -> "Output quantized to pump delivery steps"
        else -> "Safety constraints applied: ${violations.joinToString()}"
    }

    private fun quantizeRate(rate: Double, step: Double, cap: Double): Double {
        if (!rate.isFinite() || !step.isFinite() || !cap.isFinite()) return 0.0
        if (rate <= 0.0 || cap <= 0.0) return 0.0
        val clamped = min(rate, cap)
        if (step <= 0.0) return round4(clamped)
        var rounded = round4(round(clamped / step) * step)
        if (rounded > cap + 1e-9) {
            rounded = round4(floor((cap + 1e-9) / step) * step)
        }
        if (rounded > cap + 1e-9) {
            rounded = round4(max(0.0, rounded - step))
        }
        return max(0.0, rounded)
    }

    private fun quantizeRateDown(rate: Double, step: Double, cap: Double): Double {
        if (!rate.isFinite() || !step.isFinite() || !cap.isFinite()) return 0.0
        if (rate <= 0.0 || cap <= 0.0) return 0.0
        val clamped = min(rate, cap)
        if (step <= 0.0) return round4(clamped)
        var down = round4(floor((clamped + 1e-9) / step) * step)
        if (down > cap + 1e-9) {
            down = round4(floor((cap + 1e-9) / step) * step)
        }
        return max(0.0, down)
    }

    private fun quantizeBolusDown(units: Double, stepUnits: Double, capUnits: Double): Double {
        if (!units.isFinite() || !stepUnits.isFinite() || !capUnits.isFinite()) return 0.0
        if (units <= 0.0 || capUnits <= 0.0) return 0.0
        val clamped = min(units, capUnits)
        if (stepUnits <= 0.0) return round4(clamped)
        var down = round4(floor((clamped + 1e-9) / stepUnits) * stepUnits)
        if (down > capUnits + 1e-9) {
            down = round4(floor((capUnits + 1e-9) / stepUnits) * stepUnits)
        }
        if (down > capUnits + 1e-9) {
            down = round4(max(0.0, down - stepUnits))
        }
        return max(0.0, down)
    }

    private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0

    companion object {
        const val SMB_INTERVAL_TOLERANCE_MS: Long = 6_000L
    }
}
