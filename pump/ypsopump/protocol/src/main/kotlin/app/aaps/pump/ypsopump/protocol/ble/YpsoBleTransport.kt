package app.aaps.pump.ypsopump.protocol.ble

import app.aaps.core.interfaces.pump.ble.BleTransport
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface GattRead {

    class Value(val bytes: ByteArray) : GattRead

    data class Status(val code: Int) : GattRead {

        init {
            require(code != 0) { "a read status of 0 is a value" }
        }
    }

    /** A timeout or a lost link. */
    data object NoCallback : GattRead
}

sealed interface GattWrite {

    data object Success : GattWrite

    data class Status(val code: Int) : GattWrite {

        init {
            require(code != 0) { "a write status of 0 is a success" }
        }
    }

    /** A timeout or a lost link. Whether the pump received the value is unknown. */
    data object NoCallback : GattWrite
}

// Operations run one at a time. One handed to Android runs to its callback or its timeout even if its caller is
// cancelled, and the next waits for it. The cancelled caller never learns the outcome: one that needs it makes the call
// where it cannot be cancelled, as in `withContext(NonCancellable)`.
interface YpsoBleTransport : BleTransport {

    /** Requires an existing bond. It never retries and never reconnects later. */
    suspend fun connect(address: String): GattConnect

    /** Lets a caller that waits for a notification learn of a drop without starting an operation. */
    val link: StateFlow<GattLink>

    suspend fun read(characteristic: YpsoCharacteristic): GattRead

    /** The pump reports a command's result as the status of the final frame's write callback. */
    suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite

    suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite

    // Of the link that is connecting or ready when this is called; the flow ends with that link, so it never carries a
    // value of another. Up to [NOTIFICATION_CAPACITY] are kept while nobody collects; one more makes the flow fail with
    // [NotificationOverflow]. Concurrent collectors would split the notifications between them.
    fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray>

    /** Empty also when Android does not say. */
    fun bondedDevices(): List<ScannedDevice>
}
