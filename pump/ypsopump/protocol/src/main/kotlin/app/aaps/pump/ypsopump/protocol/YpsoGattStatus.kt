package app.aaps.pump.ypsopump.protocol

/** Codes graded Seen in facts X1 to X18; a code with only a reported meaning is not here. */
enum class YpsoGattStatus(val code: Int) {

    SUCCESS(0),
    INSUFFICIENT_AUTHORIZATION(8),
    VALUE_INVALID(130),
    INVALID_ID(131),
    TEMP_BASAL_RUNNING(134),
    PUMP_STOPPED(135),
    COUNTER_BELOW_FLOOR(139),
    KEY_NOT_ACCEPTED(140);

    companion object {

        fun of(code: Int): YpsoDecoding<YpsoGattStatus> =
            entries.firstOrNull { it.code == code }?.let { YpsoDecoding.Ok(it) } ?: YpsoDecoding.NotUnderstood("GATT status $code")
    }
}
