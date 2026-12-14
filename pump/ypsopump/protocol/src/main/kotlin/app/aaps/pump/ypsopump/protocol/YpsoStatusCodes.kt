package app.aaps.pump.ypsopump.protocol

/** Final-frame write statuses the facts grade Seen. What each calls for is the driver's decision. */
enum class YpsoWriteStatus(val code: Int) {

    /** X2: a temporary basal out of range; X3: a standard bolus with a combination part. Neither had an effect. */
    VALUE_INVALID(130),

    /** X6: a temporary basal start while one ran; the new one did not start. */
    TEMP_BASAL_RUNNING(134),

    /** X7: a temporary basal start while the pump was in Stop; it did not start. */
    PUMP_STOPPED(135),

    /** X10 to X12: the write counter was below the pump's floor. Whether it always means no effect is open (X13). */
    COUNTER_BELOW_FLOOR(139);

    companion object {

        fun of(code: Int): YpsoWriteStatus? = entries.firstOrNull { it.code == code }
    }
}

/** Read callback statuses the facts grade Seen. */
enum class YpsoReadStatus(val code: Int) {

    /** X4: on a setting value read. */
    INVALID_ID(131),

    /** X14: the key is no longer accepted. */
    KEY_NOT_ACCEPTED(140);

    companion object {

        fun of(code: Int): YpsoReadStatus? = entries.firstOrNull { it.code == code }
    }
}
