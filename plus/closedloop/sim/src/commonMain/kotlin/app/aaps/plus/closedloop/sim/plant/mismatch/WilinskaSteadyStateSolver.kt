package app.aaps.plus.closedloop.sim.plant.mismatch

import kotlin.math.max
import kotlin.math.sqrt

data class FastingSteadyState(
    val targetGlucoseMmol: Double,
    val basalMuPerMin: Double,
    val basalUph: Double,
    val state: WilinskaMismatchState,
    val maxStateResidual: Double,
    val glucoseFluxResidualMmolPerMin: Double
)

data class FeasibilityScreenResult(
    val passed: Boolean,
    val zeroInsulinSteadyGlucoseMgdl: Double,
    val highInsulinSteadyGlucoseMgdl: Double
)

/**
 * Exact nonlinear steady-state solver and ODE right-hand side for [WilinskaMismatchPlant]
 * (EQ-PUB-MATH-0003 through EQ-PUB-MATH-0009).
 */
object WilinskaSteadyStateSolver {

    const val FEASIBILITY_MIN_ZERO_INSULIN_MGDL: Double = 300.0
    const val FEASIBILITY_MAX_HIGH_INSULIN_MGDL: Double = 100.0
    const val FEASIBILITY_HIGH_INSULIN_UPH: Double = 15.0

    /**
     * Evaluates the 12-state continuous ODE derivatives (per minute) in Basis A units.
     */
    fun derivatives(
        state: WilinskaMismatchState,
        params: WilinskaMismatchParameters,
        iotaMuPerMin: Double,
        sensitivityFactor: Double = 1.0
    ): WilinskaMismatchState {
        val q1a = max(0.0, state.q1a)
        val q1b = max(0.0, state.q1b)
        val q2i = max(0.0, state.q2i)
        val q3 = max(0.0, state.q3)
        val x1 = max(0.0, state.x1)
        val x2 = max(0.0, state.x2)
        val x3 = max(0.0, state.x3)
        val q1 = max(0.0, state.q1)
        val q2 = max(0.0, state.q2)
        val d1 = max(0.0, state.d1)
        val d2 = max(0.0, state.d2)
        val c = max(0.0, state.c)

        // EQ-PUB-MATH-0003: dual-channel s.c. insulin absorption + Michaelis-Menten local degradation
        val deg1a = params.vMaxLdMuPerMin * q1a / (params.kMLdMu + q1a)
        val deg1b = params.vMaxLdMuPerMin * q1b / (params.kMLdMu + q1b)
        val dq1a = params.kSlowFraction * iotaMuPerMin - params.kIa1PerMin * q1a - deg1a
        val dq1b = (1.0 - params.kSlowFraction) * iotaMuPerMin - params.kIa2PerMin * q1b - deg1b
        val dq2i = params.kIa1PerMin * q1a - params.kIa1PerMin * q2i
        val dq3 = params.kIa1PerMin * q2i + params.kIa2PerMin * q1b - params.kEPerMin * q3
        val plasmaI = q3 / params.vIL

        // EQ-PUB-MATH-0004: remote insulin action with sensitivity shift s
        val effI = sensitivityFactor * plasmaI
        val dx1 = params.kA1PerMin * (-x1 + params.sItPerMinPerMuL * effI)
        val dx2 = params.kA2PerMin * (-x2 + params.sIdPerMinPerMuL * effI)
        val dx3 = params.kA3PerMin * (-x3 + params.sIePerMuL * effI)

        // EQ-PUB-MATH-0007: gut absorption with Wilinska 2010 mass-conserving flux ceiling
        val uGRaw = d2 / params.tMaxGMin
        val uGMax = params.uGCeilMmolPerMin
        val tEff = if (uGRaw > uGMax && uGMax > 0.0) d2 / uGMax else params.tMaxGMin
        val uG = if (tEff > 0.0) d2 / tEff else 0.0
        val dd1 = -d1 / params.tMaxGMin
        val dd2 = d1 / params.tMaxGMin - uG

        // EQ-PUB-MATH-0006: Cambridge-simulator flux & renal clearance
        val g = q1 / params.vGL
        val f01c = insulinIndependentFlux(g, params)
        val fR = renalClearance(g, params)

        // EQ-PUB-MATH-0005: two-compartment glucose kinetics with EGP >= 0 clamp
        val egp = max(0.0, params.egp0MmolPerMin * (1.0 - x3))
        val dq1 = -f01c - fR - x1 * q1 + params.k12PerMin * q2 + egp + uG
        val dq2 = x1 * q1 - (params.k12PerMin + x2) * q2

        // EQ-PUB-MATH-0008: interstitial glucose
        val dc = params.kAIntPerMin * (g - c)

        return WilinskaMismatchState(
            q1a = dq1a,
            q1b = dq1b,
            q2i = dq2i,
            q3 = dq3,
            x1 = dx1,
            x2 = dx2,
            x3 = dx3,
            q1 = dq1,
            q2 = dq2,
            d1 = dd1,
            d2 = dd2,
            c = dc
        )
    }

