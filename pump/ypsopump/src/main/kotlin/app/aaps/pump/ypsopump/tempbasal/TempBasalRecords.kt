package app.aaps.pump.ypsopump.tempbasal

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSuspendSync
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.pump.ypsopump.bolus.BolusRecords
import app.aaps.pump.ypsopump.driver.YpsoReading
import app.aaps.pump.ypsopump.history.CompleteRead
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.SystemStatus

// A record follows what the pump reported on the link; the history row later gives it its pump id and exact times.
// While the outcome of a start is unknown, AAPS counts the side with more insulin: one above 100 % as it was sent, one
// below not at all.
class TempBasalRecords(private val pumpSync: PumpSync, private val persistence: PersistenceLayer, private val ledger: YpsoHistoryLedger) {

    private val attempts: TempBasalAttempts get() = ledger.tempBasalAttempts

    /** The temporary id is [at], the phone time of the write. False when AAPS took no record. */
    suspend fun sending(serial: String, percent: Int, minutes: Int, type: PumpSync.TemporaryBasalType, at: Long): Boolean {
        attempts.sending(serial, at, percent, minutes, at)
        if (pumpSync.addTemporaryBasalWithTempId(at, PumpRate(percent.toDouble()), minutes * MINUTE_MILLIS, false, at, type, PumpType.YPSOPUMP, serial)) return true
        attempts.done(serial, at)
        return false
    }

    fun started(serial: String, temporaryId: Long) = attempts.confirmed(serial, temporaryId)

    /**
     * Above 100 % the record stays as sent, until its row binds it or [settleUnknown] removes it. Below, it is
     * withdrawn, and a start the pump did make comes with its row.
     */
    suspend fun unknown(serial: String, temporaryId: Long, percent: Int) {
        if (percent <= NO_CHANGE) withdrawn(serial, temporaryId)
    }

    suspend fun withdrawn(serial: String, temporaryId: Long) {
        pumpSync.invalidateTemporaryBasalWithTempId(temporaryId)
        attempts.done(serial, temporaryId)
    }

    /** A process died during the command, so its outcome is [unknown]. */
    suspend fun interrupted(serial: String) {
        attempts.unsettled(serial).forEach { unknown(serial, it.temporaryId, it.percent) }
    }

    // Removes a record only when [read] proves the pump never made the start: it brought in every row above the newest
    // one seen before the start was sent, and none is, or could be, the start's own row. [startedAt] is when the plugin
    // started, or null: a write from before then, if it went out, went out before.
    suspend fun settleUnknown(serial: String, read: CompleteRead, startedAt: Long?) {
        if (!read.reachedCursor || startedAt == null || read.began < startedAt + BolusRecords.START_SHOWS_MILLIS) return
        for (attempt in attempts.unsettled(serial)) {
            val baseline = ledger.newestSeenBefore(serial, attempt.sentAt) ?: continue
            if (ledger.unboundTempBasalAbove(baseline)) continue
            remove(attempt)
            attempts.done(serial, attempt.temporaryId)
        }
    }

    /** A change of pump keeps a record under its temporary id as its pump id, so it is found by either. */
    private suspend fun remove(attempt: TempBasalAttempt) {
        persistence.getTemporaryBasalsStartingFromTimeToTime(attempt.sentAt, attempt.sentAt, true)
            .filter { it.ids.pumpType == PumpType.YPSOPUMP && it.ids.pumpSerial == attempt.serial && (it.ids.temporaryId == attempt.temporaryId || it.ids.pumpId == attempt.temporaryId) }
            .forEach { pumpSync.invalidateTemporaryBasal(it.id, Sources.Pump, it.timestamp) }
    }

    /**
     * The end lies between [sentAt] and [answeredAt]. The bound that makes AAPS count more insulin than the pump gave
     * is taken: the answer above 100 %, the send below.
     */
    suspend fun stopped(serial: String, sentAt: Long, answeredAt: Long) {
        val running = running(serial) ?: return
        shorten(serial, running, if (running.rate > NO_CHANGE) answeredAt else sentAt)
    }

    // The end is not known, so the bound that makes AAPS count more insulin than the pump gave is taken: above 100 %
    // [readAt], below the last moment the pump was known to run it, which [earlier] can show, or else its start. One
    // that began within [STATUS_LAG_MILLIS] is left: status may not show it yet.
    suspend fun noneAt(serial: String, readAt: Long, earlier: YpsoReading?) {
        val running = running(serial)?.takeIf { it.timestamp < readAt - STATUS_LAG_MILLIS } ?: return
        val end = if (running.rate > NO_CHANGE) readAt else earlier?.takeIf { it.at > running.timestamp && shows(it.status, running.rate) }?.at ?: running.timestamp
        shorten(serial, running, end)
    }

