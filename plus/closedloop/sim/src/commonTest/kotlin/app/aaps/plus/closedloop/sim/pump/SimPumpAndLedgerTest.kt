package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.objects.extensions.iobCalc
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

    private fun makePump(maxBasal: Double = 2.03, maxIob: Double = 5.0): Triple<VirtualClock, SimEffectiveProfile, SimPump> {
        val clock = VirtualClock(startMs, "UTC")
        val cfg = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, 1.0)),
            isfMgdl = 50.0,
            carbRatio = 10.0,
            targetMinMgdl = 100.0,
            targetMaxMgdl = 100.0,
            maxBasalUph = maxBasal,
            maxIobUnits = maxIob,
            basalStepUph = 0.05,
            bolusStepUnits = 0.05
        )
        val profile = SimEffectiveProfile(cfg, clock)
        return Triple(clock, profile, SimPump(clock, cfg, profile))
    }

    @Test
    fun quantizationEnforcesLimitsAfterRoundingAndGuardsNonFiniteInputs() {
        val (_, _, pump) = makePump(maxBasal = 2.03, maxIob = 1.03)

        val tbr = pump.requestTempBasal(2.04, 30)
        assertEquals(CommandOutcome.SUCCESS, tbr.outcome)
        assertEquals(2.0, tbr.quantizedValue)

        val bolus = pump.requestBolus(1.04, BS.Type.SMB, currentAppIobUnits = 0.0)
        assertEquals(CommandOutcome.SUCCESS, bolus.outcome)
        assertEquals(1.0, bolus.quantizedValue)

        assertEquals(0.0, pump.quantizeBasalRate(Double.NaN))
        assertEquals(0.0, pump.quantizeBasalRate(Double.POSITIVE_INFINITY))
        assertEquals(0.0, pump.quantizeBolusUnits(Double.NaN, 1.0))
        assertEquals(0.0, pump.quantizeBolusUnits(1.0, Double.NaN))
    }

    @Test
    fun futureTempBasalSegmentBeyondNowIsNotProjectedIntoNormalIobArray() {
        val (clock, profile, _) = makePump(maxBasal = 4.0, maxIob = 7.0)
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
        ).basaliob

        assertTrue(abs(iobArray[6].basaliob - expected) < 1e-9)
        // Must be strictly less than what 35m of 3.0 U/h would have projected.
        assertTrue(iobArray[6].basaliob < 0.20)
    }

    @Test
    fun normalAndEmulatingExtendedBolusUseCorrectOverloadAndBucketsUnderAutosens() {
        val (clock, profile, _) = makePump(maxBasal = 4.0, maxIob = 7.0)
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
            .iobCalc(clock.nowMs, profile)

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
            .iobCalc(clock.nowMs, profile, autosens, false, 160, false)

        assertTrue(abs(emulatingIob.basaliob - expectedEmulating.iob) < 1e-9)
        assertTrue(abs(emulatingIob.iob - expectedEmulating.iob) < 1e-9)
        assertEquals(0.0, emulatingIob.extendedBolusInsulin)
        assertTrue(emulatingIob.netbasalinsulin > 0.0)
        assertTrue(emulatingIob.hightempinsulin > 0.0)
        assertTrue(emulatingIob.netInsulin > 0.0)
        // Under autosens 1.2, 6-arg overload subtracts basalRate*(1.2-1) so emulating IOB < normal IOB.
        assertTrue(emulatingIob.iob < normalIob.iob)
    }

    @Test
    fun deliveredLedgerBolusesMatchGroundTruthAndSuspendedPumpRejectsBoluses() {
        val (clock, _, pump) = makePump(maxBasal = 4.0, maxIob = 7.0)

        assertEquals(CommandOutcome.SUCCESS, pump.requestBolus(0.6, BS.Type.SMB).outcome)
        assertTrue(pump.bolusOnPump(0.4))
        val d0 = pump.deliverOneMinute(clock.nowMs)
        assertTrue(abs(d0.bolusUnits - 1.0) < 1e-9)

        // Enact a bolus, then raise OCCLUSION in the same minute: already-enacted bolus must not be dropped.
        clock.advanceByMinutes(1)
        assertEquals(CommandOutcome.SUCCESS, pump.requestBolus(0.25, BS.Type.SMB).outcome)
        pump.raise(EmulatedAlarm.OCCLUSION)
        val d1 = pump.deliverOneMinute(clock.nowMs)
        assertEquals(0.0, d1.basalRateUph)
        assertTrue(abs(d1.bolusUnits - 0.25) < 1e-9)

        // While occluded/suspended, new boluses must fail cleanly with zero side effects.
        val reservoirBefore = pump.state().reservoir!!
        val appCountBefore = pump.appVisibleLedger().boluses.size
        val rejected = pump.requestBolus(0.5, BS.Type.SMB)
        assertEquals(CommandOutcome.FAILURE, rejected.outcome)
        assertFalse(rejected.enacted)
        assertFalse(pump.bolusOnPump(0.5))
        assertEquals(reservoirBefore, pump.state().reservoir!!)
        assertEquals(appCountBefore, pump.appVisibleLedger().boluses.size)

        val deliveredBolusSum = pump.deliveredLedger().sumOf { it.bolusUnits }
        assertTrue(abs(deliveredBolusSum - pump.totalGroundTruthBolusUnits()) < 1e-9)
        assertTrue(abs(deliveredBolusSum - 1.25) < 1e-9)
    }

    @Test
    fun reconcileHistoryInvalidatesPhantomProvisionalAndReconcilesExpiredAndRenewedTbrs() {
        val (clock, _, pump) = makePump(maxBasal = 4.0, maxIob = 7.0)

        // (a) stopNextBolusAt(0.0) + loseAnswer creates a phantom provisional bolus -> reconcile invalidates it.
        pump.stopNextBolusAt(0.0)
        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        val zeroPartialLost = pump.requestBolus(0.5, BS.Type.SMB)
        assertEquals(CommandOutcome.LOST_ANSWER, zeroPartialLost.outcome)
        assertEquals(0.5, pump.totalAppVisibleBolusUnits())
        assertEquals(0.0, pump.totalGroundTruthBolusUnits())

        val rec1 = pump.reconcileHistory()
        assertEquals(1, rec1)
        assertEquals(0.0, pump.totalAppVisibleBolusUnits())

        // (b) Expired/overwritten lost-answer TBR is still reconciled from hardware history.
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_START)
        val lostTbr = pump.requestTempBasal(2.5, 30)
        assertEquals(CommandOutcome.LOST_ANSWER, lostTbr.outcome)
        assertTrue(pump.appVisibleLedger().tempBasals.isEmpty())

        clock.advanceByMinutes(15)
        // Overwrite with a new TBR whose answer succeeds, then advance past expiry and reconcile.
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(0.5, 30).outcome)
        clock.advanceByMinutes(40)
        val rec2 = pump.reconcileHistory()
        assertTrue(rec2 >= 1)
        val appTbs = pump.appVisibleLedger().tempBasals.filter { it.isValid }
        assertEquals(2, appTbs.size)
        assertEquals(2.5, appTbs[0].rate)
        assertEquals(15 * VirtualClock.MS_PER_MINUTE, appTbs[0].duration)
        assertEquals(0.5, appTbs[1].rate)
        assertEquals(30 * VirtualClock.MS_PER_MINUTE, appTbs[1].duration)

        // (c) Same-rate duration renewal with lost answer is reconciled into appTempBasals.
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(1.8, 30).outcome)
        clock.advanceByMinutes(10)
        pump.loseAnswer(EmulatedCommand.TEMP_BASAL_START)
        assertEquals(CommandOutcome.LOST_ANSWER, pump.requestTempBasal(1.8, 30).outcome)
        // Before reconcile, app thinks only 20m remain; pump has 30m remaining.
        assertEquals(20, pump.currentAppVisibleTemp().duration)
        val rec3 = pump.reconcileHistory()
        assertTrue(rec3 >= 1)
        assertEquals(30, pump.currentAppVisibleTemp().duration)
    }

    @Test
    fun strictFifoFaultQueuesUnsupportedCommandsAndOverlappingExtendedBolus() {
        val (clock, profile, pump) = makePump(maxBasal = 4.0, maxIob = 7.0)

        // Unsupported commands return false per PumpEmulatorControl contract.
        assertFalse(pump.loseCommand(EmulatedCommand.STATUS))
        assertFalse(pump.loseCommand(EmulatedCommand.BOLUS_STOP))
        assertFalse(pump.loseAnswer(EmulatedCommand.BASAL_PROFILE))
        assertFalse(pump.loseAnswer(EmulatedCommand.EXTENDED_BOLUS_START))

        // Strict FIFO: queuing BOLUS_START then TEMP_BASAL_START means TEMP_BASAL_START does NOT jump ahead.
        assertTrue(pump.loseCommand(EmulatedCommand.BOLUS_START))
        assertTrue(pump.loseCommand(EmulatedCommand.TEMP_BASAL_START))
        assertEquals(CommandOutcome.SUCCESS, pump.requestTempBasal(1.5, 30).outcome)
        assertEquals(CommandOutcome.LOST_COMMAND, pump.requestBolus(0.5, BS.Type.SMB).outcome)
        assertEquals(CommandOutcome.LOST_COMMAND, pump.requestTempBasal(1.6, 30).outcome)

        // Overlapping startExtendedBolus trims the earlier EB proportionally.
        pump.startExtendedBolus(clock.nowMs, units = 1.2, durationMinutes = 60)
        clock.advanceByMinutes(30)
        pump.startExtendedBolus(clock.nowMs, units = 0.6, durationMinutes = 30)
        val ebs = pump.appVisibleLedger().extendedBoluses
        assertEquals(2, ebs.size)
        assertEquals(30 * VirtualClock.MS_PER_MINUTE, ebs[0].duration)
        assertTrue(abs(ebs[0].amount - 0.6) < 1e-6)
        assertEquals(30 * VirtualClock.MS_PER_MINUTE, ebs[1].duration)
        assertTrue(abs(ebs[1].amount - 0.6) < 1e-6)
        // Below-step EB amount is ignored cleanly.
        pump.startExtendedBolus(clock.nowMs, units = 0.01, durationMinutes = 30)
        assertEquals(2, pump.appVisibleLedger().extendedBoluses.size)

        // Invalid and priming boluses remain excluded from IOB.
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 3.0, type = BS.Type.NORMAL, isValid = false, iCfg = profile.iCfg))
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 2.0, type = BS.Type.PRIMING, isValid = true, iCfg = profile.iCfg))
        val iob = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)[0]
        assertTrue(iob.iob < 1.0)
    }
}
