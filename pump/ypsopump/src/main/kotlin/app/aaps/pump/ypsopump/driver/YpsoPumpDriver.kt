package app.aaps.pump.ypsopump.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.basal.YpsoBasal
import app.aaps.pump.ypsopump.basal.YpsoScheduleReader
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.HistoryPump
import app.aaps.pump.ypsopump.history.HistoryScan
import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.history.ScanFrom
import app.aaps.pump.ypsopump.history.ScanLimits
import app.aaps.pump.ypsopump.history.YpsoHistoryScanner
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.link.EncryptedRead
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.LinkOpen
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.link.YpsoLink
import app.aaps.pump.ypsopump.protocol.BolusStatus
import app.aaps.pump.ypsopump.protocol.FirmwareVersion
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoStatus
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.YpsoSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.CoroutineContext

interface YpsoAlerts {

    fun keyRejected()

    fun bondLost()

    fun unsupported()

    fun notReachedOnRemoval()

    fun cartridgeEmpty()

    /** The pump may stop taking the key at [endsAt]. */
    fun keyEndingSoon(createdAt: Long, endsAt: Long)

    /** The day the user set has come, and the key's date is not known or its 28 days are over. */
    fun keyReminderDayCame()

    /** Takes back either reminder of the key. */
    fun keyEndingSoonWithdrawn()
}

class YpsoReading(val status: SystemStatus, val at: Long) {

    /** The pump gives no insulin in Stop, at 0 U, nor while it does not know its insulin level. */
    val delivering: Boolean get() = status.mode == PumpMode.RUNNING && (status.reservoir as? Reservoir.Level)?.let { it.centiUnits > 0 } == true

    val cartridgeEmpty: Boolean get() = status.reservoir == Reservoir.Level(0)
}

enum class YpsoProblem { BOND_LOST, KEY_REJECTED, UNSUPPORTED }

sealed interface KeyOffer {

    data object Pending : KeyOffer

    data object NoPump : KeyOffer

    /** Only a different key clears a rejection. */
    data object RejectedKey : KeyOffer

    data object AlreadyInstalled : KeyOffer
}

