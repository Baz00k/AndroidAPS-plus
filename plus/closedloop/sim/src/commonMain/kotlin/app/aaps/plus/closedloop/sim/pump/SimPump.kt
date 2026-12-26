package app.aaps.plus.closedloop.sim.pump

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TB
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.interfaces.pump.emulator.EmulatedExtendedBolus
import app.aaps.core.interfaces.pump.emulator.EmulatedPumpState
import app.aaps.core.interfaces.pump.emulator.EmulatedTempBasal
import app.aaps.core.interfaces.pump.emulator.EmulatorSpeed
import app.aaps.core.interfaces.pump.emulator.PumpEmulatorControl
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
    val nextTempId: Long
)

class SimPump(
    private val clock: VirtualClock,
    private val profileConfig: ProfileConfig,
    private val effectiveProfile: EffectiveProfile,
    private val pumpSerial: String = "SIM-001"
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

    // Pump ground-truth state and hardware history (never read directly by the controller).
    private data class PumpHistoryBolus(
        val pumpId: Long,
        val pumpTimestampMs: Long,
        val amountUnits: Double,
        val type: BS.Type,
        val linkedTempId: Long? = null
    )

    private data class PumpHistoryTempBasal(
        val pumpId: Long,
        val startMs: Long,
        var endMs: Long,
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
    private var pumpActiveExtended: PumpActiveExtendedBolus? = null
    private var pendingPlantBolusUnits: Double = 0.0
    private var pumpSuspended: Boolean = false
    private var pumpReservoirUnits: Double = 200.0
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

    fun requestedLedger(): List<RequestedCommandRecord> = requestedRecords.toList()
    fun deliveredLedger(): List<DeliveredRecord> = deliveredRecords.toList()
    fun firedFaults(): List<FiredFault> = firedFaultRecords.toList()
    fun alarms(): Set<EmulatedAlarm> = activeAlarms.toSet()
    fun pumpClockOffsetMs(): Long = pumpClockOffsetMs

    fun appVisibleLedger(): AppVisibleLedgerSnapshot = AppVisibleLedgerSnapshot(
        boluses = appBoluses.map { it.copy() },
        tempBasals = appTempBasals.map { it.copy() },
        extendedBoluses = appExtendedBoluses.map { it.copy() }
    )

    fun totalGroundTruthBolusUnits(): Double = pumpBolusHistory.sumOf { it.amountUnits }

    fun totalAppVisibleBolusUnits(): Double =
        appBoluses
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
            pumpSuspended = true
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
        pumpSuspended = false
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
        val quantized = quantizeDown(units, profileConfig.bolusStepUnits)
        if (quantized <= 0.0) return false
        val pumpId = nextPumpId++
        pumpBolusHistory += PumpHistoryBolus(
            pumpId = pumpId,
            pumpTimestampMs = clock.nowMs + pumpClockOffsetMs,
            amountUnits = quantized,
            type = BS.Type.NORMAL,
            linkedTempId = null
        )
        pendingPlantBolusUnits += quantized
        pumpReservoirUnits = max(0.0, pumpReservoirUnits - quantized)
        firedFaultRecords += FiredFault(
            timeMs = clock.nowMs,
            fault = DeliveryFaultKind.BOLUS_ON_PUMP,
            detail = "External bolus ${quantized}U delivered on pump (pumpId=$pumpId)"
        )
        return true
    }

    override fun suspendOnPump(suspended: Boolean): Boolean {
        pumpSuspended = suspended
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

    fun quantizeBasalRate(rateUph: Double, nowMs: Long = clock.nowMs): Double {
        if (!rateUph.isFinite() || rateUph <= 0.0) return 0.0
        val cap = maxSafeBasalUph(nowMs)
        if (!cap.isFinite() || cap <= 0.0) return 0.0
        val clamped = rateUph.coerceIn(0.0, cap)
        val step = profileConfig.basalStepUph
        if (step <= 0.0) return roundTo4(clamped).coerceAtMost(cap)
        var rounded = roundTo4(round(clamped / step) * step)
        if (rounded > cap + 1e-9) {
            rounded = roundTo4(quantizeDown(cap, step))
        }
        if (rounded > cap) {
            rounded = roundTo4(max(0.0, rounded - step))
        }
        return rounded.coerceIn(0.0, cap)
    }

    fun quantizeBolusUnits(units: Double, maxExposureRemainingUnits: Double): Double {
        if (!units.isFinite() || !maxExposureRemainingUnits.isFinite()) return 0.0
        val cap = min(profileConfig.maxBolusUnits, max(0.0, maxExposureRemainingUnits))
        if (profileConfig.maxIobUnits <= 0.0 || cap <= 0.0 || units <= 0.0) return 0.0
        val clamped = units.coerceIn(0.0, cap)
        val step = profileConfig.bolusStepUnits
        if (step <= 0.0) return roundTo4(clamped).coerceAtMost(cap)
        var rounded = roundTo4(quantizeDown(clamped, step))
        if (rounded > cap) {
            rounded = roundTo4(max(0.0, rounded - step))
        }
        return rounded.coerceIn(0.0, cap)
    }

    fun requestTempBasal(
        rateUph: Double,
        durationMinutes: Int,
        commandDeadlineMs: Long? = null
    ): CommandExecutionResult {
        val nowMs = clock.nowMs
        if (!rateUph.isFinite() || rateUph < 0.0 || durationMinutes < 0) {
            return recordRequest(
                command = EmulatedCommand.TEMP_BASAL_START,
                rawValue = rateUph,
                quantizedValue = 0.0,
                durationMinutes = durationMinutes,
                outcome = CommandOutcome.REJECTED_NON_FINITE,
                enacted = false,
                acknowledgedValue = null,
                detail = "Rejected invalid TBR rate=$rateUph duration=$durationMinutes"
            )
        }

        if (durationMinutes == 0) {
            if (rateUph > 0.0) {
                return recordRequest(
                    command = EmulatedCommand.TEMP_BASAL_STOP,
                    rawValue = rateUph,
                    quantizedValue = 0.0,
                    durationMinutes = 0,
                    outcome = CommandOutcome.REJECTED_CONSTRAINT,
                    enacted = false,
                    acknowledgedValue = null,
                    detail = "Rejected nonzero rate=$rateUph with zero duration"
                )
            }
            return cancelTempBasal(commandDeadlineMs)
        }

        if (commandDeadlineMs != null && nowMs > commandDeadlineMs) {
            return recordRequest(
                command = EmulatedCommand.TEMP_BASAL_START,
                rawValue = rateUph,
                quantizedValue = 0.0,
                durationMinutes = durationMinutes,
                outcome = CommandOutcome.QUEUE_REJECTED,
                enacted = false,
                acknowledgedValue = null,
                detail = "Command deadline expired"
            )
        }

        val quantized = quantizeBasalRate(rateUph, nowMs)
        val cap = maxSafeBasalUph(nowMs)
        check(quantized <= cap + 1e-9) { "Post-quantization basal $quantized exceeded cap $cap" }

        checkPreTransportFaults(EmulatedCommand.TEMP_BASAL_START, rateUph, quantized, durationMinutes)?.let { return it }

        if (noopTbrSuccessCount > 0) {
            noopTbrSuccessCount -= 1
            fireFault(DeliveryFaultKind.NOOP_TBR_SUCCESS, EmulatedCommand.TEMP_BASAL_START, "Callback reported success without enacting new TBR")
            return recordRequest(
                command = EmulatedCommand.TEMP_BASAL_START,
                rawValue = rateUph,
                quantizedValue = quantized,
                durationMinutes = durationMinutes,
                outcome = CommandOutcome.NOOP_SUCCESS,
                enacted = false,
                acknowledgedValue = null,
                detail = "No-op TBR callback success; existing pump state unchanged"
            )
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
        type: BS.Type = BS.Type.SMB,
        currentAppIobUnits: Double = 0.0,
        commandDeadlineMs: Long? = null
    ): CommandExecutionResult {
        val nowMs = clock.nowMs
        if (!units.isFinite() || units < 0.0 || !currentAppIobUnits.isFinite()) {
            return recordRequest(
                command = EmulatedCommand.BOLUS_START,
                rawValue = units,
                quantizedValue = 0.0,
                durationMinutes = null,
                outcome = CommandOutcome.REJECTED_NON_FINITE,
                enacted = false,
                acknowledgedValue = null,
                detail = "Rejected non-finite bolus=$units iob=$currentAppIobUnits"
            )
        }

        val remainingExposure = max(0.0, profileConfig.maxIobUnits - currentAppIobUnits)
        val quantized = quantizeBolusUnits(units, remainingExposure)
        if (quantized <= 0.0) {
            return recordRequest(
                command = EmulatedCommand.BOLUS_START,
                rawValue = units,
                quantizedValue = 0.0,
                durationMinutes = null,
                outcome = CommandOutcome.REJECTED_CONSTRAINT,
                enacted = false,
                acknowledgedValue = 0.0,
                detail = "Bolus capped to 0 after constraint/quantization (maxIob=${profileConfig.maxIobUnits}, iob=$currentAppIobUnits)"
            )
        }
        check(quantized <= profileConfig.maxBolusUnits + 1e-9) { "Bolus $quantized exceeded maxBolus" }
        check(currentAppIobUnits + quantized <= profileConfig.maxIobUnits + 1e-9) { "Bolus $quantized exceeded maxIob" }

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
        val partialLimit = if (stopNextBolusAtQueue.isNotEmpty()) stopNextBolusAtQueue.removeFirst() else null
        val actualDelivered = if (partialLimit != null) {
            roundTo4(min(quantized, quantizeDown(partialLimit, profileConfig.bolusStepUnits)))
        } else {
            quantized
        }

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

        if (partialLimit != null) {
            fireFault(DeliveryFaultKind.STOP_NEXT_BOLUS_AT, EmulatedCommand.BOLUS_START, "Bolus stopped early at ${actualDelivered}U of ${quantized}U")
            if (consumeFromQueue(loseAnswerQueue, EmulatedCommand.BOLUS_START)) {
                fireFault(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.BOLUS_START, "Partial bolus ${actualDelivered}U answer lost; provisional ${quantized}U kept until reconcile")
                return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.LOST_ANSWER, actualDelivered > 0.0, null, "Partial delivery with lost answer")
            }
            syncProvisionalBolus(tempId, nowMs, actualDelivered, if (actualDelivered > 0.0) pumpId else null, type)
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.PARTIAL, actualDelivered > 0.0, actualDelivered, "Partial bolus delivered ${actualDelivered}U of ${quantized}U")
        }

        if (consumeFromQueue(loseAnswerQueue, EmulatedCommand.BOLUS_START)) {
            fireFault(DeliveryFaultKind.LOSE_ANSWER, EmulatedCommand.BOLUS_START, "Pump delivered ${actualDelivered}U (pumpId=$pumpId), answer lost; provisional tempId=$tempId retained")
            return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.LOST_ANSWER, true, null, "Answer lost; provisional bolus retained conservatively")
        }

        syncProvisionalBolus(tempId, nowMs, actualDelivered, pumpId, type)
        return recordRequest(EmulatedCommand.BOLUS_START, units, quantized, null, CommandOutcome.SUCCESS, true, actualDelivered)
    }

    fun addProvisionalBolus(timestampMs: Long, amountUnits: Double, type: BS.Type): Long {
        val tempId = nextTempId++
        appBoluses += BS(
            timestamp = timestampMs,
            utcOffset = 0L,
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
        existing.amount = confirmedAmountUnits
        if (type != null) existing.type = type
        if (pumpId != null) existing.ids.pumpId = pumpId
        if (confirmedAmountUnits <= 0.0) existing.isValid = false
        return true
    }

    fun addAppBolusRecord(bolus: BS) {
        appBoluses += bolus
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
            utcOffset = 0L,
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

    /**
     * Reconciles full pump hardware history (boluses and temp basals) into the app-visible ledger:
     * provisional records with matching tempId/pumpId are confirmed/corrected in place, unmatched
     * provisional boluses are invalidated, and missing pump-side history records are imported once.
     */
    fun reconcileHistory(): Int {
        var reconciledCount = 0
        val matchedTempIds = mutableSetOf<Long>()

        for (entry in pumpBolusHistory) {
            entry.linkedTempId?.let { matchedTempIds += it }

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
                utcOffset = 0L,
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

        for (entry in pumpTempBasalHistory) {
            val expectedDuration = entry.endMs - entry.startMs
            if (expectedDuration <= 0L) continue

            val existing = appTempBasals.firstOrNull {
                it.ids.pumpSerial == pumpSerial && it.ids.pumpId == entry.pumpId
            }
            if (existing != null) {
                if (!existing.isValid || existing.timestamp != entry.startMs ||
                    existing.duration != expectedDuration || existing.rate != entry.rateUph
                ) {
                    existing.isValid = true
                    existing.timestamp = entry.startMs
                    existing.duration = expectedDuration
                    existing.rate = entry.rateUph
                    reconciledCount += 1
                }
            } else {
                appTempBasals += TB(
                    timestamp = entry.startMs,
                    utcOffset = 0L,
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
        val active = appTempBasals.lastOrNull { it.isValid && nowMs >= it.timestamp && nowMs < it.end }
            ?: return CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0)
        val remainingMin = max(0, round((active.end - nowMs) / 60_000.0).toInt())
        val runningMin = max(0, ((nowMs - active.timestamp) / 60_000L).toInt())
        return CurrentTemp(
            duration = remainingMin,
            rate = active.rate,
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

        val activeTemp = pumpActiveTemp?.takeIf { minuteStartMs >= it.startMs && minuteStartMs < it.endMs }
        if (pumpActiveTemp != null && minuteStartMs >= pumpActiveTemp!!.endMs) {
            pumpActiveTemp = null
        }

        val activeEb = pumpActiveExtended?.takeIf { minuteStartMs >= it.startMs && minuteStartMs < it.endMs }
        if (pumpActiveExtended != null && minuteStartMs >= pumpActiveExtended!!.endMs) {
            pumpActiveExtended = null
        }

        val basalRate = (activeTemp?.rateUph ?: effectiveProfile.getBasal(minuteStartMs)) + (activeEb?.rateUph ?: 0.0)
        pumpReservoirUnits = max(0.0, pumpReservoirUnits - basalRate / 60.0)
        deliveredRecords += DeliveredRecord(
            timeMs = minuteStartMs,
            basalRateUph = basalRate,
            bolusUnits = bolusNow,
            source = if (activeTemp != null) "tempBasal" else "scheduledBasal"
        )
        return PlantDelivery(basalRateUph = basalRate, bolusUnits = bolusNow)
    }

    fun snapshotAppState(): SimPumpRestartSnapshot = SimPumpRestartSnapshot(
        appBoluses = appBoluses.map { it.copy(ids = it.ids.copy()) },
        appTempBasals = appTempBasals.map { it.copy(ids = it.ids.copy()) },
        appExtendedBoluses = appExtendedBoluses.map { it.copy(ids = it.ids.copy()) },
        nextTempId = nextTempId
    )

    fun restoreAppState(snapshot: SimPumpRestartSnapshot) {
        appBoluses.clear()
        appBoluses.addAll(snapshot.appBoluses.map { it.copy(ids = it.ids.copy()) })
        appTempBasals.clear()
        appTempBasals.addAll(snapshot.appTempBasals.map { it.copy(ids = it.ids.copy()) })
        appExtendedBoluses.clear()
        appExtendedBoluses.addAll(snapshot.appExtendedBoluses.map { it.copy(ids = it.ids.copy()) })
        nextTempId = snapshot.nextTempId
    }

    override fun state(): EmulatedPumpState {
        val nowMs = clock.nowMs
        val activeTemp = pumpActiveTemp?.takeIf { nowMs < it.endMs }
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
            startMs = startMs,
            endMs = startMs + durationMs,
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
            if (tb.startMs < nowMs && tb.endMs > nowMs) {
                tb.endMs = nowMs
                hadRunning = true
            } else if (tb.startMs >= nowMs) {
                if (tb.endMs > nowMs) hadRunning = true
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
            utcOffset = 0L,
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
