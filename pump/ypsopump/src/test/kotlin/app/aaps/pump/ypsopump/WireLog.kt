package app.aaps.pump.ypsopump

import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEnvelope
import app.aaps.pump.ypsopump.protocol.YpsoFraming
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import com.google.common.truth.Truth.assertThat

/**
 * Records the characteristic and write counter of every encrypted write whose final frame reaches the transport,
 * opened under the pump's current key. [answer] may answer a final frame in the pump's place; null passes it on.
 */
class WireLog(private val emulator: YpsoEmulatorBleTransport) : YpsoBleTransport by emulator {

    class Send(val characteristic: YpsoCharacteristic, val counter: Long)

    val sends = mutableListOf<Send>()
    private val everByKey = mutableMapOf<Int, MutableList<Long>>()
    var answer: (suspend (Send) -> GattWrite?)? = null
    private val frames = mutableListOf<ByteArray>()

    val counters: List<Long> get() = sends.map { it.counter }
    val characteristics: List<YpsoCharacteristic> get() = sends.map { it.characteristic }

    override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite {
        if (!characteristic.framed || value.isEmpty()) return emulator.write(characteristic, value)
        val number = (value[0].toInt() and 0xFF) ushr 4
        val total = value[0].toInt() and 0x0F
        if (number == 1) frames.clear()
        frames += value
        if (number < total) return emulator.write(characteristic, value)
        val message = (YpsoFraming.reassemble(frames.toList()) as YpsoDecoding.Ok).value
        val counter = (YpsoEnvelope.open(emulator.pump.key, message) as YpsoDecoding.Ok).value.tail.counter
        val send = Send(characteristic, counter)
        sends += send
        everByKey.getOrPut(emulator.pump.key.contentHashCode()) { mutableListOf() } += counter
        return answer?.invoke(send) ?: emulator.write(characteristic, value)
    }

    fun clear() = sends.clear()

    /** Under each key, every counter that reached the transport was above the one before, over the whole test. */
    fun assertNoCounterRepeated() {
        everByKey.values.forEach { assertThat(it).isInStrictOrder() }
    }
}
