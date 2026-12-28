package app.aaps.plus.closedloop.core.model

import kotlin.math.abs

/**
 * Hovorka 2004 11-state physiological predictor parameters in canonical Basis A units.
 */
data class HovorkaParameters(
    val bwKg: Double,
    val tMaxIMin: Double = 55.0,
    val kEPerMin: Double = 0.138,
    val vIPerKgL: Double = 0.12,
    val kA1PerMin: Double = 0.006,
    val kA2PerMin: Double = 0.06,
    val kA3PerMin: Double = 0.03,
    val sItPerMinPerMuL: Double = 18.41e-4,
    val sIdPerMinPerMuL: Double = 5.05e-4,
    val sIePerMuL: Double = 0.019,
    val k12PerMin: Double = 0.066,
    val vGPerKgL: Double = 0.16,
    val egp0PerKgMmolPerMin: Double = 0.0169,
    val f01PerKgMmolPerMin: Double = 0.0111,
    val aG: Double = 0.80,
    val tMaxGMin: Double = 40.0,
    val kAIntPerMin: Double = 0.20,
    val renalThresholdMmolL: Double = 9.0,
    val renalClearancePerMin: Double = 0.003,
    val f01ThresholdMmolL: Double = 4.5
) {

    val vIL: Double get() = vIPerKgL * bwKg
    val vGL: Double get() = vGPerKgL * bwKg
    val egp0MmolPerMin: Double get() = egp0PerKgMmolPerMin * bwKg
    val f01MmolPerMin: Double get() = f01PerKgMmolPerMin * bwKg
    val kB1: Double get() = kA1PerMin * sItPerMinPerMuL
    val kB2: Double get() = kA2PerMin * sIdPerMinPerMuL
    val kB3: Double get() = kA3PerMin * sIePerMuL

    init {
        require(bwKg.isFinite() && bwKg in MIN_BW_KG..MAX_BW_KG) {
            "bwKg must be finite in $MIN_BW_KG..$MAX_BW_KG: $bwKg"
        }
        requirePositive("tMaxIMin", tMaxIMin)
        requirePositive("kEPerMin", kEPerMin)
        requirePositive("vIPerKgL", vIPerKgL)
        requirePositive("kA1PerMin", kA1PerMin)
        requirePositive("kA2PerMin", kA2PerMin)
        requirePositive("kA3PerMin", kA3PerMin)
        requirePositive("sItPerMinPerMuL", sItPerMinPerMuL)
        requirePositive("sIdPerMinPerMuL", sIdPerMinPerMuL)
        requirePositive("sIePerMuL", sIePerMuL)
        requirePositive("k12PerMin", k12PerMin)
        requirePositive("vGPerKgL", vGPerKgL)
        // Guard against Pompa's dropped-zero EGP0 misprint (0.161 vs 0.0161 mmol/kg/min).
        require(egp0PerKgMmolPerMin.isFinite() && egp0PerKgMmolPerMin in MIN_EGP0_PER_KG..MAX_EGP0_PER_KG) {
            "egp0PerKgMmolPerMin=$egp0PerKgMmolPerMin outside $MIN_EGP0_PER_KG..$MAX_EGP0_PER_KG"
        }
        requirePositive("f01PerKgMmolPerMin", f01PerKgMmolPerMin)
        require(aG.isFinite() && aG > 0.0 && aG <= 1.5) { "aG must be finite in (0, 1.5]: $aG" }
        requirePositive("tMaxGMin", tMaxGMin)
        requirePositive("kAIntPerMin", kAIntPerMin)
        requirePositive("renalThresholdMmolL", renalThresholdMmolL)
        require(renalClearancePerMin.isFinite() && renalClearancePerMin >= 0.0) {
            "renalClearancePerMin must be finite >= 0: $renalClearancePerMin"
        }
        requirePositive("f01ThresholdMmolL", f01ThresholdMmolL)
    }

    companion object {

        const val MIN_BW_KG: Double = 10.0
        const val MAX_BW_KG: Double = 300.0
        const val MIN_TDD_UNITS: Double = 5.0
        const val MAX_TDD_UNITS: Double = 350.0
        const val MIN_EGP0_PER_KG: Double = 0.004
        const val MAX_EGP0_PER_KG: Double = 0.05

        private fun requirePositive(name: String, v: Double) {
            require(v.isFinite() && v > 0.0) { "$name must be finite > 0: $v" }
        }
    }
}

/**
 * 11-state continuous Basis A state vector for the Hovorka 2004 predictor with interstitial lag.
 */
