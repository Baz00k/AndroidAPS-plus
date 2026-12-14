package app.aaps.pump.ypsopump.protocol.ble

import app.aaps.core.interfaces.pump.ble.BleTransport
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

    /** No callback arrived: a timeout or a lost link. */
    data object NoCallback : GattRead
}

sealed interface GattWrite {

    data object Success : GattWrite

    data class Status(val code: Int) : GattWrite {

        init {
            require(code != 0) { "a write status of 0 is a success" }
        }
    }

    /** No callback arrived: a timeout or a lost link. Whether the pump received the value is unknown. */
    data object NoCallback : GattWrite
}

/**
 * The YpsoPump additions to [BleTransport]. Implemented by the Android transport, the only code that touches
 * `BluetoothGatt`, and by the emulator.
 */
interface YpsoBleTransport : BleTransport {

    /** Connects and discovers services, requiring an existing bond. It never retries and never reconnects later. */
    suspend fun connect(address: String): GattConnect

    /** Lets a caller that waits for a notification learn of a drop without starting an operation. */
    val link: StateFlow<GattLink>

    suspend fun read(characteristic: YpsoCharacteristic): GattRead

    /** The pump reports a command's result as the status of the final frame's write callback (fact X1). */
    suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite

    /** Writes the descriptor that enables notifications (fact G10). */
    suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite

    fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray>
}
