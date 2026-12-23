package app.aaps.pump.ypsopump.bolus

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.BolusState
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SlowBolus
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoAmounts
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import kotlinx.coroutines.CancellationException

sealed interface ExtendedRefusal {

    data class OutOfRange(val units: Double, val minutes: Int) : ExtendedRefusal

    data object NoPump : ExtendedRefusal

    data object RestartNotAcknowledged : ExtendedRefusal

    data object PumpStopped : ExtendedRefusal

    data object NoInsulin : ExtendedRefusal

    data class AboveLevel(val levelCentiUnits: Long) : ExtendedRefusal

    /** A square or combination bolus runs: the pump has one slow block for both. */
    data object SlowBolusRunning : ExtendedRefusal

    /** AAPS counts an extended bolus now, of any pump. */
    data object AapsCountsOne : ExtendedRefusal
}

/** Amounts are centi-units of pump insulin. */
sealed interface ExtendedStartOutcome {

    /** The pump accepted the write, which does not say what it gives: its history does. */
    data object Started : ExtendedStartOutcome

    /** The pump refused the write, or it never went out: the pump gives nothing, and AAPS counts nothing for it. */
    data class NotStarted(val reason: String) : ExtendedStartOutcome

    /** The pump may run it. AAPS counts [centiUnits] over [minutes] until the pump's history settles it. */
    data class StartUnknown(val reason: String, val centiUnits: Int, val minutes: Int) : ExtendedStartOutcome

    data class Refused(val refusal: ExtendedRefusal) : ExtendedStartOutcome

    /** AAPS took no record of it, so it was not sent. */
    data object NotRecorded : ExtendedStartOutcome

    /** Nothing was sent. */
    data class NotRead(val reason: String) : ExtendedStartOutcome

    /** Nothing was sent. */
    data object Abandoned : ExtendedStartOutcome

    val success: Boolean get() = this is Started
}

/** [holdsRunning]: AAPS still counts one as running after the command's history read. */
sealed interface ExtendedCancelOutcome {

    data class Stopped(val holdsRunning: Boolean) : ExtendedCancelOutcome

    /** Nothing was sent. */
    data class NothingRunning(val holdsRunning: Boolean) : ExtendedCancelOutcome

    /** The pump refused the cancel, or it never went out: what ran still runs. */
    data class NotStopped(val reason: String) : ExtendedCancelOutcome

    /** The cancel may have gone out and may have stopped it. */
    data class StopUnknown(val reason: String) : ExtendedCancelOutcome

    /** Nothing was sent. */
    data class NotRead(val reason: String) : ExtendedCancelOutcome

    /** Nothing was sent. */
    data object Abandoned : ExtendedCancelOutcome

    val success: Boolean get() = this is Stopped || this is NothingRunning
}

