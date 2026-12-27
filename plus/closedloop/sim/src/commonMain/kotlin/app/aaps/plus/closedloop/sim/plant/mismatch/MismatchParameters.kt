package app.aaps.plus.closedloop.sim.plant.mismatch

import app.aaps.core.data.configuration.Constants

/**
 * Single unit boundary between Basis A ODE states (mmol, mmol/L, mU, mU/min, min, L, kg) and the
 * AAPS harness boundary (mg/dL, U/h, U, g CHO).
 *
 * Uses AAPS's canonical [Constants.MMOLL_TO_MGDL] (`18.01559`, anhydrous D-glucose molar mass
 * `180.1559 g/mol`) and derives `M0 = 1000 / 180.1559 ≈ 5.550748 mmol/g` from the same molar mass
 * rather than mixing EQ-PUB-MATH-0001's rounded `18.0` / `5.55556` pair (0.087% difference).
 */
object MismatchUnits {

    const val MMOLL_TO_MGDL: Double = Constants.MMOLL_TO_MGDL
    const val GLUCOSE_MOLAR_MASS_G_PER_MOL: Double = 10.0 * MMOLL_TO_MGDL
    const val M0_MMOL_PER_G: Double = 1000.0 / GLUCOSE_MOLAR_MASS_G_PER_MOL

    // Historical rounded values cited in EQ-PUB-MATH-0001 (Pompa Table 3 / Murphy 2011), kept for
    // documentation and boundary-consistency assertions only — never mixed into ODE calculations.
    const val EQ0001_ROUNDED_MMOLL_TO_MGDL: Double = 18.0
    const val EQ0001_ROUNDED_M0_MMOL_PER_G: Double = 5.55556

    fun mgdlToMmol(mgdl: Double): Double = mgdl / MMOLL_TO_MGDL

    fun mmolToMgdl(mmol: Double): Double = mmol * MMOLL_TO_MGDL

    fun uPerHourToMuPerMin(uPerHour: Double): Double = uPerHour * 1000.0 / 60.0

    fun muPerMinToUPerHour(muPerMin: Double): Double = muPerMin * 60.0 / 1000.0

    fun bolusUnitsToMu(units: Double): Double = units * 1000.0

    fun gramsToMmol(grams: Double): Double = grams * M0_MMOL_PER_G
}

/**
 * Physiological parameter set for [WilinskaMismatchPlant] (`"aapsplus-mismatch-v1"`), pinned to
 * EQ-PUB-MATH-0003 through EQ-PUB-MATH-0008 in `docs/closed-loop/inherited/equations.jsonl`.
 */
