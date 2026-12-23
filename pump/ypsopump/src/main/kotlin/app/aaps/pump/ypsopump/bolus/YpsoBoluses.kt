package app.aaps.pump.ypsopump.bolus

import app.aaps.core.data.model.BS
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.driver.CommandStart
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.history.BolusEnd
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.RowKey
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.BolusState
import app.aaps.pump.ypsopump.protocol.FastBolus
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoAmounts
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicReference

sealed interface BolusRefusal {

    data class OutOfRange(val units: Double) : BolusRefusal

    data object NoPump : BolusRefusal

    data object RestartNotAcknowledged : BolusRefusal

    data object PumpStopped : BolusRefusal

    data object NoInsulin : BolusRefusal

    data class AboveLevel(val levelCentiUnits: Long) : BolusRefusal

    /** A second standard bolus could not be told apart from the one delivering. */
    data object BolusRunning : BolusRefusal
}

/** Amounts are centi-units of pump insulin, and what was given is what the bolus's history row says. */
sealed interface BolusOutcome {

    data class Given(val centiUnits: Int) : BolusOutcome

    data class Partly(val givenCentiUnits: Int, val requestedCentiUnits: Int) : BolusOutcome

    /** The pump gave none of it: it refused the write, the write never left, or a whole read found no row for it. */
    data class NotGiven(val reason: String) : BolusOutcome

    data class Stopped(val givenCentiUnits: Int, val requestedCentiUnits: Int) : BolusOutcome

    /** Nothing was sent and nothing stored. */
    data object StoppedBeforeSent : BolusOutcome

    /** The pump may have given any part of it. AAPS counts [requestedCentiUnits] until the pump's history says. */
    data class Unknown(val reason: String, val requestedCentiUnits: Int) : BolusOutcome

    data class Refused(val refusal: BolusRefusal) : BolusOutcome

    /** Nothing was sent. */
    data class NotRead(val reason: String) : BolusOutcome

    /** AAPS took no record of it, so it was not sent. */
    data object NotRecorded : BolusOutcome

    /** Nothing was sent. */
    data object Abandoned : BolusOutcome

    val success: Boolean get() = this is Given || this is Stopped
}