// A start is recorded in AAPS before it is sent, once, and the pump's history settles that record. A cancel stops any
// square or combination bolus, whoever started it, as it names no bolus. AAPS's records of what the pump gave change
// only from its history.
class YpsoExtendedBoluses(
    private val driver: YpsoPumpDriver,
    private val records: ExtendedRecords,
    private val ledger: YpsoHistoryLedger,
    private val readHistory: suspend (serial: String) -> HistoryOutcome,
    private val holdsRunning: suspend (serial: String) -> Boolean,
    private val countsOne: suspend () -> Boolean,
    private val serial: () -> String?,
    private val aapsLogger: AAPSLogger,
    private val phoneTime: PhoneTime
) {

    suspend fun start(units: Double, minutes: Int): ExtendedStartOutcome {
        val centiUnits = (YpsoAmounts.bolusCentiUnits(units) as? YpsoEncoding.Ok)?.value
        val body = centiUnits?.let { (YpsoCommands.extendedBolus(it, minutes) as? YpsoEncoding.Ok)?.value }
        if (centiUnits == null || body == null) return ExtendedStartOutcome.Refused(ExtendedRefusal.OutOfRange(units, minutes))
        val pump = serial() ?: return ExtendedStartOutcome.Refused(ExtendedRefusal.NoPump)
        val start = driver.beginCommand() ?: return ExtendedStartOutcome.Refused(ExtendedRefusal.NoPump)
        val status = when (val read = driver.readStatus()) {
            is StatusRead.Read -> read.status
            else               -> return ExtendedStartOutcome.NotRead(read.toString())
        }
        val slow = driver.readBolusStatus()?.slow ?: return ExtendedStartOutcome.NotRead("bolus status not read")
        if (!driver.isCurrent(start)) return ExtendedStartOutcome.Abandoned
        refusal(status, slow, centiUnits)?.let { return ExtendedStartOutcome.Refused(it) }
        // The start record is settled against a row the ledger saw before it. A pump paired, or its ring renewed, since
        // history was last read has none yet.
        if (ledger.newest(pump) == null) {
            val read = readHistory(pump)
            if (!driver.isCurrent(start)) return ExtendedStartOutcome.Abandoned
            if (ledger.newest(pump) == null) return ExtendedStartOutcome.NotRead("history: $read")
        }
        val sentAt = phoneTime.now()
        if (!records.write(pump, centiUnits, minutes, sentAt)) return ExtendedStartOutcome.NotRecorded
        val written = try {
            driver.writeCommand(start, YpsoCharacteristic.BOLUS_START_STOP, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            EncryptedWrite.Unknown("failed: ${e.javaClass.simpleName}")
        } finally {
            // Every later read in this process then scans after a started bolus's row is written.
            phoneTime.pause(BolusRecords.START_SHOWS_MILLIS)
        }
        val outcome = when (written) {
            EncryptedWrite.Accepted                               -> ExtendedStartOutcome.Started
            is EncryptedWrite.Unknown, EncryptedWrite.KeyRejected -> ExtendedStartOutcome.StartUnknown(written.toString(), centiUnits, minutes)
            else                                                  -> {
                records.remove(pump, sentAt)
                ExtendedStartOutcome.NotStarted(if (written is EncryptedWrite.Refused) "refused with ${written.status.code}" else "not sent: $written")
            }
        }
        aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus of $centiUnits cU over $minutes min: $outcome")
        return outcome
    }

    private suspend fun refusal(status: SystemStatus, slow: SlowBolus, centiUnits: Int): ExtendedRefusal? {
        val level = (status.reservoir as? Reservoir.Level)?.centiUnits
        return when {
            driver.restartSeen              -> ExtendedRefusal.RestartNotAcknowledged
            status.mode != PumpMode.RUNNING -> ExtendedRefusal.PumpStopped
            level == null || level <= 0     -> ExtendedRefusal.NoInsulin
            slow.state != BolusState.IDLE   -> ExtendedRefusal.SlowBolusRunning
            level < centiUnits              -> ExtendedRefusal.AboveLevel(level)
            countsOne()                     -> ExtendedRefusal.AapsCountsOne
            else                            -> null
        }
    }

    suspend fun cancel(): ExtendedCancelOutcome {
        val pump = serial() ?: return ExtendedCancelOutcome.Abandoned
        val start = driver.beginCommand() ?: return ExtendedCancelOutcome.Abandoned
        // What the pump answers to a cancel of an idle slow block is not known, and an unknown answer closes the link.
        val slow = driver.readBolusStatus()?.slow ?: return ExtendedCancelOutcome.NotRead("bolus status not read")
        // A status and a history read acknowledge a restart; until then no command goes out.
        val restartRead = if (driver.restartSeen) {
            driver.readStatus()
            readHistory(pump)
        } else null
        if (!driver.isCurrent(start)) return ExtendedCancelOutcome.Abandoned
        if (slow.state == BolusState.IDLE) {
            if (restartRead == null) readHistory(pump)
            return ExtendedCancelOutcome.NothingRunning(holdsRunning(pump)).also { aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus cancel: $it") }
        }
        val written = driver.writeCommand(start, YpsoCharacteristic.BOLUS_START_STOP, YpsoCommands.cancelBolus(BolusBlock.SLOW))
        val outcome = when (written) {
            EncryptedWrite.Accepted                               -> {
                phoneTime.pause(BolusRecords.START_SHOWS_MILLIS)
                readHistory(pump)
                ExtendedCancelOutcome.Stopped(holdsRunning(pump))
            }

            is EncryptedWrite.Unknown, EncryptedWrite.KeyRejected -> ExtendedCancelOutcome.StopUnknown(written.toString())
            is EncryptedWrite.Refused                             -> ExtendedCancelOutcome.NotStopped("refused with ${written.status.code}")
            else                                                  -> ExtendedCancelOutcome.NotStopped("not sent: $written")
        }
        aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus cancel of block ${slow.sequence}: $outcome")
        return outcome
    }
}
