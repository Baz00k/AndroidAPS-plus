package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.YpsoChecksum
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoSafeVariable
import java.time.LocalDate
import java.time.LocalTime

/** Writes the driver does not make, or makes only within its own limits. */
object ProbeEncoders {

    // The SDK's way to write a setting. The pump refuses it with 8.
    fun settingValue(value: Long): ByteArray = when (val glb = YpsoSafeVariable.encode(value)) {
        is YpsoEncoding.Ok      -> glb.value
        is YpsoEncoding.Refused -> throw ProbeRefusal("setting value $value: ${glb.reason}")
    }

    // [checksum] appends one, as the SDK does: the pump then answers 138.
    fun date(date: LocalDate, checksum: Boolean): ByteArray {
        val bytes = byteArrayOf(date.year.toByte(), (date.year shr 8).toByte(), date.monthValue.toByte(), date.dayOfMonth.toByte())
        return if (checksum) YpsoChecksum.append(bytes) else bytes
    }

    fun time(time: LocalTime, checksum: Boolean): ByteArray {
        val bytes = byteArrayOf(time.hour.toByte(), time.minute.toByte(), time.second.toByte())
        return if (checksum) YpsoChecksum.append(bytes) else bytes
    }

    fun glb(value: Long): ByteArray = settingValue(value)

    // The layout of `YpsoCommands.standardBolus` without its 30 U limit.
    fun standardBolus(centiUnits: Long): ByteArray =
        YpsoChecksum.append(u32le(centiUnits) + u32le(0) + u32le(0) + byteArrayOf(BolusBlock.FAST.wire.toByte()))

    private fun u32le(value: Long): ByteArray = ByteArray(4) { (value shr (8 * it)).toByte() }
}
