package app.aaps.pump.ypsopump.emulator

/**
 * What the emulated pump accepts, from docs/ypsopump-protocol.md. Kept apart from the protocol module's `YpsoLimits`,
 * which are what a driver's encoder accepts, so that a change there cannot move the pump's.
 */
internal object PumpLimits {

    const val BOLUS_STEP_CENTI_UNITS = 10

    // The manual's limit for every kind; a standard bolus above it got 130 from a pump.
    const val BOLUS_MAX_CENTI_UNITS = 3000

    const val EXTENDED_BOLUS_MIN_MINUTES = 15
    const val EXTENDED_BOLUS_MAX_MINUTES = 720
    const val EXTENDED_BOLUS_MINUTE_STEP = 15

    const val TEMP_BASAL_MAX_PERCENT = 500
    const val TEMP_BASAL_MIN_MINUTES = 15
    const val TEMP_BASAL_MAX_MINUTES = 1440

    const val EVENT_RING_SIZE = 3000
    const val ALARM_RING_SIZE = 200
    const val SYSTEM_RING_SIZE = 600

    // Chosen: no source records which years the pump takes.
    val YEARS = 2000..2099

    // What the menu takes for an hour, in centi-units per hour.
    val HOURLY_RATES: Set<Int> = setOf(0) + (2..100) + (100..200 step 2) + (200..1500 step 10) + (1500..4000 step 50)
}
