package app.aaps.plus.closedloop.core.safety

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

class SafetySupervisorTest {

    private val nowMs = 10_000_000L

    private fun constraints(
        scheduledBasalUph: Double = 0.8,
        maxBasalUph: Double = 5.0,
        maxDailyBasalUph: Double = 25.0,
        maxDailySafetyMultiplier: Double = 3.0,
        currentBasalSafetyMultiplier: Double = 4.0,
        maxBolusUnits: Double = 5.0,
        maxIobUnits: Double = 7.0,
        currentAppIobUnits: Double = 0.0,
        basalStepUph: Double = 0.05,
        bolusStepUnits: Double = 0.05,
        smbAllowed: Boolean = true,
        tempBasalFallback: Boolean = false,
        smbIntervalMinutes: Int = 3,
        lastBolusTimeMs: Long = 0L,
        maxSmbBasalMinutes: Int = 60,
        currentTempRateUph: Double = 0.0
    ) = MpcConstraints(
        scheduledBasalUph = scheduledBasalUph,
        maxBasalUph = maxBasalUph,
        maxDailyBasalUph = maxDailyBasalUph,
        maxDailySafetyMultiplier = maxDailySafetyMultiplier,
        currentBasalSafetyMultiplier = currentBasalSafetyMultiplier,
        maxBolusUnits = maxBolusUnits,
        maxIobUnits = maxIobUnits,
        currentAppIobUnits = currentAppIobUnits,
        basalStepUph = basalStepUph,
        bolusStepUnits = bolusStepUnits,
        smbAllowed = smbAllowed,
        tempBasalFallback = tempBasalFallback,
        smbIntervalMinutes = smbIntervalMinutes,
        lastBolusTimeMs = lastBolusTimeMs,
        maxSmbBasalMinutes = maxSmbBasalMinutes,
        currentTempRateUph = currentTempRateUph
    )

    private fun glucose(
        estimated: Double? = 7.0,
        measured: Double? = 7.0,
        readingTimeMs: Long? = nowMs - 60_000L,
        delta: Double? = 0.0,
        shortAvgDelta: Double? = 0.0,
        gapActive: Boolean = false,
        lastKnown: Double? = null,
        lastKnownDelta: Double? = null,
        appIobActivity: Double = 0.0,
        isfMgdlPerU: Double = 40.0
    ) = SafetyGlucoseEvidence(
        estimatedPlasmaMmolL = estimated,
        measuredCgmMmolL = measured,
        measuredReadingTimeMs = readingTimeMs,
        cgmDeltaMmolLPer5Min = delta,
        cgmShortAvgDeltaMmolLPer5Min = shortAvgDelta,
        gapActive = gapActive,
        lastKnownCgmMmolL = lastKnown,
        lastKnownCgmDeltaMmolLPer5Min = lastKnownDelta,
        appIobActivityUPerMin = appIobActivity,
        isfMgdlPerU = isfMgdlPerU
    )

    private fun candidate(
        rateUph: Double? = 1.5,
        durationMinutes: Int? = 30,
        bolusUnits: Double? = 0.3,
        eventualBgMgdl: Double? = 120.0,
        targetBgMgdl: Double? = 110.0,
        insulinReqUnits: Double? = 0.5,
        limitingFactor: String = "MPC",
        reason: String = "MPC TBR with SMB",
        valid: Boolean = true,
        smbAllowed: Boolean = true
    ) = ActuationCommand(
        rateUph = rateUph,
        durationMinutes = durationMinutes,
        bolusUnits = bolusUnits,
        eventualBgMgdl = eventualBgMgdl,
        targetBgMgdl = targetBgMgdl,
        insulinReqUnits = insulinReqUnits,
        limitingFactor = limitingFactor,
        reason = reason,
        valid = valid,
        smbAllowed = smbAllowed
    )

    private fun input(
        candidate: ActuationCommand = candidate(),
        constraints: MpcConstraints = constraints(),
        glucose: SafetyGlucoseEvidence = glucose(),
        solverUsedFallback: Boolean = false,
        setFailureStatus: SetFailureStatus = SetFailureStatus(),
        tbrDurationMinutes: Int = 30
    ) = SafetySupervisionInput(
        nowMs = nowMs,
        candidate = candidate,
        constraints = constraints,
        glucose = glucose,
        solverUsedFallback = solverUsedFallback,
        setFailureStatus = setFailureStatus,
        tbrDurationMinutes = tbrDurationMinutes
    )

    private fun assertClose(actual: Double?, expected: Double, tolerance: Double = 1e-9) {
        val value = actual ?: throw AssertionError("Expected $expected but was null")
        assertThat(value).isWithin(tolerance).of(expected)
    }

