package app.aaps.plus.closedloop.core

import app.aaps.core.data.configuration.Constants

/**
 * Single unit boundary between Basis A ODE states (mmol, mmol/L, mU, mU/min, min, L, kg) and AAPS
 * therapy units (mg/dL, U/h, U, g CHO), anchored strictly to [Constants.MMOLL_TO_MGDL] (`18.01559`).
 */
object HovorkaUnits {

    const val MMOLL_TO_MGDL: Double = Constants.MMOLL_TO_MGDL
    const val GLUCOSE_MOLAR_MASS_G_PER_MOL: Double = 10.0 * MMOLL_TO_MGDL
    const val M0_MMOL_PER_G: Double = 1000.0 / GLUCOSE_MOLAR_MASS_G_PER_MOL

    fun mgdlToMmol(mgdl: Double): Double = mgdl / MMOLL_TO_MGDL

    fun mmolToMgdl(mmol: Double): Double = mmol * MMOLL_TO_MGDL

    fun uPerHourToMuPerMin(uPerHour: Double): Double = uPerHour * 1000.0 / 60.0

    fun muPerMinToUPerHour(muPerMin: Double): Double = muPerMin * 60.0 / 1000.0

    fun bolusUnitsToMu(units: Double): Double = units * 1000.0

    fun muToBolusUnits(mu: Double): Double = mu / 1000.0

    fun gramsToMmol(grams: Double): Double = grams * M0_MMOL_PER_G

    fun mmolToGrams(mmol: Double): Double = mmol / M0_MMOL_PER_G
}
