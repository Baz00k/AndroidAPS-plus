package app.aaps.pump.ypsopump.protocol.ble

import app.aaps.core.interfaces.pump.ble.BleTransport
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import kotlinx.coroutines.flow.Flow

sealed interface GattRead {

    class Value(val bytes: ByteArray) : GattRead

    /** The read callback reported a non-zero status (facts X4 and X14). */
    data class Failed(val status: Int) : GattRead
}

/**
 * The YpsoPump additions to [BleTransport]. Implemented by the Android transport, the only code that touches
 * `BluetoothGatt`, and by the emulator.
 */
interface YpsoBleTransport : BleTransport {

    suspend fun read(characteristic: YpsoCharacteristic): GattRead

    /** Returns the status of the write callback; the pump reports a command's result there (fact X1). */
    suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): Int

    /** Returns the status of the descriptor write that enables notifications (fact G10). */
    suspend fun enableNotifications(characteristic: YpsoCharacteristic): Int

    fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray>
}