    fun insulinIndependentFlux(gMmolL: Double, params: WilinskaMismatchParameters): Double {
        val g = max(0.0, gMmolL)
        return (params.f01MmolPerMin / 0.85) * g / (g + 1.0)
    }

    fun renalClearance(gMmolL: Double, params: WilinskaMismatchParameters): Double =
        if (gMmolL >= params.rThrMmolL) {
            params.rClPerMin * (gMmolL - params.rThrMmolL) * params.vGL
        } else {
            0.0
        }

    /**
     * Exact closed-form equilibrium mass `Q >= 0` for one s.c. absorption channel with input rate
     * `r [mU/min]`, absorption rate `k [1/min]`, and Michaelis-Menten local degradation `(V_maxLD, k_mLD)`:
     * `k * Q + V_maxLD * Q / (k_mLD + Q) = r`.
     */
    fun solveChannelEquilibriumMass(
        inputRateMuPerMin: Double,
        absorptionRatePerMin: Double,
        vMaxLdMuPerMin: Double,
        kMLdMu: Double
    ): Double {
        if (inputRateMuPerMin <= 0.0) return 0.0
        if (vMaxLdMuPerMin == 0.0) return inputRateMuPerMin / absorptionRatePerMin
        val b = absorptionRatePerMin * kMLdMu + vMaxLdMuPerMin - inputRateMuPerMin
        val disc = sqrt(b * b + 4.0 * absorptionRatePerMin * inputRateMuPerMin * kMLdMu)
        return if (b >= 0.0) {
            (2.0 * inputRateMuPerMin * kMLdMu) / (b + disc)
        } else {
            (-b + disc) / (2.0 * absorptionRatePerMin)
        }
    }

    /**
     * Solves `F(x0, u_b, D=0) = 0` for the unique fasting steady state at target plasma glucose
     * [targetGlucoseMmol], including Michaelis-Menten local degradation in both s.c. channels.
     */
    fun solveForTargetGlucose(
        params: WilinskaMismatchParameters,
        targetGlucoseMmol: Double
    ): FastingSteadyState {
        require(targetGlucoseMmol.isFinite() && targetGlucoseMmol > 0.0) {
            "targetGlucoseMmol must be finite and > 0: $targetGlucoseMmol"
        }

        val q1 = params.vGL * targetGlucoseMmol
        val f01c = insulinIndependentFlux(targetGlucoseMmol, params)
        val fR = renalClearance(targetGlucoseMmol, params)

        fun glucoseNetFlux(plasmaI: Double): Double {
            val egp = max(0.0, params.egp0MmolPerMin * (1.0 - params.sIePerMuL * plasmaI))
            val x1 = params.sItPerMinPerMuL * plasmaI
            val x2 = params.sIdPerMinPerMuL * plasmaI
            val disposal = x1 * q1 * x2 / (params.k12PerMin + x2)
            return egp - f01c - fR - disposal
        }

        val zeroFlux = glucoseNetFlux(0.0)
        require(zeroFlux >= 0.0) {
            "No non-negative basal equilibrium exists at G*=$targetGlucoseMmol mmol/L " +
                "(zero-insulin net glucose flux=$zeroFlux mmol/min < 0)"
        }

        // Bisection on strictly decreasing glucoseNetFlux(I).
        var loI = 0.0
        var hiI = 1.0
        while (glucoseNetFlux(hiI) > 0.0 && hiI < 1e9) {
            hiI *= 2.0
        }
        require(glucoseNetFlux(hiI) <= 0.0) {
            "Failed to bracket fasting plasma insulin at G*=$targetGlucoseMmol mmol/L"
        }
        repeat(90) {
            val mid = 0.5 * (loI + hiI)
            if (glucoseNetFlux(mid) > 0.0) loI = mid else hiI = mid
        }
        val plasmaIb = 0.5 * (loI + hiI)

        val q3 = params.vIL * plasmaIb
        val uIRequired = params.kEPerMin * q3

        fun plasmaAppearanceForIota(iota: Double): Double {
            val q1a = solveChannelEquilibriumMass(
                params.kSlowFraction * iota,
                params.kIa1PerMin,
                params.vMaxLdMuPerMin,
                params.kMLdMu
            )
            val q1b = solveChannelEquilibriumMass(
                (1.0 - params.kSlowFraction) * iota,
                params.kIa2PerMin,
                params.vMaxLdMuPerMin,
                params.kMLdMu
            )
            return params.kIa1PerMin * q1a + params.kIa2PerMin * q1b
        }

        // Bisection on strictly increasing plasmaAppearanceForIota(iota).
        var loIota = 0.0
        var hiIota = max(1.0, uIRequired + 2.0 * params.vMaxLdMuPerMin + 1.0)
        while (plasmaAppearanceForIota(hiIota) < uIRequired && hiIota < 1e9) {
            hiIota *= 2.0
        }
        require(plasmaAppearanceForIota(hiIota) >= uIRequired) {
            "Failed to bracket basal infusion rate for U_I=$uIRequired mU/min"
        }
        repeat(90) {
            val mid = 0.5 * (loIota + hiIota)
            if (plasmaAppearanceForIota(mid) < uIRequired) loIota = mid else hiIota = mid
        }
        val iotaB = 0.5 * (loIota + hiIota)

        val q1a = solveChannelEquilibriumMass(
            params.kSlowFraction * iotaB,
            params.kIa1PerMin,
            params.vMaxLdMuPerMin,
            params.kMLdMu
        )
        val q1b = solveChannelEquilibriumMass(
            (1.0 - params.kSlowFraction) * iotaB,
            params.kIa2PerMin,
            params.vMaxLdMuPerMin,
            params.kMLdMu
        )
        val q2i = q1a
        val x1 = params.sItPerMinPerMuL * plasmaIb
        val x2 = params.sIdPerMinPerMuL * plasmaIb
        val x3 = params.sIePerMuL * plasmaIb
        val q2 = x1 * q1 / (params.k12PerMin + x2)

        val eqState = WilinskaMismatchState(
            q1a = q1a,
            q1b = q1b,
            q2i = q2i,
            q3 = q3,
            x1 = x1,
            x2 = x2,
            x3 = x3,
            q1 = q1,
            q2 = q2,
            d1 = 0.0,
            d2 = 0.0,
            c = targetGlucoseMmol
        )
        val resid = derivatives(eqState, params, iotaB)
        return FastingSteadyState(
            targetGlucoseMmol = targetGlucoseMmol,
            basalMuPerMin = iotaB,
            basalUph = MismatchUnits.muPerMinToUPerHour(iotaB),
            state = eqState,
            maxStateResidual = resid.maxAbsComponent(),
            glucoseFluxResidualMmolPerMin = kotlin.math.abs(resid.q1)
        )
    }

