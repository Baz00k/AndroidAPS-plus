package app.aaps.pump.ypsopump.protocol

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime

/** Fact K1: opened bodies without checksum. */
object YpsoClock {

    fun decodeDate(body: ByteArray): YpsoDecoding<LocalDate> {
        if (body.size != 4) return YpsoDecoding.Malformed("date of ${body.size} bytes")
        return calendar { LocalDate.of(body.u16le(0), body.u8(2), body.u8(3)) }
    }

    fun decodeTime(body: ByteArray): YpsoDecoding<LocalTime> {
        if (body.size != 3) return YpsoDecoding.Malformed("time of ${body.size} bytes")
        return calendar { LocalTime.of(body.u8(0), body.u8(1), body.u8(2)) }
    }

    private inline fun <T> calendar(value: () -> T): YpsoDecoding<T> =
        try {
            YpsoDecoding.Ok(value())
        } catch (e: DateTimeException) {
            YpsoDecoding.Malformed(e.message ?: "impossible date or time")
        }
}
