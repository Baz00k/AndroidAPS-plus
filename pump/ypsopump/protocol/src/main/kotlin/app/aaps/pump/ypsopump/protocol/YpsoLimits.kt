package app.aaps.pump.ypsopump.protocol

object YpsoLimits {

    // Commands. Every value here is what an encoder accepts; the pump may accept more.

    /** Fact B5: boluses are given in 0.1 U steps. */
    const val BOLUS_STEP_CENTI_UNITS = 10

    // Chosen limit (B9): the vendor app's input limit, which legacy adopted; not tested on the pump, bench question 24 open.
    // Largest delivered 6.0 U (B1); a 10.0 U bolus was accepted and cancelled after 0.91 U (B3).
    const val STANDARD_BOLUS_MAX_CENTI_UNITS = 3000

    // Chosen limit (B9): the vendor app's input limit, which legacy adopted; not tested on the pump, bench question 24 open.
    // The facts record an extended bolus of 0.5 U only (B1).
    const val EXTENDED_BOLUS_MAX_CENTI_UNITS = 3000

    /** Fact B7: 15 minutes to 12 hours in 15-minute steps. */
    const val EXTENDED_BOLUS_MIN_MINUTES = 15
    const val EXTENDED_BOLUS_MAX_MINUTES = 720
    const val EXTENDED_BOLUS_MINUTE_STEP = 15

    /** Fact T2: 0 to 500 % in 1 % steps, 15 to 1440 minutes in 1-minute steps. */
    const val TEMP_BASAL_MAX_PERCENT = 500
    const val TEMP_BASAL_MIN_MINUTES = 15
    const val TEMP_BASAL_MAX_MINUTES = 1440

    /** Fact H7: the event ring holds 3000 rows. */
    const val EVENT_RING_SIZE = 3000

    // Decoders. A value outside these bounds decodes as not understood.

    // Legacy's sanity bound (StatusCommand.kt:43-45); a full cartridge holds about 175 U, depending on fill and calibration after the rewind, and 200 U clears it.
    const val RESERVOIR_MAX_CENTI_UNITS = 20000L

    // Legacy's sanity bound (StatusCommand.kt:45), which held through months of daily use.
    const val STATUS_BASAL_MAX_CENTI_UNITS_PER_HOUR = 4000L

    // Legacy's sanity bound (BolusCommand.kt:77, MAX_BOLUS_X100 at :108), which held through months of daily use.
    const val BOLUS_STATUS_MAX_CENTI_UNITS = 3000L

    // Legacy's sanity bound (BolusCommand.kt:79), which held through months of daily use.
    const val BOLUS_STATUS_MAX_MINUTES = 1440L

    // Legacy's sanity bound (YpsoBasalSchedule.kt:49), which held through months of daily use.
    const val HOURLY_RATE_MAX_CENTI_UNITS_PER_HOUR = 4000L

    // Legacy's sanity bound (YpsoProfileReadback.kt:21), which held through months of daily use.
    val PUMP_YEARS = 2000..2099

    // The bolus status bound (BolusCommand.kt:77) applied to history amounts; legacy set none on history rows.
    const val HISTORY_MAX_CENTI_UNITS = 3000

    // The bolus status bound (BolusCommand.kt:79) applied to history minutes; legacy set none on history rows.
    const val HISTORY_MAX_MINUTES = 1440

    /** Fact T2, applied to history percents. */
    const val HISTORY_MAX_PERCENT = TEMP_BASAL_MAX_PERCENT
}