data class HovorkaState(
    val s1: Double,
    val s2: Double,
    val i: Double,
    val x1: Double,
    val x2: Double,
    val x3: Double,
    val q1: Double,
    val q2: Double,
    val d1: Double,
    val d2: Double,
    val c: Double
) {

    fun plasmaGlucoseMmol(params: HovorkaParameters): Double = q1 / params.vGL

    fun allFinite(): Boolean =
        s1.isFinite() && s2.isFinite() && i.isFinite() &&
            x1.isFinite() && x2.isFinite() && x3.isFinite() &&
            q1.isFinite() && q2.isFinite() &&
            d1.isFinite() && d2.isFinite() && c.isFinite()

    fun minComponent(): Double = minOf(
        minOf(minOf(s1, s2), minOf(i, x1)),
        minOf(minOf(x2, x3), minOf(q1, q2)),
        minOf(d1, minOf(d2, c))
    )

    fun maxAbsComponent(): Double = maxOf(
        maxOf(maxOf(abs(s1), abs(s2)), maxOf(abs(i), abs(x1))),
        maxOf(maxOf(abs(x2), abs(x3)), maxOf(abs(q1), abs(q2))),
        maxOf(abs(d1), maxOf(abs(d2), abs(c)))
    )

    fun toDoubleArray(dst: DoubleArray = DoubleArray(STATE_DIM)): DoubleArray {
        dst[IDX_S1] = s1
        dst[IDX_S2] = s2
        dst[IDX_I] = i
        dst[IDX_X1] = x1
        dst[IDX_X2] = x2
        dst[IDX_X3] = x3
        dst[IDX_Q1] = q1
        dst[IDX_Q2] = q2
        dst[IDX_D1] = d1
        dst[IDX_D2] = d2
        dst[IDX_C] = c
        return dst
    }

    companion object {

        const val STATE_DIM: Int = 11
        const val IDX_S1: Int = 0
        const val IDX_S2: Int = 1
        const val IDX_I: Int = 2
        const val IDX_X1: Int = 3
        const val IDX_X2: Int = 4
        const val IDX_X3: Int = 5
        const val IDX_Q1: Int = 6
        const val IDX_Q2: Int = 7
        const val IDX_D1: Int = 8
        const val IDX_D2: Int = 9
        const val IDX_C: Int = 10

        fun fromDoubleArray(src: DoubleArray): HovorkaState = HovorkaState(
            s1 = src[IDX_S1],
            s2 = src[IDX_S2],
            i = src[IDX_I],
            x1 = src[IDX_X1],
            x2 = src[IDX_X2],
            x3 = src[IDX_X3],
            q1 = src[IDX_Q1],
            q2 = src[IDX_Q2],
            d1 = src[IDX_D1],
            d2 = src[IDX_D2],
            c = src[IDX_C]
        )
    }
}

data class HovorkaFastingSteadyState(
    val targetGlucoseMmol: Double,
    val basalMuPerMin: Double,
    val basalUph: Double,
    val state: HovorkaState,
    val maxStateResidual: Double,
    val glucoseFluxResidualMmolPerMin: Double
)

// Insulin delivery is normalised to standard Units (mU) before entering the ODEs; concentration is
// validated metadata preserved for AAPS ICfg parity (e.g. 1.0 for U100, 2.0 for U200).
data class InsulinFormulation(
    val peakMinutes: Int,
    val diaHours: Double,
    val concentration: Double = 1.0
) {

    init {
        require(peakMinutes > 0) { "peakMinutes must be > 0: $peakMinutes" }
        require(diaHours.isFinite() && diaHours > 0.0) { "diaHours must be finite > 0: $diaHours" }
        require(concentration.isFinite() && concentration > 0.0) {
            "concentration must be finite > 0: $concentration"
        }
    }
}

data class MappedInsulinKinetics(
    val tMaxIMin: Double,
    val kA1PerMin: Double,
    val kA2PerMin: Double,
    val kA3PerMin: Double
)

data class SubjectPersonalizationInput(
    val bodyWeightKg: Double,
    val configuredTddUnits: Double,
    val scheduledBasalUph: Double,
    val isfMgdlPerU: Double,
    val carbRatioGPerU: Double,
    val targetGlucoseMgdl: Double,
    val insulinFormulation: InsulinFormulation
)

data class PersonalizedHovorkaPrior(
    val baseParameters: HovorkaParameters,
    val effectiveTddUnits: Double,
    val tddWasClamped: Boolean,
    val fastingSteadyState: HovorkaFastingSteadyState
)
