package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimPumpAndLedgerTest {

    private fun makePump(maxBasal: Double = 2.03, maxIob: Double = 5.0): Pair<VirtualClock, SimPump> {
        val startMs = VirtualClock.parseIsoUtcMs("2024-06-01T10:00:00Z")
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
        return clock to SimPump(clock, cfg, profile)
    }

    @Test
    fun quantizationEnforcesLimitsAfterRounding() {
        val (_, pump) = makePump(maxBasal = 2.03, maxIob = 1.03)

        // 2.04 would round up to 2.05, exceeding maxBasal 2.03; harness must floor to 2.00.
        val tbr = pump.requestTempBasal(2.04, 30)
        assertEquals(CommandOutcome.SUCCESS, tbr.outcome)
        assertEquals(2.0, tbr.quantizedValue)

        // 1.04 with remaining exposure 1.03 must floor to 1.00.
        val bolus = pump.requestBolus(1.04, BS.Type.SMB, currentAppIobUnits = 0.0)
        assertEquals(CommandOutcome.SUCCESS, bolus.outcome)
        assertEquals(1.0, bolus.quantizedValue)
    }

    @Test
    fun provisionalReconciliationCountsOnceAndExcludesInvalidAndPriming() {
        val (clock, pump) = makePump()
        val profile = SimEffectiveProfile(
            ProfileConfig(
                basalSchedule = listOf(ScheduleEntry(0, 1.0)),
                isfMgdl = 50.0,
                carbRatio = 10.0,
                targetMinMgdl = 100.0,
                targetMaxMgdl = 100.0
            ),
            clock
        )

        pump.loseAnswer(EmulatedCommand.BOLUS_START)
        val res = pump.requestBolus(0.5, BS.Type.SMB)
        assertEquals(CommandOutcome.LOST_ANSWER, res.outcome)
        assertEquals(0.5, pump.totalGroundTruthBolusUnits())
        assertEquals(0.5, pump.totalAppVisibleBolusUnits())

        // Reconciling confirms the provisional record in place without duplicating it.
        pump.reconcileHistory()
        assertEquals(0.5, pump.totalAppVisibleBolusUnits())
        assertEquals(1, pump.appVisibleLedger().boluses.size)

        // Add invalid and priming boluses — neither may contribute to IOB.
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 3.0, type = BS.Type.NORMAL, isValid = false, iCfg = profile.iCfg))
        pump.addAppBolusRecord(BS(timestamp = clock.nowMs, utcOffset = 0L, amount = 2.0, type = BS.Type.PRIMING, isValid = true, iCfg = profile.iCfg))

        // Add emulated TBR and extended bolus, advance 30 minutes, check 48-tick IOB array.
        pump.addEmulatedTempBasal(clock.nowMs, rateUph = 0.0, durationMinutes = 30, type = TB.Type.EMULATED_PUMP_SUSPEND)
        pump.startExtendedBolus(clock.nowMs, units = 1.0, durationMinutes = 60)

        clock.advanceByMinutes(30)
        val iobArray = IobLedgerBuilder.buildIobArray(clock.nowMs, pump.appVisibleLedger(), profile)
        assertEquals(48, iobArray.size)
        assertTrue(iobArray[0].iobWithZeroTemp != null)
        // Basal IOB from 30m of 0 U/h vs 1.0 U/h scheduled basal must be negative.
        assertTrue(iobArray[0].basaliob < 0.0)
        // Extended bolus delivered ~0.5U over 30m, so extendedBolusInsulin > 0.
        assertTrue(iobArray[0].extendedBolusInsulin > 0.45)
        // Total IOB must stay far below 5.5U (invalid 3U + priming 2U excluded).
        assertTrue(iobArray[0].iob < 1.0)
    }
}
