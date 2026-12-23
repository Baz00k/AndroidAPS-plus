package app.aaps.pump.ypsopump.history

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.protocol.BolusState
import app.aaps.pump.ypsopump.protocol.BolusStatus
import app.aaps.pump.ypsopump.protocol.HistoryRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/** Each may leave insulin accounting incomplete. */
enum class HistoryProblem {

    GENERATION_CHANGED,

    BOLUS_BELOW_ANCHOR,

    /** A row about insulin cannot be placed in time, so it is not imported. */
    ROW_WITHOUT_TIME,

    UNREADABLE_ROW,

    /** AAPS did not take a bolus row, or a row changed into one of another meaning. */
    ROW_NOT_TAKEN,

    NOT_READ,

    /** History could not be read after the pump restarted. Commands are let through anyway. */
    NOT_READ_AFTER_RESTART
}

interface YpsoHistoryAlerts {

    /** [problems] are all that are current or new. */
    fun accountingIncomplete(problems: Set<HistoryProblem>)

    fun accountingComplete()

    /** [minutes] the pump is ahead of the phone, or behind when negative. */
    fun pumpClockOff(minutes: Long)

    fun pumpClockRight()
}

/** Bound to the driver as it was when the read began. */
interface HistoryPump {

    suspend fun scan(from: ScanFrom): HistoryScan

    /** False once the driver was stopped, the pump forgotten or the key changed since the read began. */
    val current: Boolean

    /** Null, with [block] not run, once the read is no longer current; nothing can forget the pump while it runs. */
    fun <T> whileCurrent(block: () -> T): T?

    val linkUp: Boolean

    fun recorded(newRows: List<HistoryRow>, clock: PumpClockReading, rowsLost: Boolean)

    val restartSeen: Boolean

    /** Of the last status read since the driver started, or null. */
    val statusRebootCounter: Long?

    suspend fun acknowledgeRestart(rebootCounter: Long): Boolean

    suspend fun bolusStatus(): BolusStatus?
}

// A read that imported every row waiting, begun at the phone time [began]. With [reachedCursor] the ledger holds every
// row of its generation above the cursor. [fastIdle] and [slowIdle]: a bolus status read before the scan, on the same
// link, showed no standard bolus, and no square or combination bolus, delivering.
data class CompleteRead(val began: Long, val reachedCursor: Boolean, val fastIdle: Boolean, val slowIdle: Boolean = false)

sealed interface BolusEnd {

    /** [centiUnits] the pump gave, or null while the row still runs. */
    data class Bound(val centiUnits: Int?) : BolusEnd

    /** The read showed the pump gave none of it. */
    data object NotGiven : BolusEnd
}

sealed interface HistoryOutcome {

    /**
     * [complete]: no row the ledger holds is left waiting, which says nothing of rows a backlog left unread. [boluses]
     * is by temporary id.
     */
    data class Read(val imported: Int, val complete: Boolean, val boluses: Map<Long, BolusEnd> = emptyMap()) : HistoryOutcome

    data class NotRead(val reason: String) : HistoryOutcome

    /** The driver was stopped, the pump forgotten or the key changed during the read: nothing more was done. */
    data object Abandoned : HistoryOutcome
}

