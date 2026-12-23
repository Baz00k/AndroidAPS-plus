package app.aaps.pump.ypsopump.bench

import app.aaps.core.interfaces.pump.ble.BondState
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.CounterTail
import app.aaps.pump.ypsopump.protocol.OpenedMessage
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoEnvelope
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.MessageRead
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.protocol.ble.readMessage
import app.aaps.pump.ypsopump.protocol.ble.writeAccessPassword
import app.aaps.pump.ypsopump.protocol.ble.writeMessage
import kotlinx.coroutines.delay

/** Nothing here retries a write. */
class BenchSession(
    transport: YpsoBleTransport,
    private val key: ByteArray,
    private val address: String,
    val report: BenchReport,
    val phone: BenchPhone,
    writable: Set<YpsoCharacteristic>,
    startCounter: Long?
) {

    val pump = GuardedTransport(transport, report, phone, writable)
    var firmware: String? = null
        private set
    var reboot: Long? = null
        private set
    var firstReadCounter: Long? = null
        private set
    var lastReadCounter: Long? = null
        private set
    var highestWriteCounter: Long? = null
        private set

    /** Every frame of a write with that counter was answered with 0, or a read-back showed its effect. */
    val highestAccepted: Boolean get() = highestWriteCounter in acceptedCounters
    var lastCounter: Long? = null
        private set

    /** Replaces the footer's next-run advice when a step knows better. */
    var nextRunAdvice: String? = null
    private var nextCounter: Long? = startCounter

    val linkReady: Boolean get() = pump.link.value is GattLink.Ready

    /** Enables bolus notifications as the legacy driver did before every command. */
    suspend fun open(): Boolean {
        report.line("connect")
        val started = phone.elapsedMillis()
        val connected = pump.connect(address)
        report.line("  connect: ${describe(connected)}, ${phone.elapsedMillis() - started} ms")
        if (connected !is GattConnect.Ready) return false
        report.line("access password")
        when (val password = pump.writeAccessPassword(address)) {
            is YpsoEncoding.Ok      -> if (password.value != GattWrite.Success) return false
            is YpsoEncoding.Refused -> throw ProbeRefusal("access password: ${password.reason}")
        }
        pump.enableNotifications(YpsoCharacteristic.BOLUS_NOTIFICATION)
        val version = pump.read(YpsoCharacteristic.MASTER_SOFTWARE_VERSION)
        if (version is GattRead.Value) {
            firmware = String(version.bytes, Charsets.US_ASCII).trimEnd('\u0000')
            report.line("  firmware (master): $firmware")
        }
        return true
    }

    /** Reads status too, so that a write has its reboot counter. */
    suspend fun reopen(deadline: Long = Long.MAX_VALUE): Boolean {
        repeat(REOPEN_ATTEMPTS) { attempt ->
            if (phone.elapsedMillis() > deadline) return false
            report.line("reopen attempt ${attempt + 1} of $REOPEN_ATTEMPTS")
            close()
            if (open() && read(YpsoCharacteristic.SYSTEM_STATUS, "system status after reopening") != null) return true
            delay(REOPEN_PAUSE_MILLIS)
        }
        return false
    }

    private val acceptedCounters = mutableSetOf<Long>()
    private var deliveryAttempted = false

    fun confirm(counter: Long) {
        acceptedCounters += counter
    }

    fun bondState(): BondState = pump.adapter.bondState(address)

    fun isPump(device: ScannedDevice): Boolean = device.address.equals(address, ignoreCase = true)

    fun close() {
        pump.gatt.close()
    }

    /** Null when it was not read or does not open, with the reason reported. [quiet] reports only a failure. */
    suspend fun read(characteristic: YpsoCharacteristic, label: String, quiet: Boolean = false): ByteArray? {
        if (!quiet) report.line("$label: read $characteristic")
        val started = phone.elapsedMillis()
        val read = quietly(quiet) { pump.readMessage(characteristic) }
        val took = phone.elapsedMillis() - started
        val message = when (read) {
            is MessageRead.Received -> read.message
            else                    -> {
                report.line("  $label: $read, $took ms")
                return null
            }
        }
        return when (val opened = YpsoEnvelope.open(key, message)) {
            is YpsoDecoding.Ok      -> {
                noteTail(opened.value.tail)
                if (!quiet) report.line("  $label: body ${opened.value.body.hex()} (${opened.value.body.size} B), reboot ${opened.value.tail.reboot}, read counter ${opened.value.tail.counter}, $took ms")
                opened.value.body
            }

            is YpsoDecoding.Failure -> {
                report.line("  $label: ${message.size} B that do not open: ${opened.reason}, $took ms")
                null
            }
        }
    }

    private inline fun <T> quietly(quiet: Boolean, block: () -> T): T {
        pump.quiet = quiet
        try {
            return block()
        } finally {
            pump.quiet = false
        }
    }

    fun open(message: ByteArray): YpsoDecoding<OpenedMessage> = YpsoEnvelope.open(key, message)

    // Writes once. A delivery write, any bolus or temporary basal start, is handed over at most once per session,
    // whatever became of the first. [tamper] flips one bit of the tag. [quiet] reports only a write that is not
    // accepted.
    suspend fun write(
        characteristic: YpsoCharacteristic, plaintext: ByteArray, label: String, counter: Long? = null, tamper: Boolean = false, quiet: Boolean = false
    ): MessageWrite {
        if (characteristic in DELIVERY && STOPS.none { it.contentEquals(plaintext) }) {
            if (deliveryAttempted) throw ProbeRefusal("$label refused: this run has already attempted its one delivery write")
            deliveryAttempted = true
        }
        val reboot = reboot ?: throw ProbeRefusal("$label: no response has been decrypted, so the reboot counter is unknown (fact E12)")
        val used = counter ?: nextCounter ?: throw ProbeRefusal("$label: no write counter: pass -e ${BenchArgumentNames.START_COUNTER}, or run counter-floor first")
        pump.link.value.let { if (it !is GattLink.Ready) throw LinkDown(label, it).also { e -> report.line("  ${e.message}") } }
        val sealed = when (val envelope = YpsoEnvelope.seal(key, plaintext, CounterTail(reboot, used))) {
            is YpsoEncoding.Ok      -> envelope.value
            is YpsoEncoding.Refused -> throw ProbeRefusal("$label: ${envelope.reason}")
        }
        if (tamper) {
            val tag = sealed.size - YpsoEnvelope.NONCE_SIZE - YpsoEnvelope.TAG_SIZE
            sealed[tag] = (sealed[tag].toInt() xor 0x01).toByte()
        }
        lastCounter = used
        if (used >= (highestWriteCounter ?: used)) highestWriteCounter = used
        nextCounter = maxOf(nextCounter ?: 0, used + 1)
        val announce = "$label: write $characteristic plaintext ${plaintext.hex()} (${plaintext.size} B), reboot $reboot, write counter $used${if (tamper) ", tag byte 0 flipped" else ""}"
        if (!quiet) report.line(announce)
        val started = phone.elapsedMillis()
        val written = quietly(quiet) { pump.writeMessage(characteristic, sealed) }
        if (quiet && written != MessageWrite.Accepted) report.line(announce)
        if (!quiet || written != MessageWrite.Accepted) report.line("  $label: ${describe(written)}, ${phone.elapsedMillis() - started} ms")
        if (written == MessageWrite.Accepted) acceptedCounters += used
        return written
    }

    private fun noteTail(tail: CounterTail) {
        val known = reboot
        if (known != null && known != tail.reboot) report.line("  reboot counter changed during this run: $known -> ${tail.reboot}")
        reboot = tail.reboot
        if (firstReadCounter == null) firstReadCounter = tail.counter
        lastReadCounter = tail.counter
    }

    companion object {

        private val DELIVERY = setOf(YpsoCharacteristic.BOLUS_START_STOP, YpsoCharacteristic.TEMP_BASAL_START_STOP)
        private val STOPS = BolusBlock.entries.map { YpsoCommands.cancelBolus(it) } + YpsoCommands.stopTempBasal()
        const val REOPEN_ATTEMPTS = 6
        const val REOPEN_PAUSE_MILLIS = 10_000L

        fun describe(connect: GattConnect): String = when (connect) {
            is GattConnect.Ready      -> "ready"
            is GattConnect.Incomplete -> "incomplete, missing ${connect.missing.joinToString()}"
            else                      -> connect.toString()
        }

        fun describe(write: MessageWrite): String = when (write) {
            MessageWrite.Accepted              -> "every frame status 0 (accepted at the transport; fact X1)"
            is MessageWrite.FinalFrameStatus   -> "final frame status ${write.status.code} (${write.status})"
            is MessageWrite.UnknownOutcome     -> "frame ${write.frameNumber} ${write.status?.let { "status $it" } ?: "no callback"}: unknown outcome (fact X19)"
            is MessageWrite.Unsendable         -> "not sent: ${write.reason}"
        }
    }
}
