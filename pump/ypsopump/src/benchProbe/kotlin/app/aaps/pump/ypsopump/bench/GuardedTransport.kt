package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport

/**
 * Every frame the probe moves passes here and is reported with its status and time. Writes reach only the
 * characteristics in [WRITABLE], and only the access password unless the run may write; anything else is refused
 * before it reaches the transport.
 */
class GuardedTransport(
    private val delegate: YpsoBleTransport,
    private val report: BenchReport,
    private val phone: BenchPhone,
    private val writesAllowed: Boolean
) : YpsoBleTransport by delegate {

    override suspend fun read(characteristic: YpsoCharacteristic): GattRead {
        val started = phone.elapsedMillis()
        val read = delegate.read(characteristic)
        val took = phone.elapsedMillis() - started
        report.line(
            when (read) {
                is GattRead.Value   -> "    read  $characteristic: ${read.bytes.size} B${header(read.bytes, characteristic)}, status 0, $took ms"
                is GattRead.Status  -> "    read  $characteristic: status ${read.code}, $took ms"
                GattRead.NoCallback -> "    read  $characteristic: no callback, $took ms"
            }
        )
        return read
    }

    override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite {
        if (characteristic != YpsoCharacteristic.ACCESS_PASSWORD && !writesAllowed)
            throw ProbeRefusal("write to $characteristic refused: this run may not write")
        if (characteristic !in WRITABLE) throw ProbeRefusal("write to $characteristic refused: the probe never writes it")
        val started = phone.elapsedMillis()
        val written = delegate.write(characteristic, value)
        val took = phone.elapsedMillis() - started
        val shown = if (characteristic == YpsoCharacteristic.ACCESS_PASSWORD) "password (${value.size} B, not shown)" else "frame 0x%02x, ${value.size} B".format(value[0])
        report.line(
            when (written) {
                GattWrite.Success    -> "    write $characteristic: $shown, status 0, $took ms"
                is GattWrite.Status  -> "    write $characteristic: $shown, status ${written.code}${statusNote(written.code)}, $took ms"
                GattWrite.NoCallback -> "    write $characteristic: $shown, no callback, $took ms"
            }
        )
        return written
    }

    override suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite {
        if (characteristic != YpsoCharacteristic.BOLUS_NOTIFICATION) throw ProbeRefusal("notification enable of $characteristic refused")
        val started = phone.elapsedMillis()
        val written = delegate.enableNotifications(characteristic)
        report.line("    enable notifications $characteristic: $written, ${phone.elapsedMillis() - started} ms")
        return written
    }

    private fun header(bytes: ByteArray, characteristic: YpsoCharacteristic): String =
        if ((characteristic.framed || characteristic == YpsoCharacteristic.EXTENDED_READ) && bytes.isNotEmpty()) ", frame 0x%02x".format(bytes[0]) else ""

    private fun statusNote(code: Int): String = if (code == 5 || code == 15) " (insufficient authentication or encryption: Android may repeat this write)" else ""

    companion object {

        val WRITABLE = setOf(
            YpsoCharacteristic.ACCESS_PASSWORD,
            YpsoCharacteristic.SETTING_ID,
            YpsoCharacteristic.SETTING_VALUE,
            YpsoCharacteristic.SYSTEM_DATE,
            YpsoCharacteristic.SYSTEM_TIME,
            YpsoCharacteristic.EVENT_INDEX
        )
    }
}
