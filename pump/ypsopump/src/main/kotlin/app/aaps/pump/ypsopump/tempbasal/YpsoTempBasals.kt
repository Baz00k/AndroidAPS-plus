package app.aaps.pump.ypsopump.tempbasal

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.pump.ypsopump.basal.ProfileCheck
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.driver.CommandStart
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.driver.YpsoReading
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import kotlin.math.ceil

sealed interface Refusal {

    data class OutOfRange(val percent: Int, val minutes: Int) : Refusal

    /** The rate asked for needs more than the pump's highest percent of its rate now. */
    data class AboveLimit(val percent: Long) : Refusal

    data object NoPump : Refusal

    /** No schedule read from the pump is confirmed, or the pump's hour is not known. */
    data object ScheduleNotConfirmed : Refusal

    /** The pump's own rate at its hour is 0, so a percent of it gives nothing. */
    data object NoBaseRate : Refusal

    /** AAPS would count a percent against other rates than the pump gives. */
    data class ProfileNotSet(val check: ProfileCheck?) : Refusal

    data object PumpStopped : Refusal

    data object NoInsulin : Refusal

    data object RestartNotAcknowledged : Refusal

    data object ClockOff : Refusal
}

/** [stoppedFirst]: the one running before was ended by this command. */
sealed interface TempBasalOutcome {

    /** A status read on the same link showed it running. */
    data class Started(val percent: Int, val minutes: Int, val stoppedFirst: Boolean) : TempBasalOutcome

    /** The pump already ran it; nothing was sent. */
    data class Kept(val percent: Int, val remainingMinutes: Int) : TempBasalOutcome

    /** A status read showed none running. [sent]: false when there was nothing to stop or nothing could be sent. */
    data class Stopped(val sent: Boolean) : TempBasalOutcome

    data class Refused(val refusal: Refusal) : TempBasalOutcome

    /** The loop asked for more than 100 %, which was refused, and the pump runs its own basal. */
    data class OwnBasal(val refusal: Refusal, val sent: Boolean) : TempBasalOutcome

    /** Nothing was sent. */
    data class NotRead(val reason: String) : TempBasalOutcome

    /** Above 100 % and AAPS took no record of it, so it was not sent. */
    data class NotRecorded(val stoppedFirst: Boolean) : TempBasalOutcome

    data class NotStarted(val reason: String, val stoppedFirst: Boolean) : TempBasalOutcome

    /** The pump may or may not have started [percent]; its history will say. */
    data class StartUnknown(val reason: String, val percent: Int, val stoppedFirst: Boolean) : TempBasalOutcome

    /** The pump still runs a temporary basal. */
    data class NotStopped(val reason: String) : TempBasalOutcome

    /** The pump may or may not have stopped it; the next status read will say. */
    data class StopUnknown(val reason: String) : TempBasalOutcome

    /** The driver was stopped, the pump forgotten or the key changed during the command: nothing more was done. */
    data object Abandoned : TempBasalOutcome

    val success: Boolean get() = this is Started || this is Kept || this is Stopped || this is OwnBasal
}

