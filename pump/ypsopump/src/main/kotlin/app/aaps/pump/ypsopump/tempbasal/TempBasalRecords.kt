package app.aaps.pump.ypsopump.tempbasal

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.protocol.HistoryEvent
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoHistory

/**
 * AAPS's records of this pump's temporary basals, as the driver's commands and status reads find them. A record follows
 * what the pump reported on the link, never what was asked; the history row later gives it its pump id and its exact
 * times.
 */
class TempBasalRecords(private val pumpSync: PumpSync, private val ledger: YpsoHistoryLedger) {

    private val attempts: TempBasalAttempts get() = ledger.tempBasalAttempts

    /** Recorded before the write goes out, under a temporary id that is the phone time it was sent at. */
    suspend fun sending(serial: String, percent: Int, minutes: Int, type: PumpSync.TemporaryBasalType, at: Long): Long {
        attempts.sending(serial, at, percent, minutes, at)
        pumpSync.addTemporaryBasalWithTempId(at, PumpRate(percent.toDouble()), minutes * MINUTE_MILLIS, false, at, type, PumpType.YPSOPUMP, serial)
        return at
    }

    /** The pump runs it, as a status read on the same link showed. */
    fun started(serial: String, temporaryId: Long) = attempts.confirmed(serial, temporaryId)

    /** The pump did not start it, or may not have: AAPS does not count it. A start the pump did make comes with its row. */
    suspend fun withdrawn(serial: String, temporaryId: Long) {
        pumpSync.invalidateTemporaryBasalWithTempId(temporaryId)
        attempts.done(serial, temporaryId)
    }

    /** What a process that died during a command left unsettled is withdrawn. */
    suspend fun withdrawUnsettled(serial: String) {
        attempts.unsettled(serial).forEach { withdrawn(serial, it.temporaryId) }
    }

    /**
     * The pump runs no temporary basal from [at] on: the one AAPS has of this pump running then, begun before
     * [startedBefore], ends at [at]. A stop of the pump is the history's to end.
     */
    suspend fun endedAt(serial: String, at: Long, startedBefore: Long = at) {
        val running = pumpSync.expectedPumpState().temporaryBasal ?: return
        if (running.pumpType != PumpType.YPSOPUMP || running.pumpSerial != serial || running.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND) return
        if (running.timestamp >= minOf(at, startedBefore) || running.end <= at) return
        val rate = PumpRate(running.rate)
        val duration = at - running.timestamp
        val pumpId = running.pumpId
        if (pumpId != null) pumpSync.syncTemporaryBasalWithPumpId(running.timestamp, rate, duration, running.isAbsolute, null, pumpId, PumpType.YPSOPUMP, serial)
        else attempts.at(serial, running.timestamp)?.let {
            pumpSync.syncTemporaryBasalWithTempId(running.timestamp, rate, duration, running.isAbsolute, it.temporaryId, null, null, PumpType.YPSOPUMP, serial)
        }
    }

    /**
     * After an import that left no row waiting, the status read at [readAt] settles what its rows could not:
     * - no temporary basal ran then, so one AAPS still has from more than [STATUS_SETTLE_MARGIN_MILLIS] before ends then;
     * - one ran, its row is imported and still runs by its own times, and AAPS has none: AAPS ended it, as it does at a
     *   change of pump, and the rest is recorded from [readAt] under the read's phone time as its id.
     */
    suspend fun settle(serial: String, status: SystemStatus, readAt: Long, now: Long) {
        if (status.mode != PumpMode.RUNNING || !runs(status)) {
            endedAt(serial, readAt, startedBefore = readAt - STATUS_SETTLE_MARGIN_MILLIS)
            return
        }
        val running = pumpSync.expectedPumpState().temporaryBasal
        if (running != null && running.pumpType == PumpType.YPSOPUMP && running.pumpSerial == serial) return
        val row = ledger.newestOfType(serial, TEMP_BASAL_STARTED) ?: return
        val started = (YpsoHistory.classify(row.row) as? YpsoDecoding.Ok)?.value as? HistoryEvent.TempBasalStarted ?: return
        val rowTime = row.time ?: return
        if (row.importedType == null) return
        val remaining = status.tempBasalMinutesRemaining * MINUTE_MILLIS
        if (remaining <= 0 || rowTime + started.requestedMinutes * MINUTE_MILLIS <= readAt || readAt + remaining <= now) return
        pumpSync.syncTemporaryBasalWithPumpId(readAt, PumpRate(started.percent.toDouble()), remaining, false, null, readAt, PumpType.YPSOPUMP, serial)
    }

    companion object {

        private const val MINUTE_MILLIS = 60_000L
        private const val TEMP_BASAL_STARTED = 9

        /**
         * Chosen: a record that began this close before a status read that shows no temporary basal may be one the
         * status did not show yet; the document gives "within one second" for a start over Bluetooth.
         */
        const val STATUS_SETTLE_MARGIN_MILLIS = 60_000L

        /** The pump runs a temporary basal: its status shows another percent than 100, or minutes remaining. */
        fun runs(status: SystemStatus): Boolean = status.tempBasalPercent != 100L || status.tempBasalMinutesRemaining > 0
    }
}