// A history problem ends in an alert, never in a refused command. The work stops after [IMPORT_MILLIS]; what is left
// waits for the next command. [backlogLeft] runs only when the scan got further than the one before: the ring is
// finite, so reads that follow one another on it come to an end.
class YpsoHistorySync(
    private val ledger: YpsoHistoryLedger,
    private val importer: YpsoHistoryImporter,
    private val alerts: YpsoHistoryAlerts,
    private val aapsLogger: AAPSLogger,
    private val phoneTime: PhoneTime,
    private val afterImport: suspend (serial: String, read: CompleteRead) -> List<Long> = { _, _ -> emptyList() },
    private val holdsStartRecord: suspend (serial: String) -> Boolean = { false },
    private val clockDeferred: (PumpClockReading) -> Boolean = { false },
    private val clockRead: (PumpClockReading) -> Unit = {},
    private val backlogLeft: () -> Unit = {}
) {

    private val lock = Any()
    private val board = ProblemBoard(alerts, phoneTime)
    private var accountedAt: Long? = null
    private var clockOff = false

    fun reset() {
        board.reset()
        synchronized(lock) {
            accountedAt = null
            if (clockOff) alerts.pumpClockRight()
            clockOff = false
        }
    }

    /** [fastIdle], when not null, is what a bolus status read on the same link just before showed. */
    suspend fun read(serial: String, fastIdle: Boolean?, pump: HistoryPump): HistoryOutcome = try {
        val began = phoneTime.now()
        synchronized(lock) { if (accountedAt == null) accountedAt = began }
        readAndImport(serial, pump, began, fastIdle).also { finish(it, pump, began) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        aapsLogger.error(LTag.PUMP, "YpsoPump history read failed", e)
        HistoryOutcome.NotRead("failed: ${e.javaClass.simpleName}").also { finish(it, pump, phoneTime.now()) }
    }

    private suspend fun readAndImport(serial: String, pump: HistoryPump, began: Long, knownFastIdle: Boolean?): HistoryOutcome {
        val statusUnder = pump.statusRebootCounter
        importer.register(serial, began)
        var from = ledger.next(serial)
        // Only for a waiting bolus attempt or start record; a scan from the newest row anchors a generation neither can
        // settle in.
        val attempts = from != ScanFrom.Newest && ledger.bolusAttempts.all(serial).isNotEmpty()
        val startRecord = from != ScanFrom.Newest && holdsStartRecord(serial)
        val status = if (attempts && knownFastIdle == null || startRecord) pump.bolusStatus() else null
        val fastIdle = attempts && (knownFastIdle ?: (status?.fast?.state == BolusState.IDLE))
        val slowIdle = status?.slow?.state == BolusState.IDLE
        var scan = pump.scan(from)
        var scans = 1
        while (scan is HistoryScan.Unsettled && scans < MAX_SCANS) {
            delay(UNSETTLED_PAUSE_MILLIS)
            from = ledger.next(serial)
            scan = pump.scan(from)
            scans++
        }
        if (scan !is HistoryScan.Read) {
            if (scan is HistoryScan.ResumeLost) pump.whileCurrent { ledger.record(serial, from, scan) }
            aapsLogger.info(LTag.PUMP, "YpsoPump history not read: $scan")
            if (pump.current && scan.linkStayedUp && pump.linkUp && pump.restartSeen && statusUnder != null) {
                board.raise(HistoryProblem.NOT_READ_AFTER_RESTART)
                board.flush()
                pump.acknowledgeRestart(statusUnder)
            }
            return if (pump.current) HistoryOutcome.NotRead(scan.toString()) else HistoryOutcome.Abandoned
        }
        val recorded = pump.whileCurrent { ledger.record(serial, from, scan) } ?: return HistoryOutcome.Abandoned
        if (LedgerNote.STALE in recorded.notes) return HistoryOutcome.NotRead("stale scan")
        pump.recorded(recorded.new.map { it.row }, scan.clock, LedgerNote.GENERATION_CHANGED in recorded.notes)
        if (pump.restartSeen && statusUnder != null) pump.acknowledgeRestart(statusUnder)
        checkClock(scan.clock)
        clockRead(scan.clock)
        if (LedgerNote.GENERATION_CHANGED in recorded.notes) board.event(HistoryProblem.GENERATION_CHANGED)
        if (LedgerNote.BOLUS_BELOW_ANCHOR in recorded.notes) board.event(HistoryProblem.BOLUS_BELOW_ANCHOR)
        when {
            LedgerNote.UNREADABLE in recorded.notes -> board.raise(HistoryProblem.UNREADABLE_ROW)
            scan.end is ScanEnd.ReachedCursor       -> board.drop(HistoryProblem.UNREADABLE_ROW)
        }
        val boluses = mutableMapOf<Long, BolusEnd>()
        val (imported, complete) = importWaiting(serial, pump, began, boluses) ?: return HistoryOutcome.Abandoned
        if (complete && pump.current)
            afterImport(serial, CompleteRead(began, scan.end is ScanEnd.ReachedCursor, fastIdle, slowIdle)).forEach { boluses[it] = BolusEnd.NotGiven }
        val left = (scan.end as? ScanEnd.Backlog)?.resume
        if (left != null && left != (from as? ScanFrom.Resume)?.point && pump.current) backlogLeft()
        return HistoryOutcome.Read(imported, complete, boluses)
    }

    /** Null when the read stopped being current. Adds each bolus attempt a row bound to [boluses]. */
    private suspend fun importWaiting(serial: String, pump: HistoryPump, began: Long, boluses: MutableMap<Long, BolusEnd>): Pair<Int, Boolean>? {
        var imported = 0
        val tried = mutableSetOf<RowKey>()
        while (true) {
            val page = pump.whileCurrent { ledger.unhandled(serial, PAGE) } ?: return null
            if (page.isEmpty()) return imported to true
            if (!tried.addAll(page.map { it.key })) return imported to false
            for (row in page) {
                if (phoneTime.now() - began > IMPORT_MILLIS) return imported to false
                val result = importer.import(serial, row, pump::bolusStatus) ?: continue
                result.problem?.let(board::event)
                val marked = pump.whileCurrent { ledger.markHandled(row.key, row.revision, result.handling, result.bound?.temporaryId) } ?: return null
                result.bound?.takeIf { marked }?.let { boluses[it.temporaryId] = BolusEnd.Bound(it.givenCentiUnits) }
                imported++
            }
        }
    }

    private fun finish(outcome: HistoryOutcome, pump: HistoryPump, began: Long) {
        if (outcome == HistoryOutcome.Abandoned || !pump.current) return
        synchronized(lock) {
            if (outcome is HistoryOutcome.Read) {
                accountedAt = phoneTime.now()
                board.drop(HistoryProblem.NOT_READ)
                board.drop(HistoryProblem.NOT_READ_AFTER_RESTART)
            } else if (began - (accountedAt ?: began) > STALE_MILLIS) board.raise(HistoryProblem.NOT_READ)
        }
        board.flush()
    }

    /**
     * A schedule read gives its clock here too, so that one alert stands for the pump clock. A clock that is off while
     * the driver is about to set it is not told, and an alert already shown stays.
     */
    internal fun checkClock(clock: PumpClockReading) {
        val ahead = clockAheadMillis(clock.carriedTo(phoneTime.elapsed()), phoneTime.now(), phoneTime.zone())
        val off = isClockOff(ahead)
        if (off && clockDeferred(clock)) return
        synchronized(lock) {
            if (off && !clockOff) alerts.pumpClockOff(Math.round(ahead / 60_000.0))
            if (!off && clockOff) alerts.pumpClockRight()
            clockOff = off
        }
    }

    /** Ended by something other than a lost link, a rejected key or another restart. */
    private val HistoryScan.linkStayedUp: Boolean
        get() = this is HistoryScan.Unsettled || this is HistoryScan.ResumeLost || this is HistoryScan.ClockNotRead ||
            this is HistoryScan.SelectorNotWritten || this is HistoryScan.NotRead

    internal companion object {

        /** Chosen: scans per command while the ring moves under them. */
        const val MAX_SCANS = 3
        const val UNSETTLED_PAUSE_MILLIS = 2_000L

        /** Chosen: rows handled per page; a command goes on page by page until [IMPORT_MILLIS]. */
        const val PAGE = 50
        const val IMPORT_MILLIS = 60_000L

        /** Chosen: how long history may go unread before the user is told. */
        const val STALE_MILLIS = 30 * 60_000L

        /** Chosen, as the legacy driver's alert: a few minutes is what "off" means to the user. */
        const val CLOCK_OFF_MILLIS = 5 * 60_000L

        /** Behind when negative. */
        fun clockAheadMillis(pumpWallClock: LocalDateTime, phoneMillis: Long, zone: ZoneId): Long =
            Duration.between(LocalDateTime.ofInstant(Instant.ofEpochMilli(phoneMillis), zone), pumpWallClock).toMillis()

        fun isClockOff(aheadMillis: Long): Boolean = abs(aheadMillis) > CLOCK_OFF_MILLIS
    }
}

/**
 * A problem that can go is [raise]d and [drop]ped; one that cannot is an [event], named on the alert for
 * [EVENT_LISTED_MILLIS].
 */
internal class ProblemBoard(private val alerts: YpsoHistoryAlerts, private val phoneTime: PhoneTime) {

    private val active = mutableSetOf<HistoryProblem>()
    private val events = mutableMapOf<HistoryProblem, Long>()
    private var fresh = false
    private var shown = false

    @Synchronized fun raise(problem: HistoryProblem) {
        if (active.add(problem)) fresh = true
    }

    @Synchronized fun drop(problem: HistoryProblem) {
        active.remove(problem)
    }

    @Synchronized fun isActive(problem: HistoryProblem): Boolean = problem in active

    @Synchronized fun event(problem: HistoryProblem) {
        events[problem] = phoneTime.now()
        fresh = true
    }

    @Synchronized fun flush() {
        events.values.removeAll { phoneTime.now() - it > EVENT_LISTED_MILLIS }
        if (fresh) {
            alerts.accountingIncomplete(active + events.keys)
            shown = true
        } else if (shown && active.isEmpty() && events.isEmpty()) {
            alerts.accountingComplete()
            shown = false
        }
        fresh = false
    }

    @Synchronized fun reset() {
        active.clear()
        events.clear()
        fresh = false
        if (shown) alerts.accountingComplete()
        shown = false
    }

    private companion object {

        /** Chosen: a problem that cannot go stays on the alert for a day, unless the user dismisses it. */
        const val EVENT_LISTED_MILLIS = 24 * 3_600_000L
    }
}
