package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TB
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.SmbIntervalGate
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.interfaces.pump.emulator.EmulatedExtendedBolus
import app.aaps.core.interfaces.pump.emulator.EmulatedPumpState
import app.aaps.core.interfaces.pump.emulator.EmulatedTempBasal
import app.aaps.core.interfaces.pump.emulator.EmulatorSpeed
import app.aaps.core.interfaces.pump.emulator.PumpEmulatorControl
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.extensions.toTemporaryBasal
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultKind
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

@Serializable
enum class CommandOutcome {
    SUCCESS,
    NOOP_SUCCESS,
    FAILURE,
    LOST_COMMAND,
    LOST_ANSWER,
    PARTIAL,
    LINK_BROKEN,
    OUT_OF_RANGE,
    SKIPPED,
    QUEUE_REJECTED,
    REJECTED_NON_FINITE,
    REJECTED_INVALID,
    REJECTED_CONSTRAINT
}

@Serializable
data class FiredFault(
    val timeMs: Long,
    val fault: DeliveryFaultKind,
    val command: EmulatedCommand? = null,
    val alarm: EmulatedAlarm? = null,
    val detail: String = ""
)

@Serializable
data class RequestedCommandRecord(
    val timeMs: Long,
    val command: EmulatedCommand,
    val rawValue: Double,
    val quantizedValue: Double,
    val durationMinutes: Int? = null,
    val outcome: CommandOutcome,
    val enacted: Boolean,
    val detail: String = ""
)

@Serializable
data class DeliveredRecord(
    val timeMs: Long,
    val basalRateUph: Double,
    val bolusUnits: Double,
    val source: String
)

data class CommandExecutionResult(
    val outcome: CommandOutcome,
    val enacted: Boolean,
    val requestedValue: Double,
    val quantizedValue: Double,
    val acknowledgedValue: Double?,
    val detail: String = ""
)

data class SimPumpRestartSnapshot(
    val appBoluses: List<BS>,
    val appTempBasals: List<TB>,
    val appExtendedBoluses: List<EB>,
    val nextTempId: Long,
    val prunedAppBolusUnits: Double = 0.0,
    val prunedPumpBolusIds: Set<Long> = emptySet(),
    val prunedPumpTbIds: Set<Long> = emptySet()
)