    private fun shows(status: SystemStatus, percent: Double): Boolean =
        status.mode == PumpMode.RUNNING && runs(status) && status.tempBasalPercent.toDouble() == percent

    /** A pump Stop is left out: the history ends that. */
    private suspend fun running(serial: String): PumpSync.PumpState.TemporaryBasal? =
        pumpSync.expectedPumpState().temporaryBasal
            ?.takeIf { it.pumpType == PumpType.YPSOPUMP && it.pumpSerial == serial && it.type != PumpSync.TemporaryBasalType.PUMP_SUSPEND }

    private suspend fun shorten(serial: String, running: PumpSync.PumpState.TemporaryBasal, end: Long) {
        val rate = PumpRate(running.rate)
        val duration = (end - running.timestamp).coerceAtLeast(SHORTEST_MILLIS)
        val pumpId = running.pumpId
        if (pumpId != null) pumpSync.syncTemporaryBasalWithPumpId(running.timestamp, rate, duration, running.isAbsolute, null, pumpId, PumpType.YPSOPUMP, serial)
        else attempts.at(serial, running.timestamp)?.let {
            pumpSync.syncTemporaryBasalWithTempId(running.timestamp, rate, duration, running.isAbsolute, it.temporaryId, null, null, PumpType.YPSOPUMP, serial)
        }
    }

    /** The last settled status read that showed the pump giving nothing. */
    @Volatile private var stoppedAt: Long? = null

    // After an import that left no row waiting, [reading], taken before it, settles what the rows could not. The pump
    // can run a temporary basal that AAPS ended, as AAPS does at a change of pump: the rest is recorded from the
    // reading on. If the newest row has ended, it is of the one the status showed, ended since.
    suspend fun settle(serial: String, reading: YpsoReading, read: CompleteRead) {
        val status = reading.status
        val readAt = reading.at
        val runsOne = reading.delivering && runs(status)
        if (!runsOne) noneAt(serial, readAt, null)
        settleStop(serial, reading, read)
        if (!runsOne) return
        val running = pumpSync.expectedPumpState().temporaryBasal
        if (running != null && running.pumpType == PumpType.YPSOPUMP && running.pumpSerial == serial) return
        if (ledger.newestOfTypes(serial, TEMP_BASAL_ROWS)?.row?.type == TEMP_BASAL_ENDED) return
        val percent = status.tempBasalPercent
        // Status may read a minute less than is left. Above 100 % it is added, so that AAPS counts more insulin than
        // the pump gives.
        val remaining = (status.tempBasalMinutesRemaining + if (percent > NO_CHANGE) 1 else 0) * MINUTE_MILLIS
        if (remaining <= 0) return
        pumpSync.syncTemporaryBasalWithPumpId(readAt, PumpRate(percent.toDouble()), remaining, false, null, readAt, PumpType.YPSOPUMP, serial)
    }

    // The pump writes no row for its own stop. It is taken to begin at the reading that shows it and to end at the last
    // one that did, so that AAPS counts more insulin than the pump gave, not less. A Stop or Run row no scan before the
    // reading held may be newer than it: its own import then stands until the next reading.
    private suspend fun settleStop(serial: String, reading: YpsoReading, read: CompleteRead) {
        if (!reading.delivering) stoppedAt = reading.at
        val seen = ledger.newestSeenBefore(serial, reading.at) ?: return
        if (ledger.nextOfType(seen, STOP_OR_RUN) != null) return
        val running = pumpSync.expectedPumpState().temporaryBasal
        if (!reading.delivering) {
            if (running == null && read.reachedCursor) PumpSuspendSync.started(pumpSync, reading.at, reading.at, PumpType.YPSOPUMP, serial)
        } else if (running?.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND && running.pumpType == PumpType.YPSOPUMP && running.pumpSerial == serial)
            PumpSuspendSync.ended(pumpSync, maxOf(stoppedAt ?: running.timestamp, running.timestamp), reading.at, PumpType.YPSOPUMP, serial)
    }

    companion object {

        private const val MINUTE_MILLIS = 60_000L

        private const val NO_CHANGE = 100
        private const val TEMP_BASAL_ENDED = 10
        private val TEMP_BASAL_ROWS = listOf(9, TEMP_BASAL_ENDED)
        private const val STOP_OR_RUN = 14

        /** The shortest duration AAPS keeps a temporary basal with. */
        private const val SHORTEST_MILLIS = 1L

        /**
         * Chosen: a start shows in status within one second, and its row's whole-second stamp may put the record's
         * start up to a second before it.
         */
        const val STATUS_LAG_MILLIS = 2_000L

        /** The status shows another percent than 100, or minutes remaining. */
        fun runs(status: SystemStatus): Boolean = status.tempBasalPercent != 100L || status.tempBasalMinutesRemaining > 0
    }
}