    /**
     * Solves for the unique steady-state plasma glucose `G_ss [mmol/L]` under a fixed constant
     * basal rate [basalUph] `[U/h]` with `D = 0`.
     */
    fun solveGlucoseForBasal(
        params: WilinskaMismatchParameters,
        basalUph: Double
    ): Double {
        require(basalUph.isFinite() && basalUph >= 0.0) {
            "basalUph must be finite and >= 0: $basalUph"
        }
        val iota = MismatchUnits.uPerHourToMuPerMin(basalUph)
        val q1a = solveChannelEquilibriumMass(
            params.kSlowFraction * iota,
            params.kIa1PerMin,
            params.vMaxLdMuPerMin,
            params.kMLdMu
        )
        val q1b = solveChannelEquilibriumMass(
            (1.0 - params.kSlowFraction) * iota,
            params.kIa2PerMin,
            params.vMaxLdMuPerMin,
            params.kMLdMu
        )
        val q3 = (params.kIa1PerMin * q1a + params.kIa2PerMin * q1b) / params.kEPerMin
        val plasmaI = q3 / params.vIL
        val x1 = params.sItPerMinPerMuL * plasmaI
        val x2 = params.sIdPerMinPerMuL * plasmaI
        val x3 = params.sIePerMuL * plasmaI
        val egp = max(0.0, params.egp0MmolPerMin * (1.0 - x3))
        val disposalSlope = x1 * x2 / (params.k12PerMin + x2) * params.vGL

        if (egp <= 0.0) return 0.0

        fun netFlux(g: Double): Double =
            egp - insulinIndependentFlux(g, params) - renalClearance(g, params) - disposalSlope * g

        var loG = 0.0
        var hiG = 10.0
        while (netFlux(hiG) > 0.0 && hiG < 1e6) {
            hiG *= 2.0
        }
        if (netFlux(hiG) > 0.0) {
            return Double.POSITIVE_INFINITY
        }
        repeat(90) {
            val mid = 0.5 * (loG + hiG)
            if (netFlux(mid) > 0.0) loG = mid else hiG = mid
        }
        return 0.5 * (loG + hiG)
    }

    /**
     * Paoletti / Jacobs physiological feasibility screen (`EQ-PUB-MATH-0009` statement 3):
     * steady-state BG `> 300 mg/dL` at `0 U/h`, and `< 100 mg/dL` at `15 U/h`.
     */
    fun evaluateFeasibilityScreen(params: WilinskaMismatchParameters): FeasibilityScreenResult {
        val gZeroMgdl = MismatchUnits.mmolToMgdl(solveGlucoseForBasal(params, 0.0))
        val gHighMgdl = MismatchUnits.mmolToMgdl(solveGlucoseForBasal(params, FEASIBILITY_HIGH_INSULIN_UPH))
        val passed = gZeroMgdl > FEASIBILITY_MIN_ZERO_INSULIN_MGDL &&
            gHighMgdl < FEASIBILITY_MAX_HIGH_INSULIN_MGDL
        return FeasibilityScreenResult(
            passed = passed,
            zeroInsulinSteadyGlucoseMgdl = gZeroMgdl,
            highInsulinSteadyGlucoseMgdl = gHighMgdl
        )
    }
}