class SimPump(
    private val clock: VirtualClock,
    private val profileConfig: ProfileConfig,
    private val effectiveProfile: EffectiveProfile,
    private val pumpSerial: String = "SIM-001",
    initialReservoirUnits: Double = 200.0,
    private val autoRefillReservoir: Boolean = false,
    private val autoRefillThresholdUnits: Double = 30.0,
    private val autoRefillTargetUnits: Double = 300.0
) : PumpEmulatorControl {

    override var speed: EmulatorSpeed = EmulatorSpeed.FAST

    private val iCfg: ICfg = effectiveProfile.iCfg

    private val requestedRecords = mutableListOf<RequestedCommandRecord>()
    private val deliveredRecords = mutableListOf<DeliveredRecord>()
    private val firedFaultRecords = mutableListOf<FiredFault>()

    // App-visible ledger (only source read by IobLedgerBuilder and the controller).
    private val appBoluses = mutableListOf<BS>()
    private val appTempBasals = mutableListOf<TB>()
    private val appExtendedBoluses = mutableListOf<EB>()

    private data class PumpHistoryBolus(
        val pumpId: Long,
        val pumpTimestampMs: Long,
        val amountUnits: Double,
        val type: BS.Type,
        val linkedTempId: Long? = null
    )

    private data class PumpHistoryTempBasal(
        val pumpId: Long,
        val physicalStartMs: Long,
        var physicalEndMs: Long,
        val clockOffsetMs: Long,
        val rateUph: Double,
        val type: TB.Type = TB.Type.NORMAL
    )

    private data class PumpActiveExtendedBolus(
        val startMs: Long,
        val endMs: Long,
        val totalUnits: Double,
        val rateUph: Double
    )

    private val pumpBolusHistory = mutableListOf<PumpHistoryBolus>()
    private val pumpTempBasalHistory = mutableListOf<PumpHistoryTempBasal>()
    private var pumpActiveTemp: PumpHistoryTempBasal? = null
    private var activeSuspendEntry: PumpHistoryTempBasal? = null
    private var pumpActiveExtended: PumpActiveExtendedBolus? = null
    private var pendingPlantBolusUnits: Double = 0.0
    private var pumpSuspended: Boolean = false
    private var pumpReservoirUnits: Double = initialReservoirUnits.coerceAtLeast(0.0)
    private var pumpBatteryPct: Int = 100
    private var pumpCommandCount: Int = 0
    private var pumpClockOffsetMs: Long = 0L
    private val activeAlarms = mutableSetOf<EmulatedAlarm>()

    private var linkBrokenOnce: Boolean = false
    private var outOfRange: Boolean = false
    private val loseCommandQueue = ArrayDeque<EmulatedCommand>()
    private val loseAnswerQueue = ArrayDeque<EmulatedCommand>()
    private val stopNextBolusAtQueue = ArrayDeque<Double>()
    private val queueRejectQueue = ArrayDeque<EmulatedCommand>()
    private val skipCommandQueue = ArrayDeque<EmulatedCommand>()
    private val failCommandQueue = ArrayDeque<EmulatedCommand>()
    private var noopTbrSuccessCount: Int = 0

    private var nextTempId: Long = 1_000L
    private var nextPumpId: Long = 1L
    private var prunedAppBolusUnits: Double = 0.0
    private val prunedPumpBolusIds = mutableSetOf<Long>()
    private val prunedPumpTbIds = mutableSetOf<Long>()

    fun requestedLedger(): List<RequestedCommandRecord> = requestedRecords.toList()
    fun deliveredLedger(): List<DeliveredRecord> = deliveredRecords.toList()
    fun firedFaults(): List<FiredFault> = firedFaultRecords.toList()

    fun setReservoirUnits(units: Double) {
        require(units.isFinite() && units >= 0.0) { "reservoir units must be finite non-negative: $units" }
        pumpReservoirUnits = units
    }

    /**
     * Prunes confirmed, completed app-visible records strictly older than [cutoffMs] so multi-week
     * runs stay O(N) while preserving:
     * - all unconfirmed provisional boluses (`ids.pumpId == null`) so pending reconciliation works,
     * - the newest valid bolus (for `SmbIntervalGate` / `lastBolusTime`),
     * - cumulative bolus totals and pruned pump IDs so [reconcileHistory] never resurrects or
     *   double-counts pruned records.
     */
    fun pruneAppLedgerOlderThan(cutoffMs: Long) {
        val newestValidBolus = appBoluses
            .filter { it.isValid && it.type != BS.Type.PRIMING && it.amount > 0.0 }
            .maxByOrNull { it.timestamp }
        val bolusIter = appBoluses.iterator()
        while (bolusIter.hasNext()) {
            val bs = bolusIter.next()
            val pumpId = bs.ids.pumpId
            if (bs !== newestValidBolus && pumpId != null && bs.timestamp < cutoffMs) {
                if (bs.isValid && bs.type != BS.Type.PRIMING) {
                    prunedAppBolusUnits += bs.amount
                }
                if (bs.ids.pumpSerial == pumpSerial) {
                    prunedPumpBolusIds += pumpId
                }
                bolusIter.remove()
            }
        }
        val tbIter = appTempBasals.iterator()
        while (tbIter.hasNext()) {
            val tb = tbIter.next()
            if (tb.end < cutoffMs) {
                val pumpId = tb.ids.pumpId
                if (pumpId != null && tb.ids.pumpSerial == pumpSerial) {
                    prunedPumpTbIds += pumpId
                }
                tbIter.remove()
            }
        }
        appExtendedBoluses.removeAll { it.end < cutoffMs }
    }

    fun appVisibleLedger(): AppVisibleLedgerSnapshot = AppVisibleLedgerSnapshot(
        boluses = appBoluses.map { it.copy() },
        tempBasals = appTempBasals.map { it.copy() },
        extendedBoluses = appExtendedBoluses.map { it.copy() }
    )

    fun totalGroundTruthBolusUnits(): Double = pumpBolusHistory.sumOf { it.amountUnits }

    fun totalAppVisibleBolusUnits(): Double =
        prunedAppBolusUnits + appBoluses
            .filter { it.isValid && it.type != BS.Type.PRIMING }
            .sumOf { it.amount }

    override fun breakLink(): Boolean {
        linkBrokenOnce = true
        return true
    }

    override fun setOutOfRange(outOfRange: Boolean): Boolean {
        this.outOfRange = outOfRange
        return true
    }

    override fun loseCommand(command: EmulatedCommand): Boolean {
        if (command !in SUPPORTED_COMMANDS) return false
        loseCommandQueue.addLast(command)
        return true
    }

    override fun loseAnswer(command: EmulatedCommand): Boolean {
        if (command !in SUPPORTED_COMMANDS) return false
        loseAnswerQueue.addLast(command)
        return true
    }

    override fun raise(alarm: EmulatedAlarm): Boolean {
        activeAlarms += alarm
        if (alarm == EmulatedAlarm.OCCLUSION || alarm == EmulatedAlarm.EMPTY_RESERVOIR) {
            enterSuspendedState(clock.nowMs)
        }
        firedFaultRecords += FiredFault(
            timeMs = clock.nowMs,
            fault = DeliveryFaultKind.RAISE_ALARM,
            alarm = alarm,
            detail = "Alarm raised: $alarm (suspended=$pumpSuspended)"
        )
        return true
    }

    fun clearAlarms() {
        activeAlarms.clear()
        exitSuspendedState(clock.nowMs)
    }

    override fun stopNextBolusAt(units: Double): Boolean {
        require(units.isFinite() && units >= 0.0) { "stopNextBolusAt requires finite non-negative units: $units" }
        stopNextBolusAtQueue.addLast(units)
        return true
    }

    override fun shiftPumpClock(offsetMs: Long): Boolean {
        pumpClockOffsetMs += offsetMs
        firedFaultRecords += FiredFault(
            timeMs = clock.nowMs,
            fault = DeliveryFaultKind.SHIFT_PUMP_CLOCK,
            detail = "Pump clock offset now ${pumpClockOffsetMs}ms"
        )
        return true
    }

    override fun bolusOnPump(units: Double): Boolean {
        if (pumpSuspended || !units.isFinite() || units <= 0.0) return false
        val requestedQuantized = quantizeDown(units, profileConfig.bolusStepUnits)
        if (requestedQuantized <= 0.0) return false
        val reservoirAvail = quantizeDown(pumpReservoirUnits, profileConfig.bolusStepUnits)
        val delivered = roundTo4(min(requestedQuantized, reservoirAvail))
        if (delivered <= 0.0) {
            raise(EmulatedAlarm.EMPTY_RESERVOIR)
            return false
        }
        val pumpId = nextPumpId++
        pumpBolusHistory += PumpHistoryBolus(
            pumpId = pumpId,
            pumpTimestampMs = clock.nowMs + pumpClockOffsetMs,
            amountUnits = delivered,
            type = BS.Type.NORMAL,
            linkedTempId = null
        )
        pendingPlantBolusUnits += delivered
        pumpReservoirUnits = max(0.0, pumpReservoirUnits - delivered)
        if (pumpReservoirUnits <= 1e-9 || delivered + 1e-9 < requestedQuantized) {
            pumpReservoirUnits = max(0.0, pumpReservoirUnits)
            raise(EmulatedAlarm.EMPTY_RESERVOIR)
        }
        firedFaultRecords += FiredFault(
            timeMs = clock.nowMs,
            fault = DeliveryFaultKind.BOLUS_ON_PUMP,
            detail = "External bolus ${delivered}U delivered on pump (pumpId=$pumpId)"
        )
        return true
    }

    override fun suspendOnPump(suspended: Boolean): Boolean {
        if (suspended) enterSuspendedState(clock.nowMs) else exitSuspendedState(clock.nowMs)
        return true
    }

    fun queueRejectNext(command: EmulatedCommand) {
        queueRejectQueue.addLast(command)
    }

    fun skipNext(command: EmulatedCommand) {
        skipCommandQueue.addLast(command)
    }

    fun failNext(command: EmulatedCommand) {
        failCommandQueue.addLast(command)
    }

    fun noopNextTbrSuccess(count: Int = 1) {
        noopTbrSuccessCount += count.coerceAtLeast(0)
    }

    fun maxSafeBasalUph(nowMs: Long = clock.nowMs): Double {
        val scheduled = effectiveProfile.getBasal(nowMs)
        val rawCap = min(
            profileConfig.maxBasalUph,
            min(
                profileConfig.maxDailySafetyMultiplier * profileConfig.resolvedMaxDailyBasalUph(),
                profileConfig.currentBasalSafetyMultiplier * scheduled
            )
        )
        val lgsCap = if (profileConfig.maxIobUnits <= 0.0) scheduled else rawCap
        return max(0.0, min(rawCap, lgsCap))
    }

    fun computeTbrDeviationUnits(rateUph: Double, durationMinutes: Int, nowMs: Long = clock.nowMs): Double {
        if (!rateUph.isFinite() || durationMinutes <= 0) return 0.0
        val scheduled = effectiveProfile.getBasal(nowMs)
        return (rateUph - scheduled) * durationMinutes / 60.0
    }

    fun maxBasalRateForExposure(currentAppIobUnits: Double, durationMinutes: Int, nowMs: Long = clock.nowMs): Double {
        val rateCap = maxSafeBasalUph(nowMs)
        if (!currentAppIobUnits.isFinite() || durationMinutes <= 0) return 0.0
        val scheduled = effectiveProfile.getBasal(nowMs)
        if (profileConfig.maxIobUnits <= 0.0) return min(rateCap, scheduled)
        val remainingUnits = max(0.0, profileConfig.maxIobUnits - currentAppIobUnits)
        val exposureRateCap = scheduled + remainingUnits * 60.0 / durationMinutes.toDouble()
        return max(0.0, min(rateCap, exposureRateCap))
    }

    fun quantizeBasalRate(rateUph: Double, nowMs: Long = clock.nowMs, maxAllowedRateUph: Double = maxSafeBasalUph(nowMs)): Double {
        if (!rateUph.isFinite() || rateUph <= 0.0 || !maxAllowedRateUph.isFinite()) return 0.0
        val cap = min(maxSafeBasalUph(nowMs), maxAllowedRateUph)
        if (cap <= 0.0) return 0.0
        val clamped = rateUph.coerceIn(0.0, cap)
        val step = profileConfig.basalStepUph
        if (step <= 0.0) return roundTo4(clamped).coerceAtMost(cap)
        var rounded = roundTo4(round(clamped / step) * step)
        if (rounded > cap + 1e-9) {
            rounded = roundTo4(quantizeDown(cap, step))
        }
        if (rounded > cap + 1e-9) {
            rounded = roundTo4(max(0.0, rounded - step))
        }
        return max(0.0, rounded)
    }

    fun quantizeBolusUnits(units: Double, maxExposureRemainingUnits: Double): Double {
        if (!units.isFinite() || !maxExposureRemainingUnits.isFinite()) return 0.0
        val cap = min(profileConfig.maxBolusUnits, max(0.0, maxExposureRemainingUnits))
        if (profileConfig.maxIobUnits <= 0.0 || cap <= 0.0 || units <= 0.0) return 0.0
        val clamped = units.coerceIn(0.0, cap)
        val step = profileConfig.bolusStepUnits
        if (step <= 0.0) return roundTo4(clamped).coerceAtMost(cap)
        var rounded = roundTo4(quantizeDown(clamped, step))
        if (rounded > cap + 1e-9) {
            rounded = roundTo4(max(0.0, rounded - step))
        }
        return max(0.0, rounded)
    }

    fun requestTempBasal(
        rateUph: Double,
        durationMinutes: Int,
        currentAppIobUnits: Double? = null,
        commandDeadlineMs: Long? = null
    ): CommandExecutionResult {
        val nowMs = clock.nowMs
        if (!rateUph.isFinite() || (currentAppIobUnits != null && !currentAppIobUnits.isFinite())) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, 0.0, durationMinutes, CommandOutcome.REJECTED_NON_FINITE, false, null, "Rejected non-finite TBR rate=$rateUph")
        }
        if (rateUph < 0.0 || durationMinutes < 0) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, 0.0, durationMinutes, CommandOutcome.REJECTED_INVALID, false, null, "Rejected negative TBR rate=$rateUph duration=$durationMinutes")
        }
        if (durationMinutes == 0) {
            if (rateUph > 0.0) {
                return recordRequest(EmulatedCommand.TEMP_BASAL_STOP, rateUph, 0.0, 0, CommandOutcome.REJECTED_INVALID, false, null, "Rejected nonzero rate=$rateUph with zero duration")
            }
            return cancelTempBasal(commandDeadlineMs)
        }
        if (commandDeadlineMs != null && nowMs > commandDeadlineMs) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, 0.0, durationMinutes, CommandOutcome.QUEUE_REJECTED, false, null, "Command deadline expired")
        }

        val effectiveCap = if (currentAppIobUnits != null) {
            maxBasalRateForExposure(currentAppIobUnits, durationMinutes, nowMs)
        } else {
            maxSafeBasalUph(nowMs)
        }
        val quantized = quantizeBasalRate(rateUph, nowMs, effectiveCap)
        check(quantized <= effectiveCap + 1e-9) { "Post-quantization basal $quantized exceeded cap $effectiveCap" }

        checkPreTransportFaults(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes)?.let { return it }

        if (pumpSuspended) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes, CommandOutcome.FAILURE, false, null, "Pump suspended or occluded")
        }

        if (noopTbrSuccessCount > 0) {
            noopTbrSuccessCount -= 1
            fireFault(DeliveryFaultKind.NOOP_TBR_SUCCESS, EmulatedCommand.TEMP_BASAL_START, "Callback reported success without enacting new TBR")
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes, CommandOutcome.NOOP_SUCCESS, false, null, "No-op TBR callback success; existing pump state unchanged")
        }

        if (consumeFromQueue(loseCommandQueue, EmulatedCommand.TEMP_BASAL_START)) {
            fireFault(DeliveryFaultKind.LOSE_COMMAND, EmulatedCommand.TEMP_BASAL_START, "TBR command lost before reaching pump")
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes, CommandOutcome.LOST_COMMAND, false, null, "Command lost in transit")
        }

        pumpCommandCount += 1
        val durationMs = durationMinutes * VirtualClock.MS_PER_MINUTE
        val pumpEntry = recordPumpTempBasal(nowMs, quantized, durationMs, TB.Type.NORMAL)

        if (consumeFromQueue(loseAnswerQueue, EmulatedCommand.TEMP_BASAL_START)) {
            fireFault(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.TEMP_BASAL_START, "Pump enacted TBR ${quantized}U/h for ${durationMinutes}m, answer lost")
            return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes, CommandOutcome.LOST_ANSWER, true, null, "Pump enacted TBR but callback answer lost")
        }

        upsertAppTempBasal(nowMs, quantized, durationMs, TB.Type.NORMAL, pumpEntry.pumpId)
        return recordRequest(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes, CommandOutcome.SUCCESS, true, quantized)
    }

    fun cancelTempBasal(commandDeadlineMs: Long? = null): CommandExecutionResult {
        val nowMs = clock.nowMs
        if (commandDeadlineMs != null && nowMs > commandDeadlineMs) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_STOP, 0.0, 0.0, 0, CommandOutcome.QUEUE_REJECTED, false, null, "Cancel deadline expired")
        }

        checkPreTransportFaults(EmulatedCommand.TEMP_BASAL_STOP, 0.0, 0.0, 0)?.let { return it }

        if (pumpSuspended) {
            return recordRequest(EmulatedCommand.TEMP_BASAL_STOP, 0.0, 0.0, 0, CommandOutcome.FAILURE, false, null, "Pump suspended or occluded")
        }

        if (consumeFromQueue(loseCommandQueue, EmulatedCommand.TEMP_BASAL_STOP)) {
            fireFault(DeliveryFaultKind.LOSE_COMMAND, EmulatedCommand.TEMP_BASAL_STOP, "Cancel TBR command lost")
            return recordRequest(EmulatedCommand.TEMP_BASAL_STOP, 0.0, 0.0, 0, CommandOutcome.LOST_COMMAND, false, null)
        }

        val hadRunning = endActivePumpTempBasal(nowMs)
        pumpCommandCount += 1

        if (consumeFromQueue(loseAnswerQueue, EmulatedCommand.TEMP_BASAL_STOP)) {
            fireFault(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.TEMP_BASAL_STOP, "Cancel TBR enacted on pump, answer lost")
            return recordRequest(EmulatedCommand.TEMP_BASAL_STOP, 0.0, 0.0, 0, CommandOutcome.LOST_ANSWER, hadRunning, null)
        }

        endActiveAppTempBasal(nowMs)
        return recordRequest(
            command = EmulatedCommand.TEMP_BASAL_STOP,
            rawValue = 0.0,
            quantizedValue = 0.0,
            durationMinutes = 0,
            outcome = if (hadRunning) CommandOutcome.SUCCESS else CommandOutcome.NOOP_SUCCESS,
            enacted = hadRunning,
            acknowledgedValue = 0.0
        )
    }

    fun requestBolus(
        units: Double,
        currentAppIobUnits: Double,
        type: BS.Type = BS.Type.SMB,
        plannedTbrDeviationUnits: Double = 0.0,
        smbIntervalMinutes: Int = 0,
        commandDeadlineMs: Long? = null,
        enforceMaxIob: Boolean = true
    ): CommandExecutionResult {
        val nowMs = clock.nowMs
        if (!units.isFinite() || !currentAppIobUnits.isFinite() || !plannedTbrDeviationUnits.isFinite()) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, 0.0, null, CommandOutcome.REJECTED_NON_FINITE, false, null, "Rejected non-finite bolus=$units iob=$currentAppIobUnits")
        }
        if (units < 0.0) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, 0.0, null, CommandOutcome.REJECTED_INVALID, false, null, "Rejected negative bolus=$units")
        }
        if (type == BS.Type.SMB && smbIntervalMinutes > 0) {
            val lastBolus = lastValidBolusTimeMs(nowMs)
            if (lastBolus > 0L && SmbIntervalGate.tooSoon(lastBolus, smbIntervalMinutes, nowMs)) {
                return recordRequest(EmulatedCommand.BOLUS_START, units, 0.0, null, CommandOutcome.REJECTED_CONSTRAINT, false, 0.0, "Blocked by SmbIntervalGate (lastBolus=$lastBolus, interval=${smbIntervalMinutes}m)")
            }
        }

        // Positive planned TBR deviation consumes exposure budget; negative planned TBR cannot inflate SMB room.
        val positiveTbrExposure = max(0.0, plannedTbrDeviationUnits)
        val quantized = if (enforceMaxIob) {
            val remainingExposure = max(0.0, profileConfig.maxIobUnits - currentAppIobUnits - positiveTbrExposure)
            quantizeBolusUnits(units, remainingExposure)
        } else {
            // Manual Bolus Wizard meal boluses are capped by maxBolusUnits, not APS maxIobUnits.
            val clamped = units.coerceIn(0.0, profileConfig.maxBolusUnits)
            val step = profileConfig.bolusStepUnits
            if (clamped <= 0.0) 0.0 else if (step <= 0.0) roundTo4(clamped) else roundTo4(quantizeDown(clamped, step))
        }
        if (quantized <= 0.0) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, 0.0, null, CommandOutcome.REJECTED_CONSTRAINT, false, 0.0, "Bolus capped to 0 (maxIob=${profileConfig.maxIobUnits}, iob=$currentAppIobUnits, tbrDev=$positiveTbrExposure)")
        }
        check(quantized <= profileConfig.maxBolusUnits + 1e-9) { "Bolus $quantized exceeded maxBolus" }
        if (enforceMaxIob) {
            check(currentAppIobUnits + positiveTbrExposure + quantized <= profileConfig.maxIobUnits + 1e-9) { "Joint TBR+SMB exposure exceeded maxIob" }
        }

        if (commandDeadlineMs != null && nowMs > commandDeadlineMs) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.QUEUE_REJECTED, false, null, "Bolus command deadline expired")
        }

        checkPreTransportFaults(EmulatedCommand.BOLUS_START, units, quantized, null)?.let { return it }

        if (pumpSuspended) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.FAILURE, false, null, "Pump suspended or occluded")
        }

        if (consumeFromQueue(loseCommandQueue, EmulatedCommand.BOLUS_START)) {
            fireFault(DeliveryFaultKind.LOSE_COMMAND, EmulatedCommand.BOLUS_START, "Bolus command ${quantized}U lost before reaching pump")
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.LOST_COMMAND, false, null, "Bolus command lost in transit")
        }

        // Mirrors PumpSync provisional-before-delivery: record with tempId before pump confirms.
        val tempId = addProvisionalBolus(nowMs, quantized, type)

        pumpCommandCount += 1
        if (autoRefillReservoir && pumpReservoirUnits < max(autoRefillThresholdUnits, quantized)) {
            pumpReservoirUnits = max(pumpReservoirUnits, autoRefillTargetUnits)
        }
        val partialLimit = if (stopNextBolusAtQueue.isNotEmpty()) stopNextBolusAtQueue.removeFirst() else null
        val reservoirLimit = quantizeDown(pumpReservoirUnits, profileConfig.bolusStepUnits)
        val faultCapped = if (partialLimit != null) {
            roundTo4(min(quantized, quantizeDown(partialLimit, profileConfig.bolusStepUnits)))
        } else {
            quantized
        }
        val actualDelivered = roundTo4(min(faultCapped, reservoirLimit))
        val reservoirExhausted = reservoirLimit + 1e-9 < faultCapped || (pumpReservoirUnits - actualDelivered) <= 1e-9

        val pumpId = nextPumpId++
        if (actualDelivered > 0.0) {
            pumpBolusHistory += PumpHistoryBolus(
                pumpId = pumpId,
                pumpTimestampMs = nowMs + pumpClockOffsetMs,
                amountUnits = actualDelivered,
                type = type,
                linkedTempId = tempId
            )
            pendingPlantBolusUnits += actualDelivered
            pumpReservoirUnits = max(0.0, pumpReservoirUnits - actualDelivered)
        }
        if (reservoirExhausted) {
            pumpReservoirUnits = max(0.0, pumpReservoirUnits)
            raise(EmulatedAlarm.EMPTY_RESERVOIR)
        }

        val isPartial = partialLimit != null || reservoirLimit + 1e-9 < faultCapped
        if (partialLimit != null) {
            fireFault(DeliveryFaultKind.STOP_NEXT_BOLUS_AT, EmulatedCommand.BOLUS_START, "Bolus stopped early at ${actualDelivered}U of ${quantized}U")
        }
        if (consumeFromQueue(loseAnswerQueue, EmulatedCommand.BOLUS_START)) {
            fireFault(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.BOLUS_START, "Bolus ${actualDelivered}U answer lost; provisional ${quantized}U retained until reconcile")
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.LOST_ANSWER, actualDelivered > 0.0, null, "Answer lost; provisional bolus retained conservatively")
        }
        syncProvisionalBolus(tempId, nowMs, actualDelivered, if (actualDelivered > 0.0) pumpId else null, type)
        if (isPartial) {
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.PARTIAL, actualDelivered > 0.0, actualDelivered, "Partial bolus delivered ${actualDelivered}U of ${quantized}U")
        }
        return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.SUCCESS, true, actualDelivered)
    }

    fun addProvisionalBolus(timestampMs: Long, amountUnits: Double, type: BS.Type): Long {
        val tempId = nextTempId++
        appBoluses += BS(
            timestamp = timestampMs,
            utcOffset = clock.utcOffsetMs(timestampMs),
            amount = amountUnits,
            type = type,
            isValid = true,
            ids = IDs(
                pumpType = PumpType.GENERIC_AAPS,
                pumpSerial = pumpSerial,
                temporaryId = tempId,
                pumpId = null
            ),
            iCfg = iCfg
        )
        return tempId
    }

    fun syncProvisionalBolus(
        temporaryId: Long,
        confirmedTimestampMs: Long,
        confirmedAmountUnits: Double,
        pumpId: Long?,
        type: BS.Type? = null
    ): Boolean {
        val existing = appBoluses.firstOrNull {
            it.ids.pumpSerial == pumpSerial && it.ids.temporaryId == temporaryId
        } ?: return false
        existing.timestamp = confirmedTimestampMs
        existing.utcOffset = clock.utcOffsetMs(confirmedTimestampMs)
        existing.amount = confirmedAmountUnits
        if (type != null) existing.type = type
        if (pumpId != null) existing.ids.pumpId = pumpId
        if (confirmedAmountUnits <= 0.0) existing.isValid = false
        return true
    }

    fun addAppBolusRecord(bolus: BS) {
        appBoluses += bolus
    }

    fun addAppTempBasalRecord(tb: TB) {
        appTempBasals += tb
    }

    fun addEmulatedTempBasal(
        timestampMs: Long,
        rateUph: Double,
        durationMinutes: Int,
        type: TB.Type = TB.Type.EMULATED_PUMP_SUSPEND
    ) {
        val durationMs = durationMinutes * VirtualClock.MS_PER_MINUTE
        val pumpEntry = recordPumpTempBasal(timestampMs, rateUph, durationMs, type)
        upsertAppTempBasal(timestampMs, rateUph, durationMs, type, pumpEntry.pumpId)
    }

    fun startExtendedBolus(
        timestampMs: Long,
        units: Double,
        durationMinutes: Int,
        isEmulatingTempBasal: Boolean = false
    ) {
        require(units.isFinite() && units > 0.0 && durationMinutes > 0)
        val quantized = roundTo4(quantizeDown(units, profileConfig.bolusStepUnits))
        if (quantized <= 0.0) return

        endActiveAppExtendedBolus(timestampMs)

        val durationMs = durationMinutes * VirtualClock.MS_PER_MINUTE
        val eb = EB(
            timestamp = timestampMs,
            utcOffset = clock.utcOffsetMs(timestampMs),
            duration = durationMs,
            amount = quantized,
            isEmulatingTempBasal = isEmulatingTempBasal,
            ids = IDs(pumpType = PumpType.GENERIC_AAPS, pumpSerial = pumpSerial, pumpId = nextPumpId++)
        )
        appExtendedBoluses += eb
        pumpActiveExtended = PumpActiveExtendedBolus(
            startMs = timestampMs,
            endMs = timestampMs + durationMs,
            totalUnits = quantized,
            rateUph = eb.rate
        )
    }

    fun reconcileHistory(): Int {
        var reconciledCount = 0
        val matchedTempIds = mutableSetOf<Long>()

        for (entry in pumpBolusHistory) {
            entry.linkedTempId?.let { matchedTempIds += it }
            if (entry.pumpId in prunedPumpBolusIds) continue

            val byPumpId = appBoluses.firstOrNull {
                it.ids.pumpSerial == pumpSerial && it.ids.pumpId == entry.pumpId
            }
            if (byPumpId != null) {
                if (byPumpId.amount != entry.amountUnits || byPumpId.timestamp != entry.pumpTimestampMs) {
                    byPumpId.amount = entry.amountUnits
                    byPumpId.timestamp = entry.pumpTimestampMs
                    reconciledCount += 1
                }
                continue
            }

            val byTempId = entry.linkedTempId?.let { tid ->
                appBoluses.firstOrNull { it.ids.pumpSerial == pumpSerial && it.ids.temporaryId == tid }
            }
            if (byTempId != null) {
                byTempId.ids.pumpId = entry.pumpId
                byTempId.amount = entry.amountUnits
                byTempId.timestamp = entry.pumpTimestampMs
                byTempId.type = entry.type
                reconciledCount += 1
                continue
            }

            appBoluses += BS(
                timestamp = entry.pumpTimestampMs,
                utcOffset = clock.utcOffsetMs(entry.pumpTimestampMs),
                amount = entry.amountUnits,
                type = entry.type,
                isValid = true,
                ids = IDs(
                    pumpType = PumpType.GENERIC_AAPS,
                    pumpSerial = pumpSerial,
                    pumpId = entry.pumpId
                ),
                iCfg = iCfg
            )
            reconciledCount += 1
        }

        for (bs in appBoluses) {
            val tid = bs.ids.temporaryId
            if (bs.isValid && bs.ids.pumpSerial == pumpSerial && tid != null && bs.ids.pumpId == null && tid !in matchedTempIds) {
                bs.isValid = false
                reconciledCount += 1
            }
        }

        val nowMs = clock.nowMs
        val hardwareTbIds = pumpTempBasalHistory.map { it.pumpId }.toSet()
        for (tb in appTempBasals) {
            val pid = tb.ids.pumpId
            if (tb.isValid && tb.ids.pumpSerial == pumpSerial && pid != null && pid !in hardwareTbIds) {
                tb.isValid = false
                reconciledCount += 1
            }
        }

        for (entry in pumpTempBasalHistory) {
            if (entry.pumpId in prunedPumpTbIds) continue
            val effectiveEndMs = if (entry.physicalEndMs == Long.MAX_VALUE) nowMs else entry.physicalEndMs
            val expectedDuration = effectiveEndMs - entry.physicalStartMs
            if (expectedDuration <= 0L) continue
            val expectedStartMs = entry.physicalStartMs + entry.clockOffsetMs

            val existing = appTempBasals.firstOrNull {
                it.ids.pumpSerial == pumpSerial && it.ids.pumpId == entry.pumpId
            }
            if (existing != null) {
                if (!existing.isValid || existing.timestamp != expectedStartMs ||
                    existing.duration != expectedDuration || existing.rate != entry.rateUph ||
                    existing.type != entry.type
                ) {
                    existing.isValid = true
                    existing.timestamp = expectedStartMs
                    existing.duration = expectedDuration
                    existing.rate = entry.rateUph
                    existing.type = entry.type
                    reconciledCount += 1
                }
            } else {
                appTempBasals += TB(
                    timestamp = expectedStartMs,
                    utcOffset = clock.utcOffsetMs(expectedStartMs),
                    type = entry.type,
                    isAbsolute = true,
                    rate = entry.rateUph,
                    duration = expectedDuration,
                    ids = IDs(pumpType = PumpType.GENERIC_AAPS, pumpSerial = pumpSerial, pumpId = entry.pumpId)
                )
                reconciledCount += 1
            }
        }

        if (reconciledCount > 0) {
            appTempBasals.sortBy { it.timestamp }
            trimOverlappingAppTempBasals()
        }

        fireFault(DeliveryFaultKind.RECONCILE_HISTORY, null, "Reconciled $reconciledCount history record(s)")
        return reconciledCount
    }

    fun currentAppVisibleTemp(nowMs: Long = clock.nowMs): CurrentTemp {
        val activeTb = appTempBasals.lastOrNull { it.isValid && nowMs >= it.timestamp && nowMs < it.end }
        val activeEmulatingEb = appExtendedBoluses
            .lastOrNull { it.isValid && it.isEmulatingTempBasal && nowMs >= it.timestamp && nowMs < it.end }
            ?.toTemporaryBasal(effectiveProfile)

        val chosen = when {
            activeTb != null && activeEmulatingEb != null ->
                if (activeEmulatingEb.timestamp >= activeTb.timestamp) activeEmulatingEb else activeTb
            activeTb != null -> activeTb
            activeEmulatingEb != null -> activeEmulatingEb
            else -> return CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0)
        }

        val remainingMin = max(0, round((chosen.end - nowMs) / 60_000.0).toInt())
        if (remainingMin <= 0) {
            return CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0)
        }
        val runningMin = max(0, ((nowMs - chosen.timestamp) / 60_000L).toInt())
        return CurrentTemp(
            duration = remainingMin,
            rate = chosen.convertedToAbsolute(nowMs, effectiveProfile),
            minutesrunning = runningMin
        )
    }

    fun deliverOneMinute(minuteStartMs: Long): PlantDelivery {
        val bolusNow = pendingPlantBolusUnits
        pendingPlantBolusUnits = 0.0

        if (pumpSuspended) {
            deliveredRecords += DeliveredRecord(
                timeMs = minuteStartMs,
                basalRateUph = 0.0,
                bolusUnits = bolusNow,
                source = "suspended"
            )
            return PlantDelivery(basalRateUph = 0.0, bolusUnits = bolusNow)
        }

        val activeTemp = pumpActiveTemp?.takeIf { minuteStartMs >= it.physicalStartMs && minuteStartMs < it.physicalEndMs }
        if (pumpActiveTemp != null && minuteStartMs >= pumpActiveTemp!!.physicalEndMs) {
            pumpActiveTemp = null
        }

        val activeEb = pumpActiveExtended?.takeIf { minuteStartMs >= it.startMs && minuteStartMs < it.endMs }
        if (pumpActiveExtended != null && minuteStartMs >= pumpActiveExtended!!.endMs) {
            pumpActiveExtended = null
        }

        val desiredRate = (activeTemp?.rateUph ?: effectiveProfile.getBasal(minuteStartMs)) + (activeEb?.rateUph ?: 0.0)
        if (autoRefillReservoir && pumpReservoirUnits < autoRefillThresholdUnits) {
            pumpReservoirUnits = max(pumpReservoirUnits, autoRefillTargetUnits)
        }
        val neededUnits = desiredRate / 60.0
        val deliveredRate = if (neededUnits > 0.0 && pumpReservoirUnits <= neededUnits + 1e-12) {
            val actualRate = roundTo4(pumpReservoirUnits * 60.0)
            pumpReservoirUnits = 0.0
            raise(EmulatedAlarm.EMPTY_RESERVOIR)
            actualRate
        } else {
            pumpReservoirUnits = max(0.0, pumpReservoirUnits - neededUnits)
            desiredRate
        }

        deliveredRecords += DeliveredRecord(
            timeMs = minuteStartMs,
            basalRateUph = deliveredRate,
            bolusUnits = bolusNow,
            source = if (activeTemp != null) "tempBasal" else "scheduledBasal"
        )
        return PlantDelivery(basalRateUph = deliveredRate, bolusUnits = bolusNow)
    }

    fun snapshotAppState(): SimPumpRestartSnapshot = SimPumpRestartSnapshot(
        appBoluses = appBoluses.map { it.copy(ids = it.ids.copy()) },
        appTempBasals = appTempBasals.map { it.copy(ids = it.ids.copy()) },
        appExtendedBoluses = appExtendedBoluses.map { it.copy(ids = it.ids.copy()) },
        nextTempId = nextTempId,
        prunedAppBolusUnits = prunedAppBolusUnits,
        prunedPumpBolusIds = prunedPumpBolusIds.toSet(),
        prunedPumpTbIds = prunedPumpTbIds.toSet()
    )

    fun restoreAppState(snapshot: SimPumpRestartSnapshot) {
        appBoluses.clear()
        appBoluses.addAll(snapshot.appBoluses.map { it.copy(ids = it.ids.copy()) })
        appTempBasals.clear()
        appTempBasals.addAll(snapshot.appTempBasals.map { it.copy(ids = it.ids.copy()) })
        appExtendedBoluses.clear()
        appExtendedBoluses.addAll(snapshot.appExtendedBoluses.map { it.copy(ids = it.ids.copy()) })
        nextTempId = snapshot.nextTempId
        prunedAppBolusUnits = snapshot.prunedAppBolusUnits
        prunedPumpBolusIds.clear()
        prunedPumpBolusIds.addAll(snapshot.prunedPumpBolusIds)
        prunedPumpTbIds.clear()
        prunedPumpTbIds.addAll(snapshot.prunedPumpTbIds)
    }

    override fun state(): EmulatedPumpState {
        val nowMs = clock.nowMs
        val activeTemp = pumpActiveTemp?.takeIf { nowMs < it.physicalEndMs }
        val activeEb = pumpActiveExtended?.takeIf { nowMs < it.endMs }
        return EmulatedPumpState(
            boluses = pumpBolusHistory.map { it.amountUnits },
            bolusRunning = false,
            tempBasal = activeTemp?.let { EmulatedTempBasal(absolute = it.rateUph, percent = null) },
            suspended = pumpSuspended,
            reservoir = roundTo4(pumpReservoirUnits),
            linkUp = !outOfRange && !linkBrokenOnce,
            commands = pumpCommandCount,
            extendedBolus = activeEb?.let {
                EmulatedExtendedBolus(
                    units = it.totalUnits,
                    minutes = ((it.endMs - it.startMs) / VirtualClock.MS_PER_MINUTE).toInt()
                )
            },
            battery = pumpBatteryPct,
            basal = List(24) { hour -> effectiveProfile.getBasalTimeFromMidnight(hour * 3600) }
        )
    }

    override fun saveState(): ByteArray? = null

    private fun enterSuspendedState(nowMs: Long) {
        if (pumpSuspended) return
        pumpSuspended = true
        endActivePumpTempBasal(nowMs)
        val entry = PumpHistoryTempBasal(
            pumpId = nextPumpId++,
            physicalStartMs = nowMs,
            physicalEndMs = Long.MAX_VALUE,
            clockOffsetMs = pumpClockOffsetMs,
            rateUph = 0.0,
            type = TB.Type.PUMP_SUSPEND
        )
        pumpTempBasalHistory += entry
        activeSuspendEntry = entry
    }

    private fun exitSuspendedState(nowMs: Long) {
        if (!pumpSuspended) return
        pumpSuspended = false
        val suspendEntry = activeSuspendEntry
        activeSuspendEntry = null
        if (suspendEntry != null) {
            if (nowMs <= suspendEntry.physicalStartMs) {
                pumpTempBasalHistory.remove(suspendEntry)
            } else {
                suspendEntry.physicalEndMs = nowMs
            }
        }
    }

    private fun lastValidBolusTimeMs(nowMs: Long): Long =
        IobLedgerBuilder.normalizeBolusesForClockSkew(nowMs, appBoluses)
            .filter { it.isValid && it.type != BS.Type.PRIMING && it.amount > 0.0 }
            .maxOfOrNull { it.timestamp }
            ?: 0L

    private fun checkPreTransportFaults(
        command: EmulatedCommand,
        rawValue: Double,
        quantizedValue: Double,
        durationMinutes: Int?
    ): CommandExecutionResult? {
        if (consumeFromQueue(queueRejectQueue, command)) {
            fireFault(DeliveryFaultKind.QUEUE_REJECT, command, "Command rejected by queue")
            return recordRequest(command, rawValue, quantizedValue, durationMinutes, CommandOutcome.QUEUE_REJECTED, false, null, "Queue rejected")
        }
        if (consumeFromQueue(skipCommandQueue, command)) {
            fireFault(DeliveryFaultKind.SKIP_COMMAND, command, "Command skipped")
            return recordRequest(command, rawValue, quantizedValue, durationMinutes, CommandOutcome.SKIPPED, false, null, "Skipped")
        }
        if (consumeFromQueue(failCommandQueue, command)) {
            fireFault(DeliveryFaultKind.FAIL_COMMAND, command, "Command failed before pump enactment")
            return recordRequest(command, rawValue, quantizedValue, durationMinutes, CommandOutcome.FAILURE, false, null, "Failed")
        }
        if (outOfRange) {
            fireFault(DeliveryFaultKind.SET_OUT_OF_RANGE, command, "Pump out of range")
            return recordRequest(command, rawValue, quantizedValue, durationMinutes, CommandOutcome.OUT_OF_RANGE, false, null, "Out of range")
        }
        if (linkBrokenOnce) {
            linkBrokenOnce = false
            fireFault(DeliveryFaultKind.BREAK_LINK, command, "Transport link broken for this attempt")
            return recordRequest(command, rawValue, quantizedValue, durationMinutes, CommandOutcome.LINK_BROKEN, false, null, "Link broken")
        }
        return null
    }

    // Strict FIFO per PumpEmulatorControl: later entries wait until earlier ones are consumed.
    private fun consumeFromQueue(queue: ArrayDeque<EmulatedCommand>, target: EmulatedCommand): Boolean {
        if (queue.firstOrNull() != target) return false
        queue.removeFirst()
        return true
    }

    private fun fireFault(fault: DeliveryFaultKind, command: EmulatedCommand?, detail: String) {
        firedFaultRecords += FiredFault(
            timeMs = clock.nowMs,
            fault = fault,
            command = command,
            detail = detail
        )
    }

    private fun recordPumpTempBasal(startMs: Long, rateUph: Double, durationMs: Long, type: TB.Type): PumpHistoryTempBasal {
        endActivePumpTempBasal(startMs)
        val entry = PumpHistoryTempBasal(
            pumpId = nextPumpId++,
            physicalStartMs = startMs,
            physicalEndMs = startMs + durationMs,
            clockOffsetMs = pumpClockOffsetMs,
            rateUph = rateUph,
            type = type
        )
        pumpTempBasalHistory += entry
        pumpActiveTemp = entry
        return entry
    }

    private fun endActivePumpTempBasal(nowMs: Long): Boolean {
        var hadRunning = false
        val iter = pumpTempBasalHistory.iterator()
        while (iter.hasNext()) {
            val tb = iter.next()
            if (tb === activeSuspendEntry) continue
            if (tb.physicalStartMs < nowMs && tb.physicalEndMs > nowMs) {
                tb.physicalEndMs = nowMs
                hadRunning = true
            } else if (tb.physicalStartMs >= nowMs) {
                if (tb.physicalEndMs > nowMs) hadRunning = true
                iter.remove()
            }
        }
        pumpActiveTemp = null
        return hadRunning
    }

    private fun upsertAppTempBasal(startMs: Long, rateUph: Double, durationMs: Long, type: TB.Type, pumpId: Long) {
        endActiveAppTempBasal(startMs)
        appTempBasals += TB(
            timestamp = startMs,
            utcOffset = clock.utcOffsetMs(startMs),
            type = type,
            isAbsolute = true,
            rate = rateUph,
            duration = durationMs,
            ids = IDs(pumpType = PumpType.GENERIC_AAPS, pumpSerial = pumpSerial, pumpId = pumpId)
        )
    }

    private fun endActiveAppTempBasal(nowMs: Long) {
        for (tb in appTempBasals) {
            if (!tb.isValid) continue
            if (tb.timestamp < nowMs && tb.end > nowMs) {
                tb.duration = nowMs - tb.timestamp
            } else if (tb.timestamp >= nowMs) {
                tb.isValid = false
            }
        }
    }

    private fun trimOverlappingAppTempBasals() {
        var prev: TB? = null
        for (tb in appTempBasals) {
            if (!tb.isValid) continue
            val p = prev
            if (p != null && p.end > tb.timestamp) {
                val newDur = tb.timestamp - p.timestamp
                if (newDur > 0L) p.duration = newDur else p.isValid = false
            }
            prev = tb
        }
    }

    private fun endActiveAppExtendedBolus(nowMs: Long) {
        for (eb in appExtendedBoluses) {
            if (!eb.isValid) continue
            if (eb.timestamp < nowMs && eb.end > nowMs) {
                val newDuration = nowMs - eb.timestamp
                eb.amount *= newDuration.toDouble() / eb.duration.toDouble()
                eb.duration = newDuration
            } else if (eb.timestamp >= nowMs) {
                eb.isValid = false
            }
        }
    }

    private fun recordRequest(
        command: EmulatedCommand,
        rawValue: Double,
        quantizedValue: Double,
        durationMinutes: Int?,
        outcome: CommandOutcome,
        enacted: Boolean,
        acknowledgedValue: Double?,
        detail: String = ""
    ): CommandExecutionResult {
        requestedRecords += RequestedCommandRecord(
            timeMs = clock.nowMs,
            command = command,
            rawValue = if (rawValue.isFinite()) rawValue else -1.0,
            quantizedValue = quantizedValue,
            durationMinutes = durationMinutes,
            outcome = outcome,
            enacted = enacted,
            detail = detail
        )
        return CommandExecutionResult(
            outcome = outcome,
            enacted = enacted,
            requestedValue = rawValue,
            quantizedValue = quantizedValue,
            acknowledgedValue = acknowledgedValue,
            detail = detail
        )
    }

    companion object {

        private val SUPPORTED_COMMANDS = setOf(
            EmulatedCommand.BOLUS_START,
            EmulatedCommand.TEMP_BASAL_START,
            EmulatedCommand.TEMP_BASAL_STOP
        )

        fun quantizeDown(value: Double, step: Double): Double {
            if (!value.isFinite() || value <= 0.0) return 0.0
            if (step <= 0.0) return value
            return floor((value + 1e-9) / step) * step
        }

        private fun roundTo4(value: Double): Double = round(value * 10_000.0) / 10_000.0
    }
}
