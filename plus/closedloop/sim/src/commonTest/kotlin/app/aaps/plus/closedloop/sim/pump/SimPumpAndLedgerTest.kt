package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.objects.extensions.iobCalc
import app.aaps.core.objects.extensions.round
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimPumpAndLedgerTest {

    private val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T10:00:00Z")

    private fun makePump(
        maxBasal: Double = 4.0,
        maxIob: Double = 7.0,
        maxBolus: Double = 5.0,
        reservoir: Double = 200.0
    ): Triple<VirtualClock, SimEffectiveProfile, SimPump> {
        val clock = VirtualClock(startMs, "UTC")
        val cfg = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, 1.0)),
            isfMgdl = 50.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 100.0,
            maxBasalUph = maxBasal,
            maxIobUnits = maxIob,
            maxBolusUnits = maxBolus,
            basalStepUph = 0.05,
            bolusStepUnits = 0.05
        )
        val profile = SimEffectiveProfile(cfg, clock)
        return Triple(clock, profile, SimPump(clock, cfg, profile, initialReservoirUnits = reservoir))
    }

    @Test
    fun quantizationEnforcesLimitsAfterRoundingAndGuardsNonFiniteInputs() {
        val (_, _, pump) = makePump(maxBasal = 2.03, maxIob = 1.03)

        val tbr = pump.requestTempBasal(2.04, 30)
        assertEquals(CommandOutcome.SUCCESS, tbr.outcome)
        assertEquals(2.0, tbr.quantizedValue)

        val bolus = pump.requestBolus(1.04, currentAppIobUnits = 0.0, type = BS.Type.SMB)
        assertEquals(CommandOutcome.SUCCESS, bolus.outcome)
        assertEquals(1.0, bolus.quantizedValue)

        assertEquals(0.0, pump.quantizeBasalRate(Double.NaN))
        assertEquals(0.0, pump.quantizeBasalRate(Double.POSITIVE_INFINITY))
        assertEquals(0.0, pump.quantizeBolusUnits(Double.NaN, 1.0))
        assertEquals(0.0, pump.quantizeBolusUnits(1.0, Double.NaN))
        assertEquals(CommandOutcome.REJECTED_INVALID, pump.requestTempBasal(-1.0, 30).outcome)
        assertEquals(CommandOutcome.REJECTED_INVALID, pump.requestBolus(-0.5, currentAppIobUnits = 0.0).outcome)
    }

    @Test
    fun futureTempBasalSegmentBeyondNowIsNotProjectedIntoNormalIobArray() {
        val (clock, profile, _) = makePump()
        val tbStart = startMs - 5 * VirtualClock.MS_PER_MINUTE
        val tb60m = TB(
            timestamp = tbStart,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 3.0,
            duration = 60 * VirtualClock.MS_PER_MINUTE
        )
        val tb5mDeliveredOnly = tb60m.copy(duration = 5 * VirtualClock.MS_PER_MINUTE)

        val iobArray = IobLedgerBuilder.buildIobArray(
            nowMs = clock.nowMs,
            ledger = AppVisibleLedgerSnapshot(emptyList(), listOf(tb60m), emptyList()),
            profile = profile
        )
        val tick30m = clock.nowMs + 30 * VirtualClock.MS_PER_MINUTE
        val expected = tb5mDeliveredOnly.iobCalc(
            time = tick30m,
            profile = profile,
            lastAutosensResult = AutosensResult(1.0),
            exerciseMode = false,
            halfBasalExerciseTarget = 160,
            isTempTarget = false
        ).round().basaliob

        assertTrue(abs(iobArray[6].basaliob - expected) < 1e-9)
        assertTrue(iobArray[6].basaliob < 0.20)
        // Future zero temp starts at now + 1m, so at tick 0 (now) iobWithZeroTemp equals normal iob,
        // and at tick 1 (now + 5m) only 4 minutes of zero temp have elapsed.
        assertEquals(iobArray[0].basaliob, iobArray[0].iobWithZeroTemp!!.basaliob)
        assertTrue(iobArray[1].iobWithZeroTemp!!.basaliob < iobArray[1].basaliob)
    }

    @Test
    fun normalAndEmulatingExtendedBolusUseCorrectOverloadAndBucketsUnderAutosens() {
        val (clock, profile, _) = makePump()
        val ebStart = startMs - 30 * VirtualClock.MS_PER_MINUTE
        val autosens = AutosensResult(ratio = 1.2)

        val normalEb = EB(
            timestamp = ebStart,
            utcOffset = 0L,
            duration = 60 * VirtualClock.MS_PER_MINUTE,
            amount = 1.2,
            isEmulatingTempBasal = false
        )
        val normalIob = IobLedgerBuilder.buildIobArray(
            nowMs = clock.nowMs,
            ledger = AppVisibleLedgerSnapshot(emptyList(), emptyList(), listOf(normalEb)),
            profile = profile,
            autosensResult = autosens
        )[0]
        val expectedNormal = normalEb.copy(duration = 30 * VirtualClock.MS_PER_MINUTE, amount = 0.6)
            .iobCalc(clock.nowMs, profile).round()

        assertTrue(abs(normalIob.iob - expectedNormal.iob) < 1e-9)
        assertEquals(0.0, normalIob.basaliob)
        assertTrue(abs(normalIob.extendedBolusInsulin - 0.6) < 1e-6)

        val emulatingEb = normalEb.copy(isEmulatingTempBasal = true)
        val emulatingIob = IobLedgerBuilder.buildIobArray(
            nowMs = clock.nowMs,
            ledger = AppVisibleLedgerSnapshot(emptyList(), emptyList(), listOf(emulatingEb)),
            profile = profile,
            autosensResult = autosens
        )[0]
        val expectedEmulating = emulatingEb.copy(duration = 30 * VirtualClock.MS_PER_MINUTE, amount = 0.6)
            .iobCalc(clock.nowMs, profile, autosens, false, 160, false).round()

        assertTrue(abs(emulatingIob.basaliob - expectedEmulating.iob) < 1e-9)
        assertTrue(abs(emulatingIob.iob - expectedEmulating.iob) < 1e-9)
        assertEquals(0.0, emulatingIob.extendedBolusInsulin)
        assertTrue(emulatingIob.netbasalinsulin > 0.0)
        assertTrue(emulatingIob.hightempinsulin > 0.0)
        assertTrue(emulatingIob.netInsulin > 0.0)
        assertTrue(emulatingIob.iob < normalIob.iob)
    }

    @Test
    fun bolusSnoozeAndCurrentAppVisibleTempHandleEmulatingEbPercentAndZeroRemaining() {
        val (clock, profile, pump) = makePump()
        val normalBolus = BS(timestamp = startMs - 30 * 60_000L, utcOffset = 0L, amount = 2.0, type = BS.Type.NORMAL, iCfg = profile.iCfg)
        val smbBolus = BS(timestamp = startMs - 30 * 60_000L, utcOffset = 0L, amount = 2.0, type = BS.Type.SMB, iCfg = profile.iCfg)

        val iobNormal = IobLedgerBuilder.buildIobArray(clock.nowMs, AppVisibleLedgerSnapshot(listOf(normalBolus), emptyList(), emptyList()), profile)[0]
        val iobSmb = IobLedgerBuilder.buildIobArray(clock.nowMs, AppVisibleLedgerSnapshot(listOf(smbBolus), emptyList(), emptyList()), profile)[0]
        assertTrue(iobNormal.bolussnooze > 0.0)
        assertTrue(iobNormal.bolussnooze < iobNormal.iob)
        assertEquals(0.0, iobSmb.bolussnooze)

        // Emulating EB shows up in currentAppVisibleTemp with absolute rate = basal + eb.rate.
        pump.startExtendedBolus(clock.nowMs, units = 1.0, durationMinutes = 60, isEmulatingTempBasal = true)
        val ctEb = pump.currentAppVisibleTemp(clock.nowMs)
        assertEquals(60, ctEb.duration)
        assertTrue(abs(ctEb.rate - 2.0) < 1e-6)

        // Percent TBR is converted to absolute rate, and <30s remaining returns duration=0, rate=0.0.
        clock.advanceByMinutes(65)
        pump.addAppTempBasalRecord(
            TB(
                timestamp = clock.nowMs,
                utcOffset = 0L,
                type = TB.Type.NORMAL,
                isAbsolute = false,
                rate = 150.0,
                duration = 10 * VirtualClock.MS_PER_MINUTE
            )
        )
        assertTrue(abs(pump.currentAppVisibleTemp(clock.nowMs).rate - 1.5) < 1e-6)
        val almostDone = pump.currentAppVisibleTemp(clock.nowMs + 9 * 60_000L + 40_000L)
        assertEquals(0, almostDone.duration)
        assertEquals(0.0, almostDone.rate)
    }

    @Test
    fun suspendedPumpRejectsAllCommandsAndReconcilesPumpSuspendInterval() {
        val (clock, profile, pump) = makePump()

        // Start a high temp (3.0 U/h for 30m), then occlude after 5m.
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(3.0, 30).outcome)
        clock.advanceByMinutes(5)
        pump.raise(EmulatedAlarm.OCCLUSION)

        // While suspended, TBR start, TBR cancel, bolus, and bolusOnPump all fail cleanly.
        assertEquals(CommandOutcome.FAILURE, pump.requestTempBasal(1.5, 30).outcome)
        assertEquals(CommandOutcome.FAILURE, pump.cancelTempBasal().outcome)
        assertEquals(CommandOutcome.FAILURE, pump.requestBolus(0.5, currentAppIobUnits = 0.0).outcome)
        assertFalse(pump.bolusOnPump(0.5))

        // Advance 15m while occluded and reconcile: the 3.0 U/h temp is trimmed to 5m and a 15m PUMP_SUSPEND (0 U/h) is added.
        clock.advanceByMinutes(15)
        val rec = pump.reconcileHistory()
        assertTrue(rec >= 2)
        val validTbs = pump.appVisibleLedger().tempBasals.filter { it.isValid }
        assertEquals(2, validTbs.size)
        assertEquals(3.0, validTbs[0].rate)
        assertEquals(5 * VirtualClock.MS_PER_MINUTE, validTbs[0].duration)
        assertEquals(TB.Type.PUMP_SUSPEND, validTbs[1].type)
        assertEquals(0.0, validTbs[1].rate)
        assertEquals(15 * VirtualClock.MS_PER_MINUTE, validTbs[1].duration)

        // Net basal IOB after 5m @ +2 U/h (+0.167U) and 15m @ -1 U/h (-0.25U) is negative (no phantom positive basal IOB).
        val iob = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)[0]
        assertTrue(iob.basaliob < 0.0)
    }

    @Test
    fun deliveredLedgerBolusesMatchGroundTruthAndPreserveSameMinuteBolusOnSuspend() {
        val (clock, _, pump) = makePump()

        assertEquals(CommandOutcome.SUCCESS, pump.requestBolus(0.6, currentAppIobUnits = 0.0).outcome)
        assertTrue(pump.bolusOnPump(0.4))
        val d0 = pump.deliverOneMinute(clock.nowMs)
        assertTrue(abs(d0.bolusUnits - 1.0) < 1e-9)

        clock.advanceByMinutes(1)
        assertEquals(CommandOutcome.SUCCESS, pump.requestBolus(0.25, currentAppIobUnits = 1.0).outcome)
        pump.raise(EmulatedAlarm.OCCLUSION)
        val d1 = pump.deliverOneMinute(clock.nowMs)
        assertEquals(0.0, d1.basalRateUph)
        assertTrue(abs(d1.bolusUnits - 0.25) < 1e-9)

        val deliveredBolusSum = pump.deliveredLedger().sumOf { it.bolusUnits }
        assertTrue(abs(deliveredBolusSum - pump.totalGroundTruthBolusUnits()) < 1e-9)
        assertTrue(abs(deliveredBolusSum - 1.25) < 1e-9)
    }

    @Test
    fun reconcileHistoryHandlesPhantomProvisionalSameTimestampCancelExpiredAndRenewedTbrs() {
        val (clock, _, pump) = makePump()

        // (a) stopNextBolusAt(0.0) + loseAnswer -> reconcile invalidates phantom provisional bolus.
        pump.stopNextBolusAt(0.0)
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        assertEquals(CommandOutcome.LOST_ANSWER, pump.requestBolus(0.5, currentAppIobUnits = 0.0).outcome)
        assertEquals(0.5, pump.totalAppVisibleBolusUnits())
        assertEquals(1, pump.reconcileHistory())
        assertEquals(0.0, pump.totalAppVisibleBolusUnits())

        // (b) Same-timestamp TBR start + cancel with lost answer -> reconcile invalidates cancelled app TBR.
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(2.2, 30).outcome)
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_STOP)
        assertEquals(CommandOutcome.LOST_ANSWER, pump.cancelTempBasal().outcome)
        assertEquals(30, pump.currentAppVisibleTemp().duration) // app still thinks it runs before reconcile
        assertTrue(pump.reconcileHistory() >= 1)
        assertEquals(0, pump.currentAppVisibleTemp().duration)

        // (c) Expired/overwritten lost-answer TBR is reconciled from hardware history.
        clock.advanceByMinutes(5)
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_START)
        assertEquals(CommandOutcome.LOST_ANSWER, pump.requestTempBasal(2.5, 30).outcome)
        clock.advanceByMinutes(15)
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(0.5, 30).outcome)
        clock.advanceByMinutes(40)
        assertTrue(pump.reconcileHistory() >= 1)
        val appTbs = pump.appVisibleLedger().tempBasals.filter { it.isValid }
        assertEquals(2, appTbs.size)
        assertEquals(2.5, appTbs[0].rate)
        assertEquals(15 * VirtualClock.MS_PER_MINUTE, appTbs[0].duration)

        // (d) Same-rate duration renewal with lost answer is reconciled into appTempBasals.
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(1.8, 30).outcome)
        clock.advanceByMinutes(10)
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_START)
        assertEquals(CommandOutcome.LOST_ANSWER, pump.requestTempBasal(1.8, 30).outcome)
        assertEquals(20, pump.currentAppVisibleTemp().duration)
        assertTrue(pump.reconcileHistory() >= 1)
        assertEquals(30, pump.currentAppVisibleTemp().duration)
    }

    @Test
    fun forwardClockSkewBolusIsConsistentAcrossAll48IobTicks() {
        val (clock, profile, pump) = makePump()
        pump.shiftPumpClock(3 * VirtualClock.MS_PER_MINUTE)
        assertTrue(pump.bolusOnPump(1.0))
        pump.reconcileHistory()

        val iobArray = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        // Must be counted at tick 0 and never jump upward at tick 1.
        assertTrue(abs(iobArray[0].iob - 1.0) < 1e-6)
        assertEquals(clock.nowMs, iobArray[0].lastBolusTime)
        assertTrue(iobArray[1].iob <= iobArray[0].iob)

        // Far-future bolus beyond MAX_CLOCK_SKEW_MS is excluded uniformly across all 48 ticks.
        val farFuture = BS(
            timestamp = clock.nowMs + 30 * VirtualClock.MS_PER_MINUTE,
            utcOffset = 0L,
            amount = 5.0,
            type = BS.Type.NORMAL,
            iCfg = profile.iCfg
        )
        val futureIob = IobLedgerBuilder.buildIobArray(
            clock.nowMs,
            AppVisibleLedgerSnapshot(listOf(farFuture), emptyList(), emptyList()),
            profile
        )
        assertTrue(futureIob.all { it.iob == 0.0 })
    }

    @Test
    fun jointTbrAndSmbExposureAndSmbIntervalGateAreEnforced() {
        val (clock, _, pump) = makePump(maxBasal = 4.0, maxIob = 2.0, maxBolus = 2.0)

        // High TBR (3.0 U/h vs 1.0 scheduled for 30m) = +1.0 U planned deviation.
        // With currentAppIob = 0.5 U, joint remaining exposure is 2.0 - 0.5 - 1.0 = 0.5 U.
        val tbrDev = pump.computeTbrDeviationUnits(3.0, 30)
        assertTrue(abs(tbrDev - 1.0) < 1e-6)
        val exactJoint = pump.requestBolus(0.5, currentAppIobUnits = 0.5, plannedTbrDeviationUnits = tbrDev, smbIntervalMinutes = 3)
        assertEquals(CommandOutcome.SUCCESS, exactJoint.outcome)
        assertEquals(0.5, exactJoint.quantizedValue)

        // Back-to-back SMB within smbIntervalMinutes (3m) is blocked by SmbIntervalGate.
        clock.advanceByMinutes(1)
        val blockedByGate = pump.requestBolus(0.5, currentAppIobUnits = 0.5, smbIntervalMinutes = 3)
        assertEquals(CommandOutcome.REJECTED_CONSTRAINT, blockedByGate.outcome)

        // After 3m, gate opens; above-limit request is capped to remaining joint budget (0.3 U).
        clock.advanceByMinutes(2)
        val cappedJoint = pump.requestBolus(1.0, currentAppIobUnits = 0.7, plannedTbrDeviationUnits = 1.0, smbIntervalMinutes = 3)
        assertEquals(CommandOutcome.SUCCESS, cappedJoint.outcome)
        assertEquals(0.3, cappedJoint.quantizedValue)

        // Negative planned TBR deviation (-0.5 U) must NOT inflate SMB budget beyond maxIob - currentIob (0.2 U).
        clock.advanceByMinutes(5)
        val negTbrPlanned = pump.requestBolus(1.0, currentAppIobUnits = 1.8, plannedTbrDeviationUnits = -0.5, smbIntervalMinutes = 3)
        assertEquals(CommandOutcome.SUCCESS, negTbrPlanned.outcome)
        assertEquals(0.2, negTbrPlanned.quantizedValue)

        // Already-delivered negative basal-deviation IOB (-0.4 U) allows bolus up to maxBolus (2.0 U).
        clock.advanceByMinutes(5)
        val negDeliveredIob = pump.requestBolus(2.0, currentAppIobUnits = -0.4, plannedTbrDeviationUnits = 0.0, smbIntervalMinutes = 3)
        assertEquals(CommandOutcome.SUCCESS, negDeliveredIob.outcome)
        assertEquals(2.0, negDeliveredIob.quantizedValue)
    }

    @Test
    fun reservoirExhaustionCapsBolusAndBasalAndRaisesEmptyReservoir() {
        val (clock, _, pump) = makePump(reservoir = 0.30)

        val partialBolus = pump.requestBolus(0.50, currentAppIobUnits = 0.0)
        assertEquals(CommandOutcome.PARTIAL, partialBolus.outcome)
        assertEquals(0.30, partialBolus.acknowledgedValue)
        assertTrue(pump.state().suspended)
        assertEquals(0.0, pump.state().reservoir)
        assertTrue(pump.firedFaults().any { it.alarm == EmulatedAlarm.EMPTY_RESERVOIR })

        // Basal exhaustion case: refill to 0.01 U (< 1m of 1.0 U/h = 0.0167 U).
        pump.clearAlarms()
        pump.setReservoirUnits(0.01)
        val d = pump.deliverOneMinute(clock.nowMs)
        assertTrue(abs(d.basalRateUph - 0.6) < 1e-6)
        assertEquals(0.0, pump.state().reservoir)
        assertTrue(pump.state().suspended)
    }

    @Test
    fun strictFifoFaultQueuesUnsupportedCommandsAndOverlappingExtendedBolus() {
        val (clock, profile, pump) = makePump()

        assertFalse(pump.loseCommand(EmulatedCommand.STATUS))
        assertFalse(pump.loseCommand(EmulatedCommand.BOLUS_STOP))
        assertFalse(pump.loseAnswer(EmulatedCommand.BASAL_PROFILE))
        assertFalse(pump.loseAnswer(EmulatedCommand.EXTENDED_BOLUS_START))

        assertTrue(pump.loseCommand(EmulatedCommand.BOLUS_START))
        assertTrue(pump.loseCommand(EmulatedCommand.TEMP_BASAL_START))
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(1.5, 30).outcome)
        assertEquals(CommandOutcome.LOST_COMMAND, pump.requestBolus(0.5, currentAppIobUnits = 0.0).outcome)
        assertEquals(CommandOutcome.LOST_COMMAND, pump.requestTempBasal(1.6, 30).outcome)

        pump.startExtendedBolus(clock.nowMs, units = 1.2, durationMinutes = 60)
        clock.advanceByMinutes(30)
        pump.startExtendedBolus(clock.nowMs, units = 0.6, durationMinutes = 30)
        val ebs = pump.appVisibleLedger().extendedBoluses
        assertEquals(2, ebs.size)
        assertEquals(30 * VirtualClock.MS_PER_MINUTE, ebs[0].duration)
        assertTrue(abs(ebs[0].amount - 0.6) < 1e-6)
        assertEquals(30 * VirtualClock.MS_PER_MINUTE, ebs[1].duration)
        assertTrue(abs(ebs[1].amount - 0.6) < 1e-6)
        pump.startExtendedBolus(clock.nowMs, units = 0.01, durationMinutes = 30)
        assertEquals(2, pump.appVisibleLedger().extendedBoluses.size)

        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 3.0, type = BS.Type.NORMAL, isValid = false, iCfg = profile.iCfg))
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 2.0, type = BS.Type.PRIMING, isValid = true, iCfg = profile.iCfg))
        val iob = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)[0]
        assertTrue(iob.iob < 1.0)
    }
}