    private fun assertRejected(input: SafetySupervisionInput, supervisor: SafetySupervisor = SafetySupervisor()) {
        val result = supervisor.supervise(input)
        assertThat(result.command.valid).isFalse()
        assertThat(result.command.limitingFactor).isEqualTo("NON_FINITE_INPUT")
        assertThat(result.command.rateUph).isNull()
        assertThat(result.command.durationMinutes).isNull()
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.violations).containsExactly(SafetyViolation.NON_FINITE_OR_INVALID_INPUT)
        assertThat(result.overridden).isTrue()
        assertThat(result.reason).isNotEmpty()
    }

    @Test
    fun `clean valid candidate passes through unchanged`() {
        val original = candidate()
        val result = SafetySupervisor().supervise(input(candidate = original))

        assertThat(result.overridden).isFalse()
        assertThat(result.violations).isEmpty()
        assertThat(result.reason).isEqualTo("OK")
        assertThat(result.command).isEqualTo(original)
    }

    @Test
    fun `rejects non-finite and invalid constraint inputs`() {
        val base = input()
        val cases = listOf(
            base.copy(constraints = constraints(scheduledBasalUph = Double.NaN)),
            base.copy(constraints = constraints(scheduledBasalUph = -0.1)),
            base.copy(constraints = constraints(maxBasalUph = Double.POSITIVE_INFINITY)),
            base.copy(constraints = constraints(maxBasalUph = -1.0)),
            base.copy(constraints = constraints(maxDailyBasalUph = Double.NaN)),
            base.copy(constraints = constraints(maxDailyBasalUph = -1.0)),
            base.copy(constraints = constraints(maxDailySafetyMultiplier = 0.0)),
            base.copy(constraints = constraints(maxDailySafetyMultiplier = Double.POSITIVE_INFINITY)),
            base.copy(constraints = constraints(currentBasalSafetyMultiplier = -1.0)),
            base.copy(constraints = constraints(currentBasalSafetyMultiplier = Double.NaN)),
            base.copy(constraints = constraints(maxBolusUnits = Double.NEGATIVE_INFINITY)),
            base.copy(constraints = constraints(maxBolusUnits = -0.5)),
            base.copy(constraints = constraints(maxIobUnits = Double.NaN)),
            base.copy(constraints = constraints(currentAppIobUnits = Double.POSITIVE_INFINITY)),
            base.copy(constraints = constraints(basalStepUph = -0.05)),
            base.copy(constraints = constraints(bolusStepUnits = Double.NaN)),
            base.copy(constraints = constraints(currentTempRateUph = -1.0)),
            base.copy(constraints = constraints(currentTempRateUph = Double.POSITIVE_INFINITY))
        )
        cases.forEach { assertRejected(it) }
    }

    @Test
    fun `rejects non-finite and invalid glucose evidence`() {
        val base = input()
        val cases = listOf(
            base.copy(glucose = glucose(isfMgdlPerU = 0.0)),
            base.copy(glucose = glucose(isfMgdlPerU = Double.NaN)),
            base.copy(glucose = glucose(isfMgdlPerU = Double.POSITIVE_INFINITY)),
            base.copy(glucose = glucose(appIobActivity = Double.NaN)),
            base.copy(glucose = glucose(appIobActivity = Double.NEGATIVE_INFINITY)),
            base.copy(glucose = glucose(estimated = 0.0)),
            base.copy(glucose = glucose(estimated = Double.NaN)),
            base.copy(glucose = glucose(measured = -1.0)),
            base.copy(glucose = glucose(measured = Double.POSITIVE_INFINITY)),
            base.copy(glucose = glucose(lastKnown = 0.0)),
            base.copy(glucose = glucose(lastKnown = Double.NEGATIVE_INFINITY)),
            base.copy(glucose = glucose(delta = Double.NaN)),
            base.copy(glucose = glucose(delta = Double.POSITIVE_INFINITY)),
            base.copy(glucose = glucose(shortAvgDelta = Double.NEGATIVE_INFINITY)),
            base.copy(glucose = glucose(lastKnownDelta = Double.NaN))
        )
        cases.forEach { assertRejected(it) }
    }

    @Test
    fun `rejects invalid config and tbr duration`() {
        val base = input()
        assertRejected(base.copy(tbrDurationMinutes = 0))
        assertRejected(base.copy(tbrDurationMinutes = -5))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(hardHypoSuspendMmolL = 0.0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(hardHypoSuspendMmolL = Double.NaN)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(hypoFloorMmolL = -1.0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(predictiveLowSuspendMmolL = Double.POSITIVE_INFINITY)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(predictiveLowHorizonMinutes = 0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(predictiveLowMaxSlopeMmolPerMin = 0.0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(predictiveLowIobDropWeight = Double.NaN)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(staleCgmCutoffMinutes = 0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(staleSuspendGlucoseMmolL = 0.0)))
        assertRejected(base, SafetySupervisor(SafetySupervisorConfig(minInterBolusLockoutMs = -1L)))
    }

    @Test
    fun `invalid candidate command is rejected early without overriding`() {
        val original = ActuationCommand(
            rateUph = 2.0,
            durationMinutes = 30,
            bolusUnits = 0.5,
            limitingFactor = "SOLVER",
            reason = "",
            valid = false
        )
        val result = SafetySupervisor().supervise(input(candidate = original))

        assertThat(result.overridden).isFalse()
        assertThat(result.violations).containsExactly(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND)
        assertThat(result.reason).isEqualTo("Invalid candidate command")
        assertThat(result.command.valid).isFalse()
        assertThat(result.command.rateUph).isNull()
        assertThat(result.command.durationMinutes).isNull()
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.command.limitingFactor).isEqualTo("SOLVER")
    }

    @Test
    fun `non-finite candidate fields with valid true are intercepted and replaced with finite fallback`() {
        val original = candidate(
            rateUph = Double.NaN,
            durationMinutes = 30,
            bolusUnits = 0.4,
            eventualBgMgdl = Double.NaN,
            targetBgMgdl = Double.POSITIVE_INFINITY,
            insulinReqUnits = Double.NEGATIVE_INFINITY
        )
        val result = SafetySupervisor().supervise(input(candidate = original))

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND)
        assertThat(result.command.valid).isTrue()
        assertThat(result.command.limitingFactor).isEqualTo("NON_FINITE_COMMAND")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.rateUph!!.isFinite()).isTrue()
        assertThat(result.command.durationMinutes).isEqualTo(30)
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.command.eventualBgMgdl).isNull()
        assertThat(result.command.targetBgMgdl).isNull()
        assertThat(result.command.insulinReqUnits).isNull()
    }

    @Test
    fun `non-finite candidate with low or falling glucose falls back to zero rate`() {
        val falling = glucose(
            estimated = 6.0,
            measured = 6.0,
            delta = -0.2,
            shortAvgDelta = -0.2
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = Double.POSITIVE_INFINITY), glucose = falling)
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND)
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `stale cgm with high last bg caps at scheduled basal and suppresses smb`() {
        val stale = glucose(
            estimated = null,
            measured = 9.0,
            readingTimeMs = nowMs - 13 * 60_000L,
            delta = 0.0,
            shortAvgDelta = 0.0
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = stale)
        )

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_BASAL_CAP")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.command.valid).isTrue()
        assertThat(result.command.smbAllowed).isFalse()
    }

    @Test
    fun `stale or gap low reading suspends even when a higher last known bg exists`() {
        val staleLow = glucose(
            estimated = 8.0,
            measured = 4.5,
            readingTimeMs = nowMs - 13 * 60_000L,
            lastKnown = 10.0,
            lastKnownDelta = 0.0
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = staleLow)
        )
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_SUSPEND")
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.command.smbAllowed).isFalse()

        val gapLow = glucose(
            estimated = 8.0,
            measured = 4.5,
            readingTimeMs = nowMs - 60_000L,
            gapActive = true,
            lastKnown = 10.0
        )
        val gapResult = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = gapLow)
        )
        assertThat(gapResult.command.limitingFactor).isEqualTo("STALE_CGM_SUSPEND")
        assertClose(gapResult.command.rateUph, 0.0)
        assertThat(gapResult.command.bolusUnits).isNull()
        assertThat(gapResult.command.smbAllowed).isFalse()
    }

    @Test
    fun `future dated low reading is not trusted for the stale branch`() {
        val futureLow = glucose(
            estimated = 8.0,
            measured = 3.0,
            readingTimeMs = nowMs + 5 * 60_000L,
            lastKnown = 8.0,
            lastKnownDelta = 0.0
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = futureLow)
        )
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_BASAL_CAP")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.bolusUnits).isNull()
        assertThat(result.command.smbAllowed).isFalse()
    }

    @Test
    fun `stale cgm with low last known bg suspends`() {
        val stale = glucose(
            estimated = null,
            measured = 9.0,
            readingTimeMs = nowMs - 13 * 60_000L,
            lastKnown = 4.9,
            lastKnownDelta = 0.0
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = stale)
        )

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_SUSPEND")
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `stale cgm falling toward low suspends`() {
        val stale = glucose(
            estimated = null,
            measured = 9.0,
            readingTimeMs = nowMs - 13 * 60_000L,
            lastKnown = 5.5,
            lastKnownDelta = -0.45
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = stale)
        )
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_SUSPEND")
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `missing or gap cgm suspends when no last bg is available`() {
        val missing = glucose(
            estimated = null,
            measured = null,
            readingTimeMs = nowMs - 60_000L
        )
        val gap = glucose(
            estimated = null,
            measured = null,
            readingTimeMs = nowMs - 60_000L,
            gapActive = true
        )
        val staleReading = glucose(
            estimated = null,
            measured = null,
            readingTimeMs = null
        )
        val supervisor = SafetySupervisor()
        listOf(missing, gap, staleReading).forEach { g ->
            val result = supervisor.supervise(
                input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = g)
            )
            assertThat(result.overridden).isTrue()
            assertThat(result.violations).contains(SafetyViolation.STALE_OR_MISSING_CGM)
            assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_SUSPEND")
            assertClose(result.command.rateUph, 0.0)
            assertThat(result.command.bolusUnits).isNull()
        }
    }

    @Test
    fun `gap cgm with high last measured bg caps at scheduled basal`() {
        val gap = glucose(
            estimated = null,
            measured = 9.0,
            readingTimeMs = nowMs - 60_000L,
            gapActive = true
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = gap)
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(result.command.limitingFactor).isEqualTo("STALE_CGM_BASAL_CAP")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `hard hypo suspends using minimum of estimated and measured glucose`() {
        val laggingEkfHigh = glucose(estimated = 6.5, measured = 4.2)
        val laggingEkfLow = glucose(estimated = 4.2, measured = 6.5)
        val exactBoundary = glucose(estimated = 4.3, measured = 4.3)
        val supervisor = SafetySupervisor()
        listOf(laggingEkfHigh, laggingEkfLow, exactBoundary).forEach { g ->
            val result = supervisor.supervise(
                input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = g)
            )
            assertThat(result.overridden).isTrue()
            assertThat(result.violations).contains(SafetyViolation.HARD_HYPO_SUSPEND)
            assertThat(result.command.limitingFactor).isEqualTo("HYPO_SUSPEND")
            assertClose(result.command.rateUph, 0.0)
            assertThat(result.command.bolusUnits).isNull()
        }
    }

    @Test
    fun `plgs suspends on falling measured cgm trend`() {
        val falling = glucose(
            estimated = 7.0,
            measured = 6.0,
            delta = -0.5,
            shortAvgDelta = -0.5
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = falling)
        )

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.PREDICTIVE_LOW_SUSPEND)
        assertThat(result.command.limitingFactor).isEqualTo("PLGS_SUSPEND")
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `plgs suspends on high aaps iob activity with flat cgm`() {
        val highIob = glucose(
            estimated = 5.5,
            measured = 5.5,
            delta = 0.0,
            shortAvgDelta = 0.0,
            appIobActivity = 0.06,
            isfMgdlPerU = 40.0
        )
        val expectedProjected = 5.5 - 0.06 * 30 * (40.0 / HovorkaUnits.MMOLL_TO_MGDL) * 0.35
        assertThat(expectedProjected).isLessThan(4.3)

        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = highIob)
        )

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.PREDICTIVE_LOW_SUSPEND)
        assertThat(result.command.limitingFactor).isEqualTo("PLGS_SUSPEND")
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `plgs slope is clamped to configured max falling slope`() {
        val steepFall = glucose(
            estimated = 11.0,
            measured = 11.0,
            delta = -3.0,
            shortAvgDelta = -3.0
        )
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = steepFall)
        )
        assertThat(result.violations).contains(SafetyViolation.PREDICTIVE_LOW_SUSPEND)
        assertClose(result.command.rateUph, 0.0)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `plgs does not falsely suspend on stable euglycaemia or rising cgm`() {
        val stable = glucose(estimated = 6.5, measured = 6.5, delta = 0.0, shortAvgDelta = 0.0)
        val rising = glucose(
            estimated = 4.8,
            measured = 4.8,
            delta = 0.5,
            shortAvgDelta = 0.5
        )
        val supervisor = SafetySupervisor()

        val stableResult = supervisor.supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = stable)
        )
        assertThat(stableResult.overridden).isFalse()
        assertThat(stableResult.violations).isEmpty()

        val risingResult = supervisor.supervise(
            input(candidate = candidate(rateUph = 1.0, bolusUnits = null), glucose = rising)
        )
        assertThat(risingResult.overridden).isFalse()
        assertThat(risingResult.violations).isEmpty()
        assertClose(risingResult.command.rateUph, 1.0)
    }

    @Test
    fun `hypo floor caps tbr at scheduled basal and strips smb`() {
        val nearLow = glucose(estimated = 4.5, measured = 4.5, delta = 0.0, shortAvgDelta = 0.0)
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 2.0, bolusUnits = 0.4), glucose = nearLow)
        )

        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.HYPO_FLOOR_BASAL_CAP)
        assertThat(result.command.limitingFactor).isEqualTo("HYPO_FLOOR")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `set failure detected caps tbr and strips smb while suspected does not`() {
        val supervisor = SafetySupervisor()
        val detected = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                setFailureStatus = SetFailureStatus(state = SetFailureState.DETECTED)
            )
        )
        assertThat(detected.overridden).isTrue()
        assertThat(detected.violations).contains(SafetyViolation.SET_FAILURE_CAP)
        assertThat(detected.command.limitingFactor).isEqualTo("SET_FAILURE_CAP")
        assertClose(detected.command.rateUph, 0.8)
        assertThat(detected.command.bolusUnits).isNull()

        val capsFlag = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                setFailureStatus = SetFailureStatus(state = SetFailureState.OK, capsDeliveryAtScheduledBasal = true)
            )
        )
        assertThat(capsFlag.violations).contains(SafetyViolation.SET_FAILURE_CAP)
        assertClose(capsFlag.command.rateUph, 0.8)
        assertThat(capsFlag.command.bolusUnits).isNull()

        val suspected = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                setFailureStatus = SetFailureStatus(state = SetFailureState.SUSPECTED)
            )
        )
        assertThat(suspected.overridden).isFalse()
        assertThat(suspected.violations).isEmpty()
        assertClose(suspected.command.rateUph, 1.5)
        assertClose(suspected.command.bolusUnits, 0.3)
    }

    @Test
    fun `lgs violation caps tbr at scheduled basal and strips smb`() {
        val result = SafetySupervisor().supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(maxIobUnits = 0.0)
            )
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.LGS_VIOLATION)
        assertThat(result.command.limitingFactor).isEqualTo("LGS")
        assertClose(result.command.rateUph, 0.8)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `smb permission gates strip bolus`() {
        val supervisor = SafetySupervisor()
        val disallowed = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbAllowed = false)
            )
        )
        assertThat(disallowed.overridden).isTrue()
        assertThat(disallowed.violations).contains(SafetyViolation.SMB_DISALLOWED)
        assertThat(disallowed.command.limitingFactor).isEqualTo("SMB_DISALLOWED")
        assertClose(disallowed.command.rateUph, 1.5)
        assertThat(disallowed.command.bolusUnits).isNull()

        val tempBasal = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(tempBasalFallback = true)
            )
        )
        assertThat(tempBasal.violations).contains(SafetyViolation.TEMP_BASAL_FALLBACK_SMB)
        assertThat(tempBasal.command.limitingFactor).isEqualTo("TEMP_BASAL_FALLBACK")
        assertClose(tempBasal.command.rateUph, 1.5)
        assertThat(tempBasal.command.bolusUnits).isNull()

        val solverFallback = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                solverUsedFallback = true
            )
        )
        assertThat(solverFallback.violations).contains(SafetyViolation.SOLVER_FALLBACK_SMB)
        assertThat(solverFallback.command.limitingFactor).isEqualTo("SOLVER_FALLBACK")
        assertClose(solverFallback.command.rateUph, 1.5)
        assertThat(solverFallback.command.bolusUnits).isNull()
    }

    @Test
    fun `et5604 one minute inter bolus lockout applies even when smb interval is zero`() {
        val supervisor = SafetySupervisor()
        val c = constraints(smbIntervalMinutes = 0, lastBolusTimeMs = nowMs - 30_000L)
        val result = supervisor.supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), constraints = c)
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(result.command.limitingFactor).isEqualTo("ET5604_LOCKOUT")
        assertClose(result.command.rateUph, 1.5)
        assertThat(result.command.bolusUnits).isNull()

        val zeroElapsed = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 0, lastBolusTimeMs = nowMs)
            )
        )
        assertThat(zeroElapsed.violations).contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(zeroElapsed.command.bolusUnits).isNull()

        val futureBolus = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 0, lastBolusTimeMs = nowMs + 5_000L)
            )
        )
        assertThat(futureBolus.violations).contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(futureBolus.command.bolusUnits).isNull()

        val zeroLockoutConfig = SafetySupervisor(SafetySupervisorConfig(minInterBolusLockoutMs = 0L))
        val zeroConfigResult = zeroLockoutConfig.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 0, lastBolusTimeMs = nowMs)
            )
        )
        assertThat(zeroConfigResult.violations).contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(zeroConfigResult.command.bolusUnits).isNull()
    }

    @Test
    fun `smb interval gate blocks bolus inside configured interval after lockout expires`() {
        val c = constraints(smbIntervalMinutes = 3, lastBolusTimeMs = nowMs - 120_000L)
        val result = SafetySupervisor().supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), constraints = c)
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.SMB_INTERVAL_GATE)
        assertThat(result.violations).doesNotContain(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(result.command.limitingFactor).isEqualTo("SMB_INTERVAL_GATE")
        assertClose(result.command.rateUph, 1.5)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `joint exposure bound allows exact equality and clamps above limit`() {
        val supervisor = SafetySupervisor()
        val baseConstraints = constraints(
            scheduledBasalUph = 1.0,
            maxIobUnits = 2.0,
            currentAppIobUnits = 0.0,
            maxSmbBasalMinutes = 240,
            maxBolusUnits = 5.0
        )
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)

        val exact = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 0.0, bolusUnits = 2.0),
                constraints = baseConstraints,
                glucose = highGlucose
            )
        )
        assertThat(exact.overridden).isFalse()
        assertThat(exact.violations).isEmpty()
        assertClose(exact.command.rateUph, 0.0)
        assertClose(exact.command.bolusUnits, 2.0)

        val exceeded = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 0.0, bolusUnits = 2.4),
                constraints = baseConstraints,
                glucose = highGlucose
            )
        )
        assertThat(exceeded.overridden).isTrue()
        assertThat(exceeded.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertThat(exceeded.command.limitingFactor).isEqualTo("JOINT_EXPOSURE")
        assertClose(exceeded.command.rateUph, 0.0)
        assertClose(exceeded.command.bolusUnits, 2.0)
    }

    @Test
    fun `negative basal deviation never inflates smb budget`() {
        val c = constraints(
            scheduledBasalUph = 1.0,
            maxIobUnits = 2.0,
            currentAppIobUnits = 0.0,
            maxSmbBasalMinutes = 240,
            maxBolusUnits = 5.0
        )
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)
        val result = SafetySupervisor().supervise(
            input(
                candidate = candidate(rateUph = 0.0, bolusUnits = 2.2),
                constraints = c,
                glucose = highGlucose
            )
        )
        assertThat(result.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertClose(result.command.rateUph, 0.0)
        assertClose(result.command.bolusUnits, 2.0)
    }

    @Test
    fun `positive tbr and smb share joint exposure with exact equality and clamps`() {
        val supervisor = SafetySupervisor()
        val c = constraints(
            scheduledBasalUph = 1.0,
            maxIobUnits = 2.0,
            currentAppIobUnits = 0.5,
            maxSmbBasalMinutes = 240,
            maxBolusUnits = 5.0
        )
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)

        val exact = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, durationMinutes = 60, bolusUnits = 1.0),
                constraints = c,
                glucose = highGlucose
            )
        )
        assertThat(exact.overridden).isFalse()
        assertThat(exact.violations).isEmpty()
        assertClose(exact.command.rateUph, 1.5)
        assertClose(exact.command.bolusUnits, 1.0)

        val overBolus = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, durationMinutes = 60, bolusUnits = 1.2),
                constraints = c,
                glucose = highGlucose
            )
        )
        assertThat(overBolus.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertClose(overBolus.command.rateUph, 1.5)
        assertClose(overBolus.command.bolusUnits, 1.0)

        val overRate = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 2.5, durationMinutes = 60, bolusUnits = 0.5),
                constraints = c.copy(currentAppIobUnits = 1.0),
                glucose = highGlucose
            )
        )
        assertThat(overRate.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertClose(overRate.command.rateUph, 2.0)
        assertThat(overRate.command.bolusUnits).isNull()
    }

    @Test
    fun `max safe basal max bolus and max smb basal minutes caps are enforced`() {
        val supervisor = SafetySupervisor()
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)

        val maxBasal = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 4.0, bolusUnits = null),
                glucose = highGlucose
            )
        )
        assertThat(maxBasal.violations).contains(SafetyViolation.MAX_SAFE_BASAL_EXCEEDED)
        assertThat(maxBasal.command.limitingFactor).isEqualTo("MAX_SAFE_BASAL")
        assertClose(maxBasal.command.rateUph, 3.2)

        val maxBolus = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.0, bolusUnits = 0.8),
                constraints = constraints(maxBolusUnits = 0.5),
                glucose = highGlucose
            )
        )
        assertThat(maxBolus.violations).contains(SafetyViolation.MAX_BOLUS_EXCEEDED)
        assertThat(maxBolus.command.limitingFactor).isEqualTo("MAX_BOLUS")
        assertClose(maxBolus.command.bolusUnits, 0.5)

        val maxSmbMinutes = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.0, bolusUnits = 0.8),
                constraints = constraints(maxSmbBasalMinutes = 30),
                glucose = highGlucose
            )
        )
        assertThat(maxSmbMinutes.violations).contains(SafetyViolation.MAX_SMB_BASAL_MINUTES_EXCEEDED)
        assertThat(maxSmbMinutes.command.limitingFactor).isEqualTo("MAX_SMB_BASAL_MINUTES")
        assertClose(maxSmbMinutes.command.bolusUnits, 0.4)
    }

    @Test
    fun `post quantization rounds safely without violating caps or exposure`() {
        val supervisor = SafetySupervisor()
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)

        val offStep = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.37, durationMinutes = 30, bolusUnits = 0.32),
                glucose = highGlucose
            )
        )
        assertThat(offStep.overridden).isTrue()
        assertThat(offStep.violations).contains(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        assertThat(offStep.command.limitingFactor).isEqualTo("QUANTIZATION")
        assertClose(offStep.command.rateUph, 1.35)
        assertClose(offStep.command.bolusUnits, 0.30)

        val cappedRate = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.03, durationMinutes = 30, bolusUnits = null),
                constraints = constraints(
                    scheduledBasalUph = 1.0,
                    maxBasalUph = 1.03,
                    maxDailyBasalUph = 25.0,
                    maxDailySafetyMultiplier = 3.0,
                    currentBasalSafetyMultiplier = 4.0
                ),
                glucose = highGlucose
            )
        )
        assertThat(cappedRate.violations).contains(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        assertClose(cappedRate.command.rateUph, 1.0)
        assertThat(cappedRate.command.rateUph!!).isAtMost(1.03)

        val belowMinStep = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.0, durationMinutes = 30, bolusUnits = 0.02),
                glucose = highGlucose
            )
        )
        assertThat(belowMinStep.violations).contains(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        assertThat(belowMinStep.command.bolusUnits).isNull()
    }

    @Test
    fun `quantized off step bolus does not exceed joint exposure`() {
        val c = constraints(
            scheduledBasalUph = 1.0,
            maxIobUnits = 0.97,
            currentAppIobUnits = 0.0,
            maxSmbBasalMinutes = 240,
            maxBolusUnits = 5.0
        )
        val highGlucose = glucose(estimated = 10.0, measured = 10.0, delta = 0.0, shortAvgDelta = 0.0)
        val result = SafetySupervisor().supervise(
            input(
                candidate = candidate(rateUph = 1.5, durationMinutes = 60, bolusUnits = 0.53),
                constraints = c,
                glucose = highGlucose
            )
        )
        assertThat(result.violations).contains(SafetyViolation.JOINT_EXPOSURE_EXCEEDED)
        assertThat(result.violations).contains(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        assertClose(result.command.rateUph, 1.5)
        assertClose(result.command.bolusUnits, 0.45)
        val deviation = (result.command.rateUph!! - c.scheduledBasalUph) * 1.0
        assertThat(deviation + result.command.bolusUnits!!).isAtMost(0.97 + 1e-9)
    }

    @Test
    fun `maxSafeBasalUph is independent of optimizer and floors at zero`() {
        val supervisor = SafetySupervisor()
        assertClose(supervisor.maxSafeBasalUph(constraints()), 3.2)
        assertClose(
            supervisor.maxSafeBasalUph(
                constraints(maxBasalUph = 10.0, maxDailyBasalUph = 1.0, maxDailySafetyMultiplier = 3.0)
            ),
            3.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(
                constraints(
                    scheduledBasalUph = 2.0,
                    maxBasalUph = 10.0,
                    maxDailyBasalUph = 25.0,
                    currentBasalSafetyMultiplier = 4.0
                )
            ),
            8.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(maxIobUnits = 0.0)),
            3.2
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(scheduledBasalUph = Double.NaN)),
            0.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(maxBasalUph = Double.POSITIVE_INFINITY)),
            0.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(maxDailyBasalUph = Double.NaN)),
            0.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(maxDailySafetyMultiplier = Double.NEGATIVE_INFINITY)),
            0.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(currentBasalSafetyMultiplier = Double.NaN)),
            0.0
        )
        assertClose(
            supervisor.maxSafeBasalUph(constraints(scheduledBasalUph = -1.0)),
            0.0
        )
    }

    @Test
    fun `invalid candidate sanitizes non-finite telemetry fields`() {
        val original = ActuationCommand(
            rateUph = 2.0,
            durationMinutes = 30,
            bolusUnits = 0.5,
            eventualBgMgdl = Double.NaN,
            targetBgMgdl = Double.POSITIVE_INFINITY,
            insulinReqUnits = Double.NEGATIVE_INFINITY,
            limitingFactor = "SOLVER",
            reason = "bad",
            valid = false
        )
        val result = SafetySupervisor().supervise(input(candidate = original))
        assertThat(result.command.valid).isFalse()
        assertThat(result.command.eventualBgMgdl).isNull()
        assertThat(result.command.targetBgMgdl).isNull()
        assertThat(result.command.insulinReqUnits).isNull()
    }

    @Test
    fun `future dated cgm beyond max skew triggers stale safe fallback while minor skew passes`() {
        val supervisor = SafetySupervisor()
        val futureCgm = glucose(
            estimated = 8.0,
            measured = 14.0,
            readingTimeMs = nowMs + 5 * 60_000L,
            delta = 0.5,
            shortAvgDelta = 0.5,
            lastKnown = 8.0,
            lastKnownDelta = 0.0
        )
        val futureResult = supervisor.supervise(
            input(candidate = candidate(rateUph = 2.5, bolusUnits = 0.4), glucose = futureCgm)
        )
        assertThat(futureResult.overridden).isTrue()
        assertThat(futureResult.violations).contains(SafetyViolation.STALE_OR_MISSING_CGM)
        assertThat(futureResult.command.limitingFactor).isEqualTo("STALE_CGM_BASAL_CAP")
        assertClose(futureResult.command.rateUph, 0.8)
        assertThat(futureResult.command.bolusUnits).isNull()

        val minorSkew = glucose(
            estimated = 8.0,
            measured = 8.0,
            readingTimeMs = nowMs + 30_000L
        )
        val minorResult = supervisor.supervise(
            input(candidate = candidate(rateUph = 1.5, bolusUnits = 0.3), glucose = minorSkew)
        )
        assertThat(minorResult.overridden).isFalse()
        assertThat(minorResult.violations).isEmpty()
    }

    @Test
    fun `non-finite candidate duration falls back to input tbrDurationMinutes`() {
        val result = SafetySupervisor().supervise(
            input(
                candidate = candidate(rateUph = 1.5, durationMinutes = 0, bolusUnits = 0.3),
                tbrDurationMinutes = 60
            )
        )
        assertThat(result.violations).contains(SafetyViolation.NON_FINITE_OR_INVALID_COMMAND)
        assertThat(result.command.durationMinutes).isEqualTo(60)
        assertThat(result.command.bolusUnits).isNull()
    }

    @Test
    fun `smb interval gate honours six second tolerance while et5604 lockout remains strict`() {
        val supervisor = SafetySupervisor()
        val atTolerance = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 3, lastBolusTimeMs = nowMs - 174_000L)
            )
        )
        assertThat(atTolerance.overridden).isFalse()
        assertClose(atTolerance.command.bolusUnits, 0.3)

        val insideTolerance = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 3, lastBolusTimeMs = nowMs - 173_999L)
            )
        )
        assertThat(insideTolerance.violations).contains(SafetyViolation.SMB_INTERVAL_GATE)
        assertThat(insideTolerance.command.bolusUnits).isNull()

        val et5604Strict = supervisor.supervise(
            input(
                candidate = candidate(rateUph = 1.5, bolusUnits = 0.3),
                constraints = constraints(smbIntervalMinutes = 1, lastBolusTimeMs = nowMs - 59_999L)
            )
        )
        assertThat(et5604Strict.violations).contains(SafetyViolation.MIN_INTER_BOLUS_LOCKOUT)
        assertThat(et5604Strict.command.bolusUnits).isNull()
    }

    @Test
    fun `sub epsilon positive candidate bolus is stripped and recorded as quantization non conformant`() {
        val result = SafetySupervisor().supervise(
            input(
                candidate = candidate(rateUph = 1.0, bolusUnits = 1e-12),
                glucose = glucose(estimated = 9.0, measured = 9.0)
            )
        )
        assertThat(result.overridden).isTrue()
        assertThat(result.violations).contains(SafetyViolation.QUANTIZATION_NON_CONFORMANT)
        assertThat(result.command.bolusUnits).isNull()
    }
    /**
     * `smbAllowed` is only shown (see [ActuationCommand.smbAllowed]). It has to follow the decision this run
     * really made, so a run whose SMB the supervisor took away does not claim one was allowed.
     */
    @Test
    fun `smbAllowed follows what this run allowed, not what was asked for`() {
        val supervisor = SafetySupervisor()
        val plain = supervisor.supervise(input())
        assertThat(plain.command.smbAllowed).isTrue()

        val blocked = mapOf(
            "stale CGM" to input(glucose = glucose(gapActive = true, lastKnown = 9.0)),
            "future CGM" to input(glucose = glucose(estimated = 8.0, measured = 14.0, readingTimeMs = nowMs + 5 * 60_000L, lastKnown = 8.0, lastKnownDelta = 0.0)),
            "hypo floor" to input(glucose = glucose(estimated = 4.6, measured = 4.6)),
            "hard hypo" to input(glucose = glucose(estimated = 4.2, measured = 4.2)),
            "predictive low" to input(glucose = glucose(estimated = 6.0, measured = 6.0, delta = -0.5, shortAvgDelta = -0.5)),
            "set failure" to input(setFailureStatus = SetFailureStatus(state = SetFailureState.DETECTED, capsDeliveryAtScheduledBasal = true)),
            "LGS" to input(constraints = constraints(maxIobUnits = 0.0)),
            "SMB switched off" to input(constraints = constraints(smbAllowed = false)),
            "max bolus zero" to input(constraints = constraints(maxBolusUnits = 0.0)),
            "temp basal fallback" to input(constraints = constraints(tempBasalFallback = true)),
            "solver fallback" to input(solverUsedFallback = true),
            "interval gate" to input(constraints = constraints(lastBolusTimeMs = nowMs - 30_000L)),
            "joint exposure" to input(
                candidate = candidate(rateUph = 2.5, durationMinutes = 60, bolusUnits = 0.5),
                constraints = constraints(maxIobUnits = 2.0, currentAppIobUnits = 1.0)
            ),
            "exposure fully used by the TBR" to input(
                candidate = candidate(rateUph = 1.8, durationMinutes = 60, bolusUnits = null),
                constraints = constraints(maxIobUnits = 1.0, currentAppIobUnits = 0.0)
            )
        )
        blocked.forEach { (name, blockedInput) ->
            assertWithMessage(name).that(supervisor.supervise(blockedInput).command.smbAllowed).isFalse()
        }
    }

    /** Even when the run asked for no SMB at all, so nothing was taken away and no violation is recorded. */
    @Test
    fun `smbAllowed is false for a gate that no bolus ran into`() {
        val noBolus = candidate(bolusUnits = null)
        val gated = SafetySupervisor().supervise(
            input(candidate = noBolus, constraints = constraints(lastBolusTimeMs = nowMs - 30_000L))
        )
        assertThat(gated.violations).isEmpty()
        assertThat(gated.command.smbAllowed).isFalse()

        val free = SafetySupervisor().supervise(input(candidate = noBolus))
        assertThat(free.command.smbAllowed).isTrue()
    }

}
