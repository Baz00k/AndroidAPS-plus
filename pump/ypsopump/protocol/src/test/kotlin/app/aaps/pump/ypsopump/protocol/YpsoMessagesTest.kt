package app.aaps.pump.ypsopump.protocol

import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.MessageRead
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.protocol.ble.readMessage
import app.aaps.pump.ypsopump.protocol.ble.writeMessage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class YpsoMessagesTest {

    private class ScriptedTransport(
        private val reads: MutableMap<YpsoCharacteristic, ArrayDeque<GattRead>> = mutableMapOf(),
        private val writeStatuses: ArrayDeque<Int> = ArrayDeque()
    ) : YpsoBleTransport {

        val readLog = mutableListOf<YpsoCharacteristic>()
        val written = mutableListOf<ByteArray>()

        fun reply(characteristic: YpsoCharacteristic, vararg results: GattRead) = apply {
            reads.getOrPut(characteristic) { ArrayDeque() }.addAll(results)
        }

        fun statuses(vararg codes: Int) = apply { writeStatuses.addAll(codes.toList()) }

        override suspend fun read(characteristic: YpsoCharacteristic): GattRead {
            readLog += characteristic
            return reads.getValue(characteristic).removeFirst()
        }

        override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): Int {
            written += value
            return writeStatuses.removeFirst()
        }

        override suspend fun enableNotifications(characteristic: YpsoCharacteristic): Int = 0
        override fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray> = emptyFlow()
        override val adapter: BleAdapter get() = error("unused")
        override val scanner: BleScanner get() = error("unused")
        override val gatt: BleGatt get() = error("unused")
        override val pairingState: StateFlow<PairingState> = MutableStateFlow(PairingState())
        override fun updatePairingState(state: PairingState) = Unit
        override fun setListener(listener: BleTransportListener?) = Unit
    }

    private val frames = listOf(
        "142fd1c1c017eb4678c3d76ff187e084cb6782c8", "24458af9006a106c3385e60aed47898cab13c3df",
        "34a3656123c7a7a3de8d5c250269614216d7bc9e", "44d72b3f175dd6024a2c2d528e1ddf48"
    ).map { GattRead.Value(hex(it)) }

    @Test
    fun `a read takes frame 1 from the named characteristic and the rest from extended read`() = runTest {
        val transport = ScriptedTransport()
            .reply(YpsoCharacteristic.SYSTEM_STATUS, frames[0])
            .reply(YpsoCharacteristic.EXTENDED_READ, frames[1], frames[2], frames[3])
        val read = transport.readMessage(YpsoCharacteristic.SYSTEM_STATUS)
        assertThat(read).isInstanceOf(MessageRead.Received::class.java)
        assertThat((read as MessageRead.Received).message.size).isEqualTo(72)
        assertThat(transport.readLog).containsExactly(
            YpsoCharacteristic.SYSTEM_STATUS, YpsoCharacteristic.EXTENDED_READ, YpsoCharacteristic.EXTENDED_READ, YpsoCharacteristic.EXTENDED_READ
        ).inOrder()
    }

    @Test
    fun `a failed read callback ends the read with its status`() = runTest {
        val transport = ScriptedTransport()
            .reply(YpsoCharacteristic.SYSTEM_STATUS, frames[0])
            .reply(YpsoCharacteristic.EXTENDED_READ, frames[1], GattRead.Failed(140))
        assertThat(transport.readMessage(YpsoCharacteristic.SYSTEM_STATUS)).isEqualTo(MessageRead.GattFailed(3, 140))
        assertThat(ScriptedTransport().reply(YpsoCharacteristic.SETTING_VALUE, GattRead.Failed(131)).readMessage(YpsoCharacteristic.SETTING_VALUE))
            .isEqualTo(MessageRead.GattFailed(1, 131))
    }

    @Test
    fun `a frame out of order ends the read`() = runTest {
        val transport = ScriptedTransport()
            .reply(YpsoCharacteristic.SYSTEM_STATUS, frames[0])
            .reply(YpsoCharacteristic.EXTENDED_READ, frames[2], frames[1], frames[3])
        assertThat(transport.readMessage(YpsoCharacteristic.SYSTEM_STATUS)).isInstanceOf(MessageRead.BadFrames::class.java)
    }

    @Test
    fun `a write is accepted only when every frame returns 0`() = runTest {
        val transport = ScriptedTransport().statuses(0, 0, 0, 0)
        assertThat(transport.writeMessage(YpsoCharacteristic.SETTING_ID, ByteArray(68))).isEqualTo(MessageWrite.Accepted)
        assertThat(transport.written.map { it[0].toInt() }).containsExactly(0x14, 0x24, 0x34, 0x44).inOrder()
    }

    @Test
    fun `a status on the final frame is a refusal and nothing is sent again`() = runTest {
        val transport = ScriptedTransport().statuses(0, 0, 0, 139)
        assertThat(transport.writeMessage(YpsoCharacteristic.SETTING_ID, ByteArray(68))).isEqualTo(MessageWrite.Refused(139))
        assertThat(transport.written).hasSize(4)
    }

    @Test
    fun `a status before the final frame stops the write there`() = runTest {
        val transport = ScriptedTransport().statuses(0, 133)
        assertThat(transport.writeMessage(YpsoCharacteristic.BOLUS_START_STOP, ByteArray(67))).isEqualTo(MessageWrite.FailedBeforeFinal(2, 133))
        assertThat(transport.written).hasSize(2)
    }
}
