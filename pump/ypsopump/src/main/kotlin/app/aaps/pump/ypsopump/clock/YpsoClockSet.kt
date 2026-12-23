package app.aaps.pump.ypsopump.clock

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.BolusState
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoClock
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

enum class ClockPart { TIME, DATE }

/** Why a clock set was not sent. Nothing went to the pump. */
sealed interface ClockRefusal {

    /** No pump, no usable key, or the driver is stopped. */
    data object NoPump : ClockRefusal

    /** The pump restarted and its history has not been read since: the link sends no command then. */
    data object RestartNotAcknowledged : ClockRefusal

    /** A bolus runs on [block]. */
    data class BolusRunning(val block: BolusBlock) : ClockRefusal

    /** The phone's [date] lies outside the years the driver reads from the pump. */
    data class OutOfRange(val date: LocalDate) : ClockRefusal
}

/** How a set of the pump's clock to the phone's ended. A clock write delivers no insulin. */
sealed interface ClockSetOutcome {

    /**
     * The pump accepted the write of [written]. [pumpBefore]: its clock just before; [pumpAfter]: its clock as the
     * history read after the write gave it, null when that read gave none.
     */
    data class Set(val pumpBefore: LocalDateTime?, val pumpAfter: LocalDateTime?, val written: LocalDateTime) : ClockSetOutcome

    data class Refused(val refusal: ClockRefusal) : ClockSetOutcome

    /** History or bolus status could not be read; nothing was sent. */
    data class NotRead(val reason: String) : ClockSetOutcome

    /** The pump refused the write, or it never went out: the clock is as it was. */
    data class NotSet(val reason: String) : ClockSetOutcome

    /** The write may have gone out and may have set the clock. */
    data class Unknown(val reason: String) : ClockSetOutcome

    /** The driver changed during the command: nothing more was done. */
    data object Abandoned : ClockSetOutcome

    /** An automatic set that its own read, or the phone's clock at the write, no longer called for; nothing was sent. */
    data object NotDue : ClockSetOutcome

    val success: Boolean get() = this is Set
}

/**
 * Sets the pump's time or its date to the phone's, run by the command queue on a link it opened. History is read
 * before the write, so the rows written before it are placed by a reading taken before it. Once the pump's clock may
 * have moved, the driver holds no clock reading until a read gives a new one.
 */
class YpsoClockSet(
    private val driver: YpsoPumpDriver,
    private val readHistory: suspend (serial: String) -> HistoryOutcome,
    private val serial: () -> String?,
    private val aapsLogger: AAPSLogger,
    private val phoneTime: PhoneTime
) {

    suspend fun set(part: ClockPart): ClockSetOutcome = run(part, null).also { aapsLogger.info(LTag.PUMP, "YpsoPump clock set of the $part: $it") }

    /**
     * The pump's time, never its date, set to the phone's while [DstStep] is due on the reading this command's own read
     * gives and again at the write, and while [attempts] allows another write for the transition.
     */
    suspend fun followDst(attempts: DstAttempts): ClockSetOutcome =
        run(ClockPart.TIME, attempts).also { aapsLogger.info(LTag.PUMP, "YpsoPump clock set after a change of the phone's local time: $it") }

    private suspend fun run(part: ClockPart, dst: DstAttempts?): ClockSetOutcome {
        val pump = serial() ?: return ClockSetOutcome.Refused(ClockRefusal.NoPump)
        val start = driver.beginCommand() ?: return ClockSetOutcome.Refused(ClockRefusal.NoPump)
        if (part == ClockPart.DATE) phoneClock(phoneTime.now()).toLocalDate().takeIf { it.year !in YpsoLimits.PUMP_YEARS }?.let { return ClockSetOutcome.Refused(ClockRefusal.OutOfRange(it)) }
        val transition = dst?.let { dueAt(phoneTime.now()) ?: return ClockSetOutcome.NotDue }
        fun withheld(outcome: ClockSetOutcome): ClockSetOutcome {
            if (dst != null && transition != null) dst.withheld(transition)
            return outcome
        }
        val read = readHistory(pump)
        if (!driver.isCurrent(start)) return ClockSetOutcome.Abandoned
        if (read !is HistoryOutcome.Read) return withheld(ClockSetOutcome.NotRead("history: $read"))
        if (dst != null && dueAt(phoneTime.now()) != transition) return ClockSetOutcome.NotDue
        if (driver.restartSeen) return withheld(ClockSetOutcome.Refused(ClockRefusal.RestartNotAcknowledged))
        val bolus = driver.readBolusStatus()
        if (!driver.isCurrent(start)) return ClockSetOutcome.Abandoned
        if (bolus == null) return withheld(ClockSetOutcome.NotRead("bolus status not read"))
        if (bolus.fast.state != BolusState.IDLE) return withheld(ClockSetOutcome.Refused(ClockRefusal.BolusRunning(BolusBlock.FAST)))
        if (bolus.slow.state != BolusState.IDLE) return withheld(ClockSetOutcome.Refused(ClockRefusal.BolusRunning(BolusBlock.SLOW)))
        val snapshot = phoneTime.now()
        if (dst != null && transition != null && (dueAt(snapshot) != transition || !dst.take(transition))) return ClockSetOutcome.NotDue
        val phone = phoneClock(snapshot)
        val (characteristic, encoded) = when (part) {
            ClockPart.TIME -> YpsoCharacteristic.SYSTEM_TIME to YpsoClock.encodeTime(phone.toLocalTime())
            ClockPart.DATE -> YpsoCharacteristic.SYSTEM_DATE to YpsoClock.encodeDate(phone.toLocalDate())
        }
        val body = when (encoded) {
            is YpsoEncoding.Ok      -> encoded.value
            is YpsoEncoding.Refused -> return ClockSetOutcome.Refused(ClockRefusal.OutOfRange(phone.toLocalDate()))
        }
        val before = driver.basal.pumpWallClock()
        val written = try {
            driver.writeCommand(start, characteristic, body)
        } catch (e: Exception) {
            driver.basal.clockChanged()
            if (e is CancellationException) throw e
            aapsLogger.error(LTag.PUMP, "YpsoPump clock write failed", e)
            return ClockSetOutcome.Unknown("failed: ${e.javaClass.simpleName}")
        }
        return when (written) {
            EncryptedWrite.Accepted                               -> {
                driver.basal.clockChanged()
                readHistory(pump)
                if (!driver.isCurrent(start)) ClockSetOutcome.Abandoned else ClockSetOutcome.Set(before, driver.basal.pumpWallClock(), phone)
            }

            is EncryptedWrite.Unknown, EncryptedWrite.KeyRejected -> {
                driver.basal.clockChanged()
                ClockSetOutcome.Unknown(written.toString())
            }

            is EncryptedWrite.Refused                             -> ClockSetOutcome.NotSet("refused with ${written.status.code}")
            else                                                  -> ClockSetOutcome.NotSet("not sent: $written")
        }
    }

    private fun dueAt(phoneMillis: Long): Instant? =
        driver.basal.pumpWallClock()?.let { (DstStep.of(it, phoneMillis, phoneTime.zone()) as? DstStep.Due)?.transition }

    private fun phoneClock(millis: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), phoneTime.zone())
}