// The bolus is recorded before it is sent, and sent once: this driver never sends a start again. A stop is sent as the
// cancel of the fast block. The cancel gives no insulin but names no bolus, so each one after the first directly
// follows a status read that showed this bolus delivering.
class YpsoBoluses(
    private val driver: YpsoPumpDriver,
    private val records: BolusRecords,
    private val ledger: YpsoHistoryLedger,
    private val readHistory: suspend (serial: String, fastIdle: Boolean?) -> HistoryOutcome,
    private val queueHistoryRead: () -> Unit,
    private val progress: (PumpInsulin) -> Unit,
    private val stopPressed: () -> Boolean,
    private val serial: () -> String?,
    private val aapsLogger: AAPSLogger,
    private val phoneTime: PhoneTime
) {

    private class Run {

        val stopAsked = CompletableDeferred<Unit>()
        val stopped: Boolean get() = stopAsked.isCompleted
    }

    private val running = AtomicReference<Run?>()

    /** Can be called from any thread. */
    fun stop() {
        running.get()?.stopAsked?.complete(Unit)
    }

    suspend fun deliver(units: Double, type: BS.Type): BolusOutcome {
        val run = Run()
        running.set(run)
        try {
            return deliver(units, type, run)
        } finally {
            running.compareAndSet(run, null)
        }
    }

    private suspend fun deliver(units: Double, type: BS.Type, run: Run): BolusOutcome {
        val centiUnits = (YpsoAmounts.bolusCentiUnits(units) as? YpsoEncoding.Ok)?.value
        val body = centiUnits?.let { (YpsoCommands.standardBolus(it) as? YpsoEncoding.Ok)?.value }
        if (centiUnits == null || body == null) return BolusOutcome.Refused(BolusRefusal.OutOfRange(units))
        val pump = serial() ?: return BolusOutcome.Refused(BolusRefusal.NoPump)
        val start = driver.beginCommand() ?: return BolusOutcome.Refused(BolusRefusal.NoPump)
        val status = when (val read = driver.readStatus()) {
            is StatusRead.Read -> read.status
            else               -> return BolusOutcome.NotRead(read.toString())
        }
        val fast = driver.readBolusStatus()?.fast ?: return BolusOutcome.NotRead("bolus status not read")
        if (!driver.isCurrent(start)) return BolusOutcome.Abandoned
        refusal(status, fast, centiUnits)?.let {
            queueHistoryRead()
            return BolusOutcome.Refused(it)
        }
        // The bolus's row is recognised as newer than a row the ledger holds. A pump paired, or its ring renewed, since
        // history was last read has none yet. An earlier bolus still waiting is settled first, so that this one is not
        // taken for it.
        val read = if (ledger.newest(pump) == null || ledger.bolusAttempts.all(pump).isNotEmpty()) readHistory(pump, null) else null
        if (!driver.isCurrent(start)) return BolusOutcome.Abandoned
        val baseline = ledger.newest(pump) ?: return BolusOutcome.NotRead("history: $read")
        val outcome = send(pump, start, body, centiUnits, type, baseline, run)
        aapsLogger.info(LTag.PUMP, "YpsoPump bolus of $centiUnits cU: $outcome")
        return outcome
    }

    private fun refusal(status: SystemStatus, fast: FastBolus, centiUnits: Int): BolusRefusal? {
        val level = (status.reservoir as? Reservoir.Level)?.centiUnits
        return when {
            driver.restartSeen               -> BolusRefusal.RestartNotAcknowledged
            status.mode != PumpMode.RUNNING  -> BolusRefusal.PumpStopped
            level == null || level <= 0      -> BolusRefusal.NoInsulin
            fast.state != BolusState.IDLE    -> BolusRefusal.BolusRunning
            level < centiUnits               -> BolusRefusal.AboveLevel(level)
            else                             -> null
        }
    }

    private suspend fun send(pump: String, start: CommandStart, body: ByteArray, centiUnits: Int, type: BS.Type, baseline: RowKey, run: Run): BolusOutcome {
        // The queue marks the stop before it calls stop(), which can come before this command registered its run.
        if (run.stopped || stopPressed()) return BolusOutcome.StoppedBeforeSent
        val id = records.sending(pump, centiUnits, type, phoneTime.now(), baseline) ?: return BolusOutcome.NotRecorded
        val writtenAt: Long
        val written = try {
            driver.writeCommand(start, YpsoCharacteristic.BOLUS_START_STOP, body)
        } finally {
            writtenAt = phoneTime.elapsed()
            records.written(pump, id, phoneTime.now())
        }
        when (written) {
            EncryptedWrite.Accepted                               -> Unit
            is EncryptedWrite.Unknown, EncryptedWrite.KeyRejected -> return BolusOutcome.Unknown(written.toString(), centiUnits)
            else                                                  -> {
                records.notGiven(pump, id)
                return BolusOutcome.NotGiven(if (written is EncryptedWrite.Refused) "refused with ${written.status.code}" else "not sent: $written")
            }
        }
        val followed = when (val followed = follow(pump, start, id, centiUnits, baseline, writtenAt, run)) {
            is Followed.Ended -> followed
            is Followed.Lost  -> return BolusOutcome.Unknown(followed.reason, centiUnits)
        }
        val history = readHistory(pump, followed.fastIdle)
        if (!driver.isCurrent(start)) return BolusOutcome.Unknown("the driver changed during the bolus", centiUnits)
        val given = when (val end = (history as? HistoryOutcome.Read)?.boluses?.get(id)) {
            is BolusEnd.Bound -> end.centiUnits ?: return BolusOutcome.Unknown("its history row still runs", centiUnits)
            BolusEnd.NotGiven -> return BolusOutcome.NotGiven("its history has no row for it")
            null              -> return BolusOutcome.Unknown("history: $history", centiUnits)
        }
        progress(PumpInsulin(given / CENTI))
        return when {
            given == centiUnits -> BolusOutcome.Given(given)
            run.stopped         -> BolusOutcome.Stopped(given, centiUnits)
            else                -> BolusOutcome.Partly(given, centiUnits)
        }
    }

    private sealed interface Followed {

        class Ended(val fastIdle: Boolean) : Followed

        class Lost(val reason: String) : Followed
    }

    // A block that delivers the amount asked for, under a sequence above [baseline], is this bolus: the sequence is its
    // history row's. The first read follows the write at once, so that even a short bolus is seen. An idle block ends
    // the following only when its read began late enough to show a start.
    private suspend fun follow(pump: String, start: CommandStart, id: Long, centiUnits: Int, baseline: RowKey, writtenAt: Long, run: Run): Followed {
        val until = phoneTime.elapsed() + 2 * centiUnits * MILLIS_PER_CENTI_UNIT + END_MARGIN_MILLIS
        val shows = writtenAt + BolusRecords.START_SHOWS_MILLIS
        var seen: Long? = null
        var wait: Long? = null
        var mayCancel = true
        var cancelledAt: Long? = null
        while (true) {
            wait?.let { rest(run, mayCancel, it.coerceIn(MIN_POLL_MILLIS, POLL_MILLIS)) }
            if (run.stopped && mayCancel) {
                mayCancel = false
                val cancel = driver.writeCommand(start, YpsoCharacteristic.BOLUS_START_STOP, YpsoCommands.cancelBolus(BolusBlock.FAST))
                cancelledAt = phoneTime.elapsed()
                if (cancel is EncryptedWrite.Unknown || cancel == EncryptedWrite.KeyRejected) return Followed.Lost("stop: $cancel")
                if (cancel == EncryptedWrite.Accepted) {
                    wait = MIN_POLL_MILLIS
                    continue
                }
            }
            val readAt = phoneTime.elapsed()
            val fast = driver.readBolusStatus()?.fast
            if (fast == null || !driver.isCurrent(start)) return Followed.Lost("bolus status not read")
            val delivering = fast.state != BolusState.IDLE
            val ours = delivering && (seen?.let { fast.sequence == it } ?: (fast.sequence > baseline.sequence && fast.totalCentiUnits == centiUnits.toLong()))
            if (!ours && seen == null && !delivering && readAt < shows) {
                wait = shows - phoneTime.elapsed()
                continue
            }
            if (!ours) return Followed.Ended(fastIdle = !delivering)
            if (seen == null) {
                seen = fast.sequence
                records.seen(pump, id, fast.sequence)
            }
            mayCancel = cancelledAt == null || phoneTime.elapsed() >= cancelledAt + CANCEL_AGAIN_MILLIS
            progress(PumpInsulin(fast.injectedCentiUnits / CENTI))
            wait = (fast.totalCentiUnits - fast.injectedCentiUnits) * MILLIS_PER_CENTI_UNIT
            if (phoneTime.elapsed() >= until) return Followed.Ended(fastIdle = false)
        }
    }

    private suspend fun rest(run: Run, mayCancel: Boolean, millis: Long) = when {
        !mayCancel -> phoneTime.pause(millis)
        else       -> coroutineScope {
            val pausing = async { phoneTime.pause(millis) }
            select {
                pausing.onAwait { }
                run.stopAsked.onAwait { }
            }
            pausing.cancel()
        }
    }

    companion object {

        private const val CENTI = 100.0

        /** The manual's 0.555 U/s; a pump gave 0.45 to 0.56 U/s. */
        const val MILLIS_PER_CENTI_UNIT = 18L

        /** Chosen: the progress moves about once a second. */
        const val POLL_MILLIS = 1_000L

        /** Chosen: the shortest pause between two reads while a bolus delivers. */
        const val MIN_POLL_MILLIS = 250L

        /**
         * Chosen: the first status read after a cancel that worked still shows the bolus delivering, so one read is no
         * reason to cancel again.
         */
        const val CANCEL_AGAIN_MILLIS = 1_000L

        /** Chosen: added to twice the bolus's time before the command stops following it and reads history. */
        const val END_MARGIN_MILLIS = 10_000L
    }
}
