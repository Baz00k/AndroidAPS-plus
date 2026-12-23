package app.aaps.pump.ypsopump.protocol

/** Final-frame write statuses after which the pump is known to have done nothing. */
enum class YpsoWriteStatus(val code: Int) {

    /**
     * A temporary basal out of range, a standard bolus above the pump's maximum, or one with its total also in the
     * combination field.
     */
    VALUE_INVALID(130),

    /** A temporary basal start while one runs. */
    TEMP_BASAL_RUNNING(134),

    /** A temporary basal or standard bolus start in Stop, or a standard bolus start while another one delivers. */
    PUMP_STOPPED(135),

    /** The write counter was not above the last one the pump accepted. */
    COUNTER_BELOW_FLOOR(139);

    companion object {

        fun of(code: Int): YpsoWriteStatus? = entries.firstOrNull { it.code == code }
    }
}

/** Read callback statuses seen on a pump. */
enum class YpsoReadStatus(val code: Int) {

    INVALID_ID(131),

    KEY_NOT_ACCEPTED(140);

    companion object {

        fun of(code: Int): YpsoReadStatus? = entries.firstOrNull { it.code == code }
    }
}