/** Holds nothing it did not load from storage or read from the pump since [start]. */
class YpsoPumpDriver(
    transport: YpsoBleTransport,
    private val session: YpsoSession,
    private val alerts: YpsoAlerts,
    private val aapsLogger: AAPSLogger,
    private val connectContext: CoroutineContext,
    private val phoneTime: PhoneTime,
    scanLimits: ScanLimits = ScanLimits()
) {

    private val link = YpsoLink(transport, session, aapsLogger, phoneTime)
    private val scanner = YpsoHistoryScanner(link, session, phoneTime, scanLimits)
    private val scheduleReader = YpsoScheduleReader(link, session, phoneTime)

    val basal = YpsoBasal({ session.rebootCounter }, phoneTime)

    // Guards address, pendingKey, offers, connecting, connectScope, forgets, keyReminded and every change of reading
    // and problem: they are used from the UI thread, the command queue's thread and the connect scope.
    private val lock = Any()
    private var connectScope: CoroutineScope? = null
    private var connecting: Job? = null
    private var pendingKey: ByteArray? = null
    private var pendingCreatedAt: Long? = null
    private var keyReminded = false
    private val pumpAddress = MutableStateFlow<String?>(null)
    private var forgets = 0
    private var offers = 0L
    private var statusRebootCounter: Long? = null

    val address: String? get() = pumpAddress.value

    val paired: StateFlow<String?> = pumpAddress.asStateFlow()

    private val _firmware = MutableStateFlow<FirmwareVersion?>(null)

    val firmware: StateFlow<FirmwareVersion?> = _firmware.asStateFlow()

    private val _reading = MutableStateFlow<YpsoReading?>(null)
    val reading: StateFlow<YpsoReading?> = _reading.asStateFlow()

    private val _problem = MutableStateFlow<YpsoProblem?>(null)
    val problem: StateFlow<YpsoProblem?> = _problem.asStateFlow()

    fun start(pumpAddress: String?): Unit = synchronized(lock) {
        stop()
        val pump = pumpAddress?.takeIf { it.isNotEmpty() } ?: return
        connectScope = CoroutineScope(SupervisorJob() + connectContext)
        session.load(pump)
        if (session.keyRejected) _problem.value = YpsoProblem.KEY_REJECTED
        this.pumpAddress.value = pump
    }

    fun stop() = synchronized(lock) {
        connectScope?.cancel()
        connectScope = null
        connecting = null
        link.close()
        session.forget()
        dropOfferedKey()
        pumpAddress.value = null
        statusRebootCounter = null
        basal.reset()
        _firmware.value = null
        _reading.value = null
        _problem.value = null
    }

    /** A pump that rejected its key is not configured: nothing is tried until a different key is verified. */
    val isConfigured: Boolean get() = synchronized(lock) { pumpAddress.value != null && (pendingKey != null || hasKey) }

    val hasKey: Boolean get() = session.hasKey && !session.keyRejected

    val isConnected: Boolean get() = link.isReady

    val isConnecting: Boolean get() = synchronized(lock) { connecting?.isActive == true }

    fun connect(): Unit = synchronized(lock) {
        val target = pumpAddress.value ?: return
        val scope = connectScope ?: return
        if (!isConfigured || link.isReady || isConnecting) return
        val offer = offers
        connecting = scope.launch {
            val result = link.open(target)
            synchronized(lock) { if (connectScope === scope) opened(result, offer) }
        }
    }

    private fun opened(result: LinkOpen, offer: Long) {
        when (result) {
            is LinkOpen.Ready       -> {
                _firmware.value = result.firmware
                if (_problem.value != YpsoProblem.KEY_REJECTED) _problem.value = null
            }

            LinkOpen.NotBonded      -> raise(YpsoProblem.BOND_LOST) { alerts.bondLost() }
            LinkOpen.KeyRejected    -> {
                if (offers == offer) dropOfferedKey()
                keyRejected()
            }

            is LinkOpen.Unsupported -> raise(YpsoProblem.UNSUPPORTED) { alerts.unsupported() }
            is LinkOpen.Failed      -> Unit
        }
    }

    private inline fun raise(problem: YpsoProblem, alert: () -> Unit) = synchronized(lock) {
        if (_problem.value != problem) alert()
        _problem.value = problem
    }

    fun disconnect() {
        synchronized(lock) {
            connecting?.cancel()
            connecting = null
        }
        link.close()
    }

    private fun keyRejected() {
        raise(YpsoProblem.KEY_REJECTED) { alerts.keyRejected() }
        withdrawKeyReminder()
    }

    val keyCreatedAt: Long? get() = session.keyCreatedAt

    val keyReminderDay: LocalDate? get() = session.keyReminderDay

    val keyReminderAt: Long? get() = YpsoKeyAge.reminderAt(session.keyCreatedAt, session.keyReminderDay, phoneTime.zone())

    /** Null goes back to the day that follows from the key's date. False when nothing was stored. */
    fun setKeyReminderDay(day: LocalDate?): Boolean = synchronized(lock) {
        if (!hasKey) return false
        if (day == session.keyReminderDay) return true
        if (!session.setKeyReminderDay(day)) return false
        withdrawKeyReminder()
        true
    }

    /** Reminds once, until the key is replaced or rejected, its reminder set to another day, or the pump forgotten. */
    fun remindOfKeyAge(): Unit = synchronized(lock) {
        if (keyReminded || connectScope == null || !hasKey) return
        val now = phoneTime.now()
        if (now < (keyReminderAt ?: return)) return
        keyReminded = true
        val createdAt = session.keyCreatedAt
        if (createdAt == null || (session.keyReminderDay != null && now >= YpsoKeyAge.endsAt(createdAt))) alerts.keyReminderDayCame()
        else alerts.keyEndingSoon(createdAt, YpsoKeyAge.endsAt(createdAt))
    }

    private fun withdrawKeyReminder(): Unit = synchronized(lock) {
        if (!keyReminded) return
        keyReminded = false
        alerts.keyEndingSoonWithdrawn()
    }

    /** A reading that ends after a [stop] is not kept: it may be of a pump forgotten since. */
    suspend fun readStatus(): StatusRead {
        val started = synchronized(lock) { connectScope?.takeIf { hasKey } } ?: return StatusRead.NotRead("no usable key")
        val read = link.readStatus()
        val at = phoneTime.now()
        var emptied = false
        synchronized(lock) {
            if (connectScope !== started) return read
            when (read) {
                is StatusRead.Read      -> {
                    if (read.rebooted) aapsLogger.info(LTag.PUMP, "YpsoPump restarted; earlier readings dropped")
                    emptied = keep(YpsoReading(read.status, at))
                    statusRebootCounter = session.rebootCounter
                    basal.statusRead(read.status)
                }

                StatusRead.KeyRejected  -> keyRejected()
                StatusRead.NotConnected,
                is StatusRead.NotRead   -> Unit
            }
        }
        if (emptied) alerts.cartridgeEmpty()
        return read
    }

    /** True for the first reading at 0 U, so that the alarm sounds once. */
    private fun keep(reading: YpsoReading): Boolean {
        val before = _reading.value
        _reading.value = reading
        return reading.cartridgeEmpty && before?.cartridgeEmpty != true
    }

    fun offerKey(candidate: ByteArray, createdAt: Long? = null): KeyOffer = synchronized(lock) {
        val pump = pumpAddress.value ?: return KeyOffer.NoPump
        if (session.isRejectedKey(pump, candidate)) return KeyOffer.RejectedKey
        if (session.isKey(candidate) && !session.keyRejected) return KeyOffer.AlreadyInstalled
        dropOfferedKey()
        pendingKey = candidate.copyOf()
        pendingCreatedAt = createdAt
        offers++
        KeyOffer.Pending
    }

    /** Names the key offered now, so that a check or a drop cannot touch one offered after it. */
    val offered: Long? get() = synchronized(lock) { offers.takeIf { pendingKey != null } }

    fun dropOfferedKey(offer: Long) = synchronized(lock) {
        if (offers == offer) dropOfferedKey()
    }

    private fun dropOfferedKey() {
        pendingKey?.fill(0)
        pendingKey = null
        pendingCreatedAt = null
    }

    /**
     * Run by the command queue on a link it opened. The key is installed only when the pump answered under it. A check
     * that ends after a [stop] leaves no key in memory.
     */
    suspend fun verifyKey(offer: Long): KeyCheck {
        val start = synchronized(lock) {
            val pump = pumpAddress.value ?: return KeyCheck.NotChecked("no pump")
            val offered = pendingKey ?: return KeyCheck.NotChecked("no key offered")
            if (offers != offer) return KeyCheck.NotChecked("another key was offered since")
            CheckStart(pump, offered, offered.copyOf(), pendingCreatedAt, connectScope, forgets)
        }
        val check = try {
            link.checkKey(start.pump, start.candidate, start.createdAt)
        } finally {
            start.candidate.fill(0)
        }
        var emptied = false
        synchronized(lock) {
            if (forgets != start.forgets) {
                if (check is KeyCheck.Verified) session.erase()
                return KeyCheck.NotChecked("the pump was removed during the check")
            }
            if (pendingKey === start.offered) dropOfferedKey()
            if (check is KeyCheck.Verified) withdrawKeyReminder()
            if (connectScope !== start.scope) {
                if (connectScope == null) session.forget()
                else if (check is KeyCheck.Verified && pumpAddress.value == start.pump && hasKey && _problem.value == YpsoProblem.KEY_REJECTED) _problem.value = null
                return check
            }
            if (check is KeyCheck.Verified && pumpAddress.value == start.pump) {
                _problem.value = null
                emptied = keep(YpsoReading(check.status, phoneTime.now()))
                statusRebootCounter = session.rebootCounter
            }
        }
        if (emptied) alerts.cartridgeEmpty()
        return check
    }

    /**
     * Run by the command queue on a link it opened. A [stop], a [forgetPump] or a change of key during the read ends it
     * without recording anything more.
     */
    suspend fun readHistory(serial: String, sync: YpsoHistorySync, fastIdle: Boolean? = null): HistoryOutcome {
        val (began, scope) = synchronized(lock) {
            val scope = connectScope
            if (scope == null || !hasKey) return HistoryOutcome.NotRead("no usable key")
            session.keyGeneration to scope
        }
        return sync.read(serial, fastIdle, object : HistoryPump {
            override suspend fun scan(from: ScanFrom): HistoryScan = scanner.scan(from).also {
                if (it == HistoryScan.KeyRejected) synchronized(lock) { if (connectScope === scope) keyRejected() }
            }

            override fun recorded(newRows: List<HistoryRow>, clock: PumpClockReading, rowsLost: Boolean) {
                whileCurrent { basal.scanned(newRows, clock, rowsLost) }
            }

            override val current: Boolean get() = synchronized(lock) { isCurrent(began) }

            override fun <T> whileCurrent(block: () -> T): T? = synchronized(lock) { if (isCurrent(began)) block() else null }

            override val linkUp: Boolean get() = link.isReady

            override val restartSeen: Boolean get() = session.restartSeen

            override val statusRebootCounter: Long? get() = synchronized(lock) { this@YpsoPumpDriver.statusRebootCounter.takeIf { isCurrent(began) } }

            override suspend fun acknowledgeRestart(rebootCounter: Long): Boolean =
                current && link.acknowledgeRestart(rebootCounter).also { if (it) aapsLogger.info(LTag.PUMP, "YpsoPump restart $rebootCounter acknowledged") }

            override suspend fun bolusStatus(): BolusStatus? = readBolusStatus()
        })
    }

    suspend fun readBolusStatus(): BolusStatus? {
        val started = synchronized(lock) { connectScope }
        val read = link.read(YpsoCharacteristic.BOLUS_STATUS)
        if (read == EncryptedRead.KeyRejected) synchronized(lock) { if (connectScope === started) keyRejected() }
        return (read as? EncryptedRead.Body)?.let { (YpsoStatus.decodeBolusStatus(it.body) as? YpsoDecoding.Ok)?.value }
    }

    /**
     * Run by the command queue on a link it opened. A read that fails leaves the schedule held before, no longer
     * confirmed. A key the pump rejected during the read still counts as such a failure.
     */
    suspend fun readSchedule(): ScheduleRead {
        val started = synchronized(lock) {
            val scope = connectScope ?: return ScheduleRead.NotRead("the driver is stopped")
            if (!hasKey) return ScheduleRead.NotRead("no usable key").also { basal.notTried() }
            ScheduleStart(scope, session.keyGeneration, basal.begin())
        }
        val read = try {
            scheduleReader.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "YpsoPump schedule read failed", e)
            ScheduleRead.NotRead("failed: ${e.javaClass.simpleName}")
        }
        synchronized(lock) {
            val rejected = connectScope === started.scope && session.keyRejected
            if (!isCurrent(started.keyGeneration) && !rejected) return ScheduleRead.Abandoned
            if (rejected) keyRejected()
            basal.finished(read, started.trigger)
        }
        aapsLogger.info(LTag.PUMP, "YpsoPump schedule read: $read")
        return read
    }

    private fun isCurrent(keyGeneration: Long): Boolean = session.keyGeneration == keyGeneration

    /**
     * Taken when a delivery command begins: it may go on only while [isCurrent] holds, that is with the same start of
     * the driver, the same pump and the same key.
     */
    fun beginCommand(): CommandStart? = synchronized(lock) {
        val scope = connectScope ?: return null
        if (!hasKey) return null
        CommandStart(scope, session.keyGeneration, forgets)
    }

    fun isCurrent(start: CommandStart): Boolean = synchronized(lock) {
        connectScope === start.scope && session.keyGeneration == start.keyGeneration && forgets == start.forgets
    }

    /** Sent once, and only while [start] is current. */
    suspend fun writeCommand(start: CommandStart, characteristic: YpsoCharacteristic, body: ByteArray): EncryptedWrite {
        if (!isCurrent(start)) return EncryptedWrite.NotSent("the driver changed since the command began")
        val written = link.write(characteristic, body)
        synchronized(lock) { if (connectScope === start.scope && session.keyRejected) keyRejected() }
        return written
    }

    /**
     * The pump restarted and its history has not been read since: the link sends no command until the restart is
     * acknowledged.
     */
    val restartSeen: Boolean get() = session.restartSeen

    fun forgetPump(): Boolean = synchronized(lock) {
        forgets++
        withdrawKeyReminder()
        disconnect()
        val erased = session.erase()
        stop()
        erased
    }
}

class CommandStart internal constructor(internal val scope: CoroutineScope, internal val keyGeneration: Long, internal val forgets: Int)

private class ScheduleStart(val scope: CoroutineScope, val keyGeneration: Long, val trigger: Long)

private class CheckStart(val pump: String, val offered: ByteArray, val candidate: ByteArray, val createdAt: Long?, val scope: CoroutineScope?, val forgets: Int)
