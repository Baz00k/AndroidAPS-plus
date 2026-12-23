package app.aaps.pump.ypsopump.bolus

import app.aaps.core.data.model.BS
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.pump.ypsopump.history.CompleteRead
import app.aaps.pump.ypsopump.history.RowKey
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger

/**
 * A record counts the requested amount from before the write until the bolus's history row gives what was delivered, or
 * until a read proves the pump gave none.
 */
class BolusRecords(private val pumpSync: PumpSync, private val ledger: YpsoHistoryLedger) {

    private val attempts: BolusAttempts get() = ledger.bolusAttempts

    // The temporary id is [at], the phone time of the write. The bolus's row can only be newer than [baseline]. Null
    // when an attempt already waits under that id or AAPS took no record: then nothing may be sent.
    suspend fun sending(serial: String, centiUnits: Int, type: BS.Type, at: Long, baseline: RowKey): Long? {
        if (!attempts.sending(serial, at, centiUnits, baseline)) return null
        if (pumpSync.addBolusWithTempId(at, PumpInsulin(centiUnits / CENTI), at, type, PumpType.YPSOPUMP, serial)) return at
        attempts.done(serial, at)
        return null
    }

    /** Whatever the pump's answer was; [at] is taken after the write returned. */
    fun written(serial: String, temporaryId: Long, at: Long) = attempts.written(serial, temporaryId, at)

    /** A write an attempt left unmarked, if it went out, went out before this start. */
    fun started(serial: String, at: Long) = attempts.unwrittenWritten(serial, at)

    /** A bolus status read on the same link showed the bolus delivering under [sequence], its row's. */
    fun seen(serial: String, temporaryId: Long, sequence: Long) = attempts.seen(serial, temporaryId, sequence)

    /** The record keeps its time and counts 0 U. */
    suspend fun notGiven(serial: String, temporaryId: Long) {
        pumpSync.syncBolusWithTempId(temporaryId, PumpInsulin(0.0), temporaryId, null, null, PumpType.YPSOPUMP, serial)
        attempts.done(serial, temporaryId)
    }

    // 0 U needs proof. The bolus status read long enough after the write showed no standard bolus, so any bolus of it
    // had ended and its row was final. The scan then read every row above the baseline, in the same generation, and
    // none of them was this bolus or a bolus row AAPS could not take. A bolus once seen delivering is never set to 0 U.
    suspend fun settle(serial: String, read: CompleteRead): List<Long> {
        if (!read.fastIdle || !read.reachedCursor) return emptyList()
        val generation = ledger.newest(serial)?.generation ?: return emptyList()
        val settled = mutableListOf<Long>()
        for (attempt in attempts.all(serial)) {
            val written = attempt.writtenAt ?: continue
            if (attempt.sequence == null && attempt.baseline.generation == generation && read.began >= written + START_SHOWS_MILLIS && !ledger.uncountedBolusAbove(attempt.baseline)) {
                notGiven(serial, attempt.temporaryId)
                settled += attempt.temporaryId
            }
        }
        return settled
    }

    companion object {

        private const val CENTI = 100.0

        // Chosen: in every run the first bolus status read after the write's answer showed the start, but none was read
        // sooner than about 0.55 s after it. The margin covers the answer's transit.
        const val START_SHOWS_MILLIS = 1_500L
    }
}
