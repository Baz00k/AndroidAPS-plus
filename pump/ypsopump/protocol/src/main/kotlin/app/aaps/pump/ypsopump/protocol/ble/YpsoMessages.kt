package app.aaps.pump.ypsopump.protocol.ble

import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoFraming

sealed interface MessageRead {

    class Received(val message: ByteArray) : MessageRead
    data class GattFailed(val frameNumber: Int, val status: Int) : MessageRead
    data class BadFrames(val failure: YpsoDecoding.Failure) : MessageRead
}

sealed interface MessageWrite {

    /** Every frame returned 0. It does not prove the command took effect (fact X1). */
    data object Accepted : MessageWrite

    /** The final frame returned [status]; in every observed case the pump changed nothing. */
    data class Refused(val status: Int) : MessageWrite

    /** A frame before the last returned [status]; never seen on a pump (fact X19). */
    data class FailedBeforeFinal(val frameNumber: Int, val status: Int) : MessageWrite

    data class Unsendable(val reason: String) : MessageWrite
}

/**
 * The extended-read characteristic is one cursor shared by every characteristic (fact F5): the caller
 * must not start another read until this one returns.
 */
suspend fun YpsoBleTransport.readMessage(characteristic: YpsoCharacteristic): MessageRead {
    val frames = mutableListOf<ByteArray>()
    var total = 1
    var number = 1
    while (number <= total) {
        when (val read = read(YpsoFraming.readSource(characteristic, number))) {
            is GattRead.Failed -> return MessageRead.GattFailed(number, read.status)
            is GattRead.Value  -> frames += read.bytes
        }
        if (number == 1) total = when (val declared = YpsoFraming.totalFrames(frames.first())) {
            is YpsoDecoding.Ok      -> declared.value
            is YpsoDecoding.Failure -> return MessageRead.BadFrames(declared)
        }
        number++
    }
    return when (val message = YpsoFraming.reassemble(frames)) {
        is YpsoDecoding.Ok      -> MessageRead.Received(message.value)
        is YpsoDecoding.Failure -> MessageRead.BadFrames(message)
    }
}

/** Writes frame by frame (fact F6) and stops at the first non-zero status. It never sends a frame twice. */
suspend fun YpsoBleTransport.writeMessage(characteristic: YpsoCharacteristic, message: ByteArray): MessageWrite {
    val frames = when (val split = YpsoFraming.split(message)) {
        is YpsoEncoding.Ok      -> split.value
        is YpsoEncoding.Refused -> return MessageWrite.Unsendable(split.reason)
    }
    frames.forEachIndexed { index, frame ->
        val status = write(characteristic, frame)
        if (status != 0) return if (index == frames.lastIndex) MessageWrite.Refused(status) else MessageWrite.FailedBeforeFinal(index + 1, status)
    }
    return MessageWrite.Accepted
}