data class WilinskaMismatchParameters(
    val bwKg: Double,
    // EQ-PUB-MATH-0003: Wilinska 2005 dual-channel s.c. absorption with Michaelis-Menten local degradation
    val kSlowFraction: Double,
    val kIa1PerMin: Double,
    val kIa2PerMin: Double,
    val kEPerMin: Double,
    val vMaxLdMuPerMin: Double,
    val kMLdMu: Double,
    val vIPerKgL: Double,
    // EQ-PUB-MATH-0004: Remote insulin action
    val sItPerMinPerMuL: Double,
    val sIdPerMinPerMuL: Double,
    val sIePerMuL: Double,
    val kA1PerMin: Double,
    val kA2PerMin: Double,
    val kA3PerMin: Double,
    // EQ-PUB-MATH-0005: Two-compartment glucose kinetics with EGP clamp
    val egp0PerKgMmolPerMin: Double,
    val f01PerKgMmolPerMin: Double,
    val k12PerMin: Double,
    val vGPerKgL: Double,
    // EQ-PUB-MATH-0006: Cambridge-simulator / Wilinska 2010 flux & renal variant
    val rThrMmolL: Double,
    val rClPerMin: Double,
    // EQ-PUB-MATH-0007: Gut absorption with Wilinska 2010 mass-conserving ceiling
    val aG: Double,
    val tMaxGMin: Double,
    val uGCeilPerKgMmolPerMin: Double,
    // EQ-PUB-MATH-0008: Interstitial compartment
    val kAIntPerMin: Double
) {

    val vIL: Double get() = vIPerKgL * bwKg
    val vGL: Double get() = vGPerKgL * bwKg
    val egp0MmolPerMin: Double get() = egp0PerKgMmolPerMin * bwKg
    val f01MmolPerMin: Double get() = f01PerKgMmolPerMin * bwKg
    val uGCeilMmolPerMin: Double get() = uGCeilPerKgMmolPerMin * bwKg

    init {
        requireFinitePositive("bwKg", bwKg)
        require(kSlowFraction.isFinite() && kSlowFraction > 0.0 && kSlowFraction < 1.0) {
            "kSlowFraction (K) must be in (0, 1): $kSlowFraction"
        }
        requireFinitePositive("kIa1PerMin", kIa1PerMin)
        requireFinitePositive("kIa2PerMin", kIa2PerMin)
        requireFinitePositive("kEPerMin", kEPerMin)
        require(vMaxLdMuPerMin.isFinite() && vMaxLdMuPerMin >= 0.0) {
            "vMaxLdMuPerMin must be finite and >= 0: $vMaxLdMuPerMin"
        }
        requireFinitePositive("kMLdMu", kMLdMu)
        requireFinitePositive("vIPerKgL", vIPerKgL)

        requireFinitePositive("sItPerMinPerMuL", sItPerMinPerMuL)
        requireFinitePositive("sIdPerMinPerMuL", sIdPerMinPerMuL)
        requireFinitePositive("sIePerMuL", sIePerMuL)
        requireFinitePositive("kA1PerMin", kA1PerMin)
        requireFinitePositive("kA2PerMin", kA2PerMin)
        requireFinitePositive("kA3PerMin", kA3PerMin)

        // Guard against the dropped-zero EGP0 misprint (0.161 vs 0.0161 mmol/kg/min, CLM-PUB-MATH-0017).
        require(egp0PerKgMmolPerMin.isFinite() && egp0PerKgMmolPerMin in MIN_EGP0_PER_KG..MAX_EGP0_PER_KG) {
            "egp0PerKgMmolPerMin=$egp0PerKgMmolPerMin outside physiological range $MIN_EGP0_PER_KG..$MAX_EGP0_PER_KG " +
                "(rejects Pompa's misprinted 0.161 mmol/kg/min; expected ~0.0158-0.0169)"
        }
        requireFinitePositive("f01PerKgMmolPerMin", f01PerKgMmolPerMin)
        requireFinitePositive("k12PerMin", k12PerMin)
        requireFinitePositive("vGPerKgL", vGPerKgL)

        requireFinitePositive("rThrMmolL", rThrMmolL)
        // EQ-PUB-MATH-0006 statement 2: negative R_cl reverses renal flux and creates glucose.
        require(rClPerMin.isFinite() && rClPerMin >= 0.0) {
            "rClPerMin must be finite and >= 0: $rClPerMin"
        }

        require(aG.isFinite() && aG > 0.0 && aG <= 1.2) {
            "aG (bioavailability) must be in (0, 1.2]: $aG"
        }
        requireFinitePositive("tMaxGMin", tMaxGMin)
        requireFinitePositive("uGCeilPerKgMmolPerMin", uGCeilPerKgMmolPerMin)
        requireFinitePositive("kAIntPerMin", kAIntPerMin)
    }

    companion object {

        const val MIN_EGP0_PER_KG: Double = 0.005
        const val MAX_EGP0_PER_KG: Double = 0.04

        private fun requireFinitePositive(name: String, value: Double) {
            require(value.isFinite() && value > 0.0) { "$name must be finite and > 0: $value" }
        }

        /**
         * Published reference adult subject from Paoletti / Jacobs (`SRC-PUB-MATH-0009` Table 2,
         * `BW = 75 kg`).
         */
        fun jacobsReference(): WilinskaMismatchParameters = WilinskaMismatchParameters(
            bwKg = 75.0,
            kSlowFraction = 0.7958,
            kIa1PerMin = 0.0113,
            kIa2PerMin = 0.0197,
            kEPerMin = 0.1735,
            vMaxLdMuPerMin = 2.9639,
            kMLdMu = 47.5305,
            vIPerKgL = 0.1443,
            sItPerMinPerMuL = 0.0046,
            sIdPerMinPerMuL = 0.0006,
            sIePerMuL = 0.0384,
            kA1PerMin = 0.007,
            kA2PerMin = 0.0331,
            kA3PerMin = 0.0308,
            egp0PerKgMmolPerMin = 0.0158,
            f01PerKgMmolPerMin = 0.0104,
            k12PerMin = 0.0793,
            vGPerKgL = 0.1797,
            rThrMmolL = 9.0,
            rClPerMin = 0.003,
            aG = 0.8121,
            tMaxGMin = 48.8385,
            uGCeilPerKgMmolPerMin = 0.0275,
            kAIntPerMin = 0.025
        )
    }
}

/**
 * 12-state continuous Basis A state vector for [WilinskaMismatchPlant].
 */
data class WilinskaMismatchState(
    val q1a: Double, // mU   (slow s.c. depot 1)
    val q1b: Double, // mU   (fast s.c. depot)
    val q2i: Double, // mU   (slow s.c. depot 2)
    val q3: Double,  // mU   (plasma insulin mass; I = q3 / V_I)
    val x1: Double,  // 1/min (distribution/transport insulin action)
    val x2: Double,  // 1/min (disposal insulin action)
    val x3: Double,  // -     (EGP suppression insulin action)
    val q1: Double,  // mmol  (accessible glucose mass; G = q1 / V_G)
    val q2: Double,  // mmol  (non-accessible glucose mass)
    val d1: Double,  // mmol  (gut compartment 1)
    val d2: Double,  // mmol  (gut compartment 2)
    val c: Double    // mmol/L (interstitial glucose concentration)
) {

    fun plasmaGlucoseMmol(params: WilinskaMismatchParameters): Double = q1 / params.vGL

    fun plasmaInsulinMuPerL(params: WilinskaMismatchParameters): Double = q3 / params.vIL

    fun allFinite(): Boolean =
        q1a.isFinite() && q1b.isFinite() && q2i.isFinite() && q3.isFinite() &&
            x1.isFinite() && x2.isFinite() && x3.isFinite() &&
            q1.isFinite() && q2.isFinite() && d1.isFinite() && d2.isFinite() && c.isFinite()

    fun minComponent(): Double = minOf(
        minOf(minOf(q1a, q1b), minOf(q2i, q3)),
        minOf(minOf(x1, x2), minOf(x3, q1)),
        minOf(minOf(q2, d1), minOf(d2, c))
    )

    fun maxAbsComponent(): Double = maxOf(
        maxOf(maxOf(kotlin.math.abs(q1a), kotlin.math.abs(q1b)), maxOf(kotlin.math.abs(q2i), kotlin.math.abs(q3))),
        maxOf(maxOf(kotlin.math.abs(x1), kotlin.math.abs(x2)), maxOf(kotlin.math.abs(x3), kotlin.math.abs(q1))),
        maxOf(maxOf(kotlin.math.abs(q2), kotlin.math.abs(d1)), maxOf(kotlin.math.abs(d2), kotlin.math.abs(c)))
    )
}
