package app.aaps.pump.ypsopump.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.LinkOpen
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.link.YpsoLink
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.YpsoSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the user is told, as a notification. */
interface YpsoAlerts {

    fun keyRejected()

    fun bondLost()

    fun unsupported(reason: String)

    fun notReachedOnRemoval()
}

/** A status read and the phone time it was taken. */
class YpsoReading(val status: SystemStatus, val at: Long) {

    /** The pump gives no insulin in Stop, at 0 U, nor while it does not know its insulin level. */
    val delivering: Boolean get() = status.mode == PumpMode.RUNNING && (status.reservoir as? Reservoir.Level)?.let { it.centiUnits > 0 } == true
}

enum class YpsoProblem { BOND_LOST, KEY_REJECTED, UNSUPPORTED }

sealed interface KeyOffer {

    data object Pending : KeyOffer

    data object NoPump : KeyOffer

    /** The key the pump rejected; only a different one clears that. */
    data object RejectedKey : KeyOffer

    data object AlreadyInstalled : KeyOffer
}

/**
 * The YpsoPump as AAPS sees it between command queue calls: which pump, whether its key works, and the last status
 * read. Holds nothing it did not load from storage or read from the pump since [start].
 */
class YpsoPumpDriver(
    transport: YpsoBleTransport,
    private val session: YpsoSession,
    private val alerts: YpsoAlerts,
    private val aapsLogger: AAPSLogger,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
    private val wallClock: () -> Long
) {

    private val link = YpsoLink(transport, session, aapsLogger, elapsed)
    private var connecting: Job? = null
    private var pendingKey: ByteArray? = null

    var address: String? = null
        private set

    private val _reading = MutableStateFlow<YpsoReading?>(null)
    val reading: StateFlow<YpsoReading?> = _reading.asStateFlow()

    private val _problem = MutableStateFlow<YpsoProblem?>(null)
    val problem: StateFlow<YpsoProblem?> = _problem.asStateFlow()

    fun start(pumpAddress: String?) {
        stop()
        address = pumpAddress?.takeIf { it.isNotEmpty() } ?: return
        session.load(pumpAddress)
        if (session.keyRejected) _problem.value = YpsoProblem.KEY_REJECTED
    }

    fun stop() {
        connecting?.cancel()
        connecting = null
        link.close()
        session.forget()
        pendingKey?.fill(0)
        pendingKey = null
        address = null
        _reading.value = null
        _problem.value = null
    }

    /** A pump whose key the pump rejected is not configured: nothing is tried until a different key is verified. */
    val isConfigured: Boolean get() = address != null && (pendingKey != null || session.hasKey && !session.keyRejected)

    val hasKey: Boolean get() = session.hasKey && !session.keyRejected

    val isConnected: Boolean get() = link.isReady

    val isConnecting: Boolean get() = connecting?.isActive == true

    fun connect() {
        val target = address ?: return
        if (!isConfigured || link.isReady || isConnecting) return
        connecting = scope.launch { opened(link.open(target)) }
    }

    private fun opened(result: LinkOpen) {
        when (result) {
            is LinkOpen.Ready       -> if (_problem.value != YpsoProblem.KEY_REJECTED) _problem.value = null
            LinkOpen.NotBonded      -> {
                if (_problem.value != YpsoProblem.BOND_LOST) alerts.bondLost()
                _problem.value = YpsoProblem.BOND_LOST
            }

            LinkOpen.KeyRejected    -> keyRejected()
            is LinkOpen.Unsupported -> {
                if (_problem.value != YpsoProblem.UNSUPPORTED) alerts.unsupported(result.reason)
                _problem.value = YpsoProblem.UNSUPPORTED
            }

            is LinkOpen.Failed      -> Unit
        }
    }

    fun disconnect() {
        connecting?.cancel()
        connecting = null
        link.close()
    }

    private fun keyRejected() {
        session.rejectKey()
        link.close()
        if (_problem.value != YpsoProblem.KEY_REJECTED) alerts.keyRejected()
        _problem.value = YpsoProblem.KEY_REJECTED
    }

    suspend fun readStatus(): StatusRead {
        if (!hasKey) return StatusRead.NotRead("no usable key")
        val read = link.readStatus()
        when (read) {
            is StatusRead.Read      -> {
                if (read.rebooted) aapsLogger.info(LTag.PUMP, "YpsoPump restarted; earlier readings dropped")
                _reading.value = YpsoReading(read.status, wallClock())
            }

            StatusRead.KeyRejected  -> keyRejected()
            StatusRead.NotConnected,
            is StatusRead.NotRead   -> Unit
        }
        return read
    }

    /** Holds [candidate] for [verifyKey]. A key is offered for the paired pump only. */
    fun offerKey(candidate: ByteArray): KeyOffer {
        val pump = address ?: return KeyOffer.NoPump
        if (session.isRejectedKey(pump, candidate)) return KeyOffer.RejectedKey
        if (session.isKey(candidate) && !session.keyRejected) return KeyOffer.AlreadyInstalled
        pendingKey?.fill(0)
        pendingKey = candidate.copyOf()
        return KeyOffer.Pending
    }

    /** Run by the command queue on a link it opened. The key is installed only when the pump answered under it. */
    suspend fun verifyKey(): KeyCheck {
        val pump = address ?: return KeyCheck.NotChecked("no pump")
        val candidate = pendingKey ?: return KeyCheck.NotChecked("no key offered")
        val check = link.checkKey(pump, candidate)
        if (check is KeyCheck.Verified) {
            _problem.value = null
            _reading.value = YpsoReading(check.status, wallClock())
        }
        candidate.fill(0)
        pendingKey = null
        return check
    }

    /**
     * Tries the pump with [reach], then forgets it whether or not it was reached, and runs [removed] with the answer.
     * It runs on the driver's scope, so the screen that started it can go away.
     */
    fun remove(reach: suspend () -> Boolean, removed: (reached: Boolean) -> Unit): Job = scope.launch {
        val reached = reach()
        forgetPump()
        removed(reached)
    }

    /** Forgets the pump: link, key, counters and readings. True when its storage was erased. */
    fun forgetPump(): Boolean {
        disconnect()
        val erased = session.erase()
        stop()
        return erased
    }
}
