package app.aaps.plus.closedloop.core.model

import app.aaps.plus.closedloop.core.HovorkaUnits
import kotlin.math.abs

object HovorkaSteadyStateSolver {

    private const val MAX_BRACKET_MMOL_L: Double = 1.0e7

    fun solveForTargetGlucose(params: HovorkaParameters, targetGlucoseMmol: Double): HovorkaFastingSteadyState {
        require(targetGlucoseMmol.isFinite() && targetGlucoseMmol > 0.0) {
            "targetGlucoseMmol must be finite > 0: $targetGlucoseMmol"
        }
        val g = targetGlucoseMmol
        val q1 = params.vGL * g
        val f01c = HovorkaModel.insulinIndependentFlux(g, params)
        val renal = HovorkaModel.renalClearance(g, params)

        fun residualForInsulin(insulinMmolL: Double): Double {
            val x1 = params.sItPerMinPerMuL * insulinMmolL
            val x2 = params.sIdPerMinPerMuL * insulinMmolL
            val x3 = params.sIePerMuL * insulinMmolL
            val q2 = x1 * q1 / (params.k12PerMin + x2)
            return -f01c - renal - x1 * q1 + params.k12PerMin * q2 + HovorkaModel.egp(x3, params)
        }

        val insulin: Double = if (residualForInsulin(0.0) <= 0.0) {
            0.0
        } else {
            var lo = 0.0
            var hi = 100.0
            while (residualForInsulin(hi) > 0.0) {
                hi *= 2.0
                check(hi <= MAX_BRACKET_MMOL_L) { "Unable to bracket fasting insulin at G=$g" }
            }
            bisectFastingInsulin(lo, hi) { residualForInsulin(it) }
        }

        val basalMuPerMin = params.kEPerMin * params.vIL * insulin
        val s = basalMuPerMin * params.tMaxIMin
        val x1 = params.sItPerMinPerMuL * insulin
        val x2 = params.sIdPerMinPerMuL * insulin
        val x3 = params.sIePerMuL * insulin
        val q2 = x1 * q1 / (params.k12PerMin + x2)
        val state = HovorkaState(
            s1 = s,
            s2 = s,
            i = insulin,
            x1 = x1,
            x2 = x2,
            x3 = x3,
            q1 = q1,
            q2 = q2,
            d1 = 0.0,
            d2 = 0.0,
            c = g
        )
        val derivatives = HovorkaModel.derivatives(state, params, basalMuPerMin)
        return HovorkaFastingSteadyState(
            targetGlucoseMmol = g,
            basalMuPerMin = basalMuPerMin,
            basalUph = HovorkaUnits.muPerMinToUPerHour(basalMuPerMin),
            state = state,
            maxStateResidual = derivatives.maxAbsComponent(),
            glucoseFluxResidualMmolPerMin = abs(derivatives.q1)
        )
    }

    fun solveGlucoseForBasal(params: HovorkaParameters, basalUph: Double): Double {
        require(basalUph.isFinite() && basalUph >= 0.0) { "basalUph must be finite >= 0: $basalUph" }
        val uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph)
        val insulin = uMuPerMin / (params.kEPerMin * params.vIL)
        val x1 = params.sItPerMinPerMuL * insulin
        val x2 = params.sIdPerMinPerMuL * insulin
        val x3 = params.sIePerMuL * insulin
        val egp = HovorkaModel.egp(x3, params)

        fun residual(g: Double): Double {
            val q1 = params.vGL * g
            val q2 = x1 * q1 / (params.k12PerMin + x2)
            return -HovorkaModel.insulinIndependentFlux(g, params) - HovorkaModel.renalClearance(g, params) -
                x1 * q1 + params.k12PerMin * q2 + egp
        }

        if (residual(0.0) <= 0.0) return 0.0
        var lo = 0.0
        var hi = 20.0
        while (residual(hi) > 0.0) {
            hi *= 2.0
            check(hi <= MAX_BRACKET_MMOL_L) { "Unable to bracket steady-state glucose at basal=$basalUph" }
        }
        return bisectMonotoneDecreasing(lo, hi) { residual(it) }
    }

    fun solveEquilibriumForBasalAndGlucose(
        params: HovorkaParameters,
        basalUph: Double,
        glucoseMmol: Double
    ): HovorkaState {
        require(basalUph.isFinite() && basalUph >= 0.0) { "basalUph must be finite >= 0: $basalUph" }
        require(glucoseMmol.isFinite() && glucoseMmol >= 0.0) {
            "glucoseMmol must be finite >= 0: $glucoseMmol"
        }
        val uMuPerMin = HovorkaUnits.uPerHourToMuPerMin(basalUph)
        val s = uMuPerMin * params.tMaxIMin
        val insulin = uMuPerMin / (params.kEPerMin * params.vIL)
        val x1 = params.sItPerMinPerMuL * insulin
        val x2 = params.sIdPerMinPerMuL * insulin
        val x3 = params.sIePerMuL * insulin
        val q1 = params.vGL * glucoseMmol
        val q2 = x1 * q1 / (params.k12PerMin + x2)
        return HovorkaState(
            s1 = s,
            s2 = s,
            i = insulin,
            x1 = x1,
            x2 = x2,
            x3 = x3,
            q1 = q1,
            q2 = q2,
            d1 = 0.0,
            d2 = 0.0,
            c = glucoseMmol
        )
    }

    private fun bisectFastingInsulin(lo: Double, hi: Double, residual: (Double) -> Double): Double {
        var low = lo
        var high = hi
        var iterations = 0
        while (iterations < 200) {
            val mid = 0.5 * (low + high)
            if (mid == low || mid == high) break
            if (residual(mid) > 0.0) low = mid else high = mid
            iterations++
        }
        val mid = 0.5 * (low + high)
        return listOf(low, mid, high).minByOrNull { abs(residual(it)) } ?: mid
    }

    private fun bisectMonotoneDecreasing(lo: Double, hi: Double, decreasingResidual: (Double) -> Double): Double {
        var low = lo
        var high = hi
        var iterations = 0
        while (iterations < 200) {
            val mid = 0.5 * (low + high)
            if (mid == low || mid == high) break
            if (decreasingResidual(mid) > 0.0) low = mid else high = mid
            iterations++
        }
        return 0.5 * (low + high)
    }
}
