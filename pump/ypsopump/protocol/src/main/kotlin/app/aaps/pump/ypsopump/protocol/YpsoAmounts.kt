package app.aaps.pump.ypsopump.protocol

import kotlin.math.roundToLong

object YpsoAmounts {

    /**
     * Rounds to the nearest 0.01 U first, so a value a float error away from a step lands on it, then to
     * the nearest bolus step. A value exactly between two steps goes to the lower one.
     */
    fun bolusCentiUnits(units: Double): YpsoEncoding<Int> {
        if (!units.isFinite() || units < 0.0) return YpsoEncoding.Refused("$units U is not a deliverable amount")
        if (units > Int.MAX_VALUE / 100.0) return YpsoEncoding.Refused("$units U is out of range")
        val centi = (units * 100.0).roundToLong()
        val steps = centi / YpsoLimits.BOLUS_STEP_CENTI_UNITS
        val remainder = centi % YpsoLimits.BOLUS_STEP_CENTI_UNITS
        val rounded = if (remainder * 2 > YpsoLimits.BOLUS_STEP_CENTI_UNITS) steps + 1 else steps
        return YpsoEncoding.Ok((rounded * YpsoLimits.BOLUS_STEP_CENTI_UNITS).toInt())
    }
}