// The pump refuses a start while one runs, so a change is a stop, then a start. Every write is followed by a status
// read on the same link, and the records follow that read. This driver sends a write once and never again.
class YpsoTempBasals(
    private val driver: YpsoPumpDriver,
    private val records: TempBasalRecords,
    /** The check of the profile AAPS runs now, which it counts a percent against; null when it runs none. */
    private val runningProfileCheck: suspend () -> ProfileCheck?,
    private val readStatus: suspend () -> StatusRead,
    private val serial: () -> String?,
    private val aapsLogger: AAPSLogger,
    private val phoneTime: PhoneTime
) {

    /**
     * Of the pump's own rate at its hour, which is also the rate AAPS is told. A tie goes down, and a float error away
     * from a step lands on it. Null without a rate to take a percent of.
     */
    fun percentOf(absolute: Double): Long? {
        val hour = driver.basal.pumpHour() ?: return null
        val rate = driver.basal.lastRate(hour)?.takeIf { it > 0 } ?: return null
        if (!absolute.isFinite() || absolute < 0) return -1
        return ceil(absolute * CENTI * CENTI / rate - 0.5 - TIE_TOLERANCE).toLong()
    }

    /** A request that cannot be sent as a percent is refused as an increase is: it may be one. */
    suspend fun setAbsolute(absolute: Double, minutes: Int, enforceNew: Boolean, type: PumpSync.TemporaryBasalType): TempBasalOutcome {
        if (absolute == 0.0) return setPercent(0, minutes, enforceNew, type)
        val hour = driver.basal.pumpHour()
        val rate = hour?.let(driver.basal::lastRate)
        val percent = percentOf(absolute)
        val refusal = when {
            percent == null       -> if (rate == 0) Refusal.NoBaseRate else Refusal.ScheduleNotConfirmed
            percent > MAX_PERCENT -> Refusal.AboveLimit(percent)
            else                  -> return setPercent(percent.toInt(), minutes, enforceNew, type)
        }
        return onStatus { _, _, status, _ -> TempBasalOutcome.Refused(undeliverable(status) ?: refusal) }
    }

    suspend fun setPercent(percent: Int, minutes: Int, enforceNew: Boolean, type: PumpSync.TemporaryBasalType): TempBasalOutcome {
        if (percent !in 0..MAX_PERCENT || minutes !in YpsoCommands.TEMP_BASAL_MINUTES) return TempBasalOutcome.Refused(Refusal.OutOfRange(percent, minutes))
        return onStatus { pump, start, status, earlier -> setPercent(pump, start, status, earlier, percent, minutes, enforceNew, type) }
    }

    private suspend fun onStatus(then: suspend (pump: String, start: CommandStart, status: SystemStatus, earlier: YpsoReading?) -> TempBasalOutcome): TempBasalOutcome {
        val pump = serial() ?: return TempBasalOutcome.Refused(Refusal.NoPump)
        val start = driver.beginCommand() ?: return TempBasalOutcome.Refused(Refusal.NoPump)
        val earlier = driver.reading.value
        val status = when (val read = readStatus()) {
            is StatusRead.Read -> read.status
            else               -> return TempBasalOutcome.NotRead(read.toString())
        }
        if (!driver.isCurrent(start)) return TempBasalOutcome.Abandoned
        return then(pump, start, status, earlier)
    }

    private suspend fun setPercent(
        pump: String, start: CommandStart, status: SystemStatus, earlier: YpsoReading?, percent: Int, minutes: Int, enforceNew: Boolean, type: PumpSync.TemporaryBasalType
    ): TempBasalOutcome {
        val running = status.mode == PumpMode.RUNNING && TempBasalRecords.runs(status)
        // Before a new record: one left to run past its successor's end would be counted again from there.
        if (!running) records.noneAt(pump, phoneTime.now(), earlier)
        if (percent == NO_CHANGE) return if (running) stop(pump, start) else TempBasalOutcome.Stopped(sent = false)
        undeliverable(status)?.let { return TempBasalOutcome.Refused(it) }
        if (percent > NO_CHANGE) increaseRefusal()?.let { refusal ->
            // A person asks with enforceNew and is told of a refusal. After one the loop sends no SMB, and what ran before
            // runs on, 0 % perhaps, so the loop gets the most that needs no increase: what runs, or 100 %.
            if (enforceNew) return TempBasalOutcome.Refused(refusal)
            if (!running) return TempBasalOutcome.OwnBasal(refusal, sent = false)
            if (status.tempBasalPercent in NO_CHANGE + 1L..percent) return TempBasalOutcome.Kept(status.tempBasalPercent.toInt(), status.tempBasalMinutesRemaining.toInt())
            val stopped = stop(pump, start)
            return if (stopped is TempBasalOutcome.Stopped) TempBasalOutcome.OwnBasal(refusal, stopped.sent) else stopped
        }
        if (!enforceNew && running && status.tempBasalPercent == percent.toLong() && status.tempBasalMinutesRemaining >= KEEP_MIN_MINUTES)
            return TempBasalOutcome.Kept(percent, status.tempBasalMinutesRemaining.toInt())
        if (running) {
            when (val stopped = stop(pump, start)) {
                is TempBasalOutcome.Stopped -> Unit
                else                        -> return stopped
            }
        }
        return start(pump, start, percent, minutes, type, stoppedFirst = running)
    }

    /** Sent whatever the pump runs: ending a temporary basal returns the pump to its own schedule. */
    suspend fun cancel(): TempBasalOutcome {
        val pump = serial() ?: return TempBasalOutcome.Refused(Refusal.NoPump)
        val start = driver.beginCommand() ?: return TempBasalOutcome.Refused(Refusal.NoPump)
        return stop(pump, start)
    }

    /** What keeps any start from being sent or from meaning anything, a reduction included. */
    private fun undeliverable(status: SystemStatus): Refusal? = when {
        driver.restartSeen                                                        -> Refusal.RestartNotAcknowledged
        status.mode != PumpMode.RUNNING                                           -> Refusal.PumpStopped
        (status.reservoir as? Reservoir.Level)?.let { it.centiUnits > 0 } != true -> Refusal.NoInsulin
        else                                                                      -> null
    }

    // AAPS may miss insulin the pump gives, or count a percent against other rates; a reduction is sent all the same.
    // The percent is of the rate at the pump's hour and AAPS counts it by the phone's hour: with the clocks off, the
    // two hours differ for that much of every hour.
    private suspend fun increaseRefusal(): Refusal? {
        val profile = runningProfileCheck()
        val at = phoneTime.now()
        val wall = driver.basal.pumpWallClock()
        val rate = wall?.hour?.let(driver.basal::confirmedRate)
        val clockOff = wall != null && YpsoHistorySync.isClockOff(YpsoHistorySync.clockAheadMillis(wall, at, phoneTime.zone()))
        return when {
            rate == null                                                      -> Refusal.ScheduleNotConfirmed
            rate == 0                                                         -> Refusal.NoBaseRate
            clockOff                                                          -> Refusal.ClockOff
            profile != ProfileCheck.Set                                       -> Refusal.ProfileNotSet(profile)
            else                                                              -> null
        }
    }

    private suspend fun stop(pump: String, start: CommandStart): TempBasalOutcome {
        val sentAt = phoneTime.now()
        val written = driver.writeCommand(start, YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoCommands.stopTempBasal())
        val answeredAt = phoneTime.now()
        if (written is EncryptedWrite.Unknown || written == EncryptedWrite.KeyRejected) return TempBasalOutcome.StopUnknown(written.toString())
        val sent = written == EncryptedWrite.Accepted
        if (sent) phoneTime.pause(STATUS_SETTLE_MILLIS)
        val earlier = driver.reading.value
        val check = readStatus()
        if (!driver.isCurrent(start)) return TempBasalOutcome.Abandoned
        val status = (check as? StatusRead.Read)?.status
            ?: return if (sent) TempBasalOutcome.StopUnknown("check: $check") else TempBasalOutcome.NotStopped("$written; check: $check")
        if (status.mode == PumpMode.RUNNING && TempBasalRecords.runs(status)) return TempBasalOutcome.NotStopped(if (sent) "the pump still runs ${status.tempBasalPercent} %" else written.toString())
        if (sent) records.stopped(pump, sentAt, answeredAt) else records.noneAt(pump, phoneTime.now(), earlier)
        aapsLogger.info(LTag.PUMP, "YpsoPump temporary basal stopped; sent: $written")
        return TempBasalOutcome.Stopped(sent)
    }

    private suspend fun start(pump: String, start: CommandStart, percent: Int, minutes: Int, type: PumpSync.TemporaryBasalType, stoppedFirst: Boolean): TempBasalOutcome {
        val body = (YpsoCommands.startTempBasal(percent, minutes) as? YpsoEncoding.Ok)?.value
            ?: return TempBasalOutcome.Refused(Refusal.OutOfRange(percent, minutes))
        if (!driver.isCurrent(start)) return TempBasalOutcome.Abandoned
        val id = phoneTime.now()
        if (!records.sending(pump, percent, minutes, type, id)) {
            if (percent > NO_CHANGE) return TempBasalOutcome.NotRecorded(stoppedFirst)
            // AAPS then counts the pump's own rates, which is more than the pump gives.
            aapsLogger.warn(LTag.PUMP, "YpsoPump temporary basal of $percent % is sent though AAPS took no record of it")
        }
        val written = driver.writeCommand(start, YpsoCharacteristic.TEMP_BASAL_START_STOP, body)
        val outcome = when (written) {
            EncryptedWrite.Accepted -> {
                phoneTime.pause(STATUS_SETTLE_MILLIS)
                val check = readStatus()
                val status = (check as? StatusRead.Read)?.status
                when {
                    !driver.isCurrent(start) -> TempBasalOutcome.Abandoned
                    status == null           -> TempBasalOutcome.StartUnknown("check: $check", percent, stoppedFirst)
                    shows(status, percent, minutes) -> TempBasalOutcome.Started(percent, minutes, stoppedFirst)
                    else                     -> TempBasalOutcome.NotStarted("the pump runs ${status.tempBasalPercent} % for ${status.tempBasalMinutesRemaining} min", stoppedFirst)
                }
            }

            is EncryptedWrite.Refused -> {
                readStatus()
                if (driver.isCurrent(start)) TempBasalOutcome.NotStarted("refused with ${written.status.code}", stoppedFirst) else TempBasalOutcome.Abandoned
            }

            is EncryptedWrite.Unknown, EncryptedWrite.KeyRejected -> TempBasalOutcome.StartUnknown(written.toString(), percent, stoppedFirst)
            else                      -> TempBasalOutcome.NotStarted("not sent: $written", stoppedFirst)
        }
        val unknown = outcome is TempBasalOutcome.StartUnknown || outcome == TempBasalOutcome.Abandoned && written == EncryptedWrite.Accepted
        when {
            outcome is TempBasalOutcome.Started -> records.started(pump, id)
            unknown                             -> records.unknown(pump, id, percent)
            else                                -> records.withdrawn(pump, id)
        }
        aapsLogger.info(LTag.PUMP, "YpsoPump temporary basal $percent % for $minutes min: $written, $outcome")
        return outcome
    }

    /** Remaining minutes may already read one or two below the request. */
    private fun shows(status: SystemStatus, percent: Int, minutes: Int): Boolean =
        status.mode == PumpMode.RUNNING && status.tempBasalPercent == percent.toLong() &&
            status.tempBasalMinutesRemaining in (minutes - STARTED_SLACK_MINUTES).toLong()..minutes.toLong()

    companion object {

        const val MAX_PERCENT = YpsoLimits.TEMP_BASAL_MAX_PERCENT
        private const val NO_CHANGE = 100
        private const val CENTI = 100.0
        private const val TIE_TOLERANCE = 1e-9

        /**
         * Chosen: a change over Bluetooth shows in status within one second; the margin covers the transit of the
         * answer to the write.
         */
        const val STATUS_SETTLE_MILLIS = 1_500L

        /** Chosen: remaining minutes may read one below the request at once, and one more after the pause. */
        const val STARTED_SLACK_MINUTES = 2

        /** Chosen, as upstream's Dana drivers keep one with more than 4 minutes left. */
        const val KEEP_MIN_MINUTES = 5L
    }
}
