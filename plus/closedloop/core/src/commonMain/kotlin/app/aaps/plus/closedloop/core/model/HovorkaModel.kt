package app.aaps.plus.closedloop.core.model

import app.aaps.plus.closedloop.core.HovorkaUnits

object HovorkaModel {

    fun insulinIndependentFlux(gMmolL: Double, params: HovorkaParameters): Double {
        val g = maxOf(0.0, gMmolL)
        val threshold = params.f01ThresholdMmolL
        return if (g >= threshold) params.f01MmolPerMin else params.f01MmolPerMin * g / threshold
    }

    fun renalClearance(gMmolL: Double, params: HovorkaParameters): Double {
        val g = maxOf(0.0, gMmolL)
        return if (g >= params.renalThresholdMmolL) {
            params.renalClearancePerMin * (g - params.renalThresholdMmolL) * params.vGL
        } else {
            0.0
        }
    }

    fun egp(x3: Double, params: HovorkaParameters): Double =
        maxOf(0.0, params.egp0MmolPerMin * (1.0 - maxOf(0.0, x3)))

    fun derivatives(
        state: HovorkaState,
        params: HovorkaParameters,
        uMuPerMin: Double,
        glucoseFluxCorrectionMmolPerMin: Double = 0.0
    ): HovorkaState {
        val dst = DoubleArray(HovorkaState.STATE_DIM)
        derivativesInto(state.toDoubleArray(), params, uMuPerMin, glucoseFluxCorrectionMmolPerMin, dst)
        return HovorkaState.fromDoubleArray(dst)
    }

    fun derivativesInto(
        state: DoubleArray,
        params: HovorkaParameters,
        uMuPerMin: Double,
        glucoseFluxCorrectionMmolPerMin: Double,
        dst: DoubleArray
    ) {
        val s1 = state[HovorkaState.IDX_S1]
        val s2 = state[HovorkaState.IDX_S2]
        val i = state[HovorkaState.IDX_I]
        val x1 = state[HovorkaState.IDX_X1]
        val x2 = state[HovorkaState.IDX_X2]
        val x3 = state[HovorkaState.IDX_X3]
        val q1 = state[HovorkaState.IDX_Q1]
        val q2 = state[HovorkaState.IDX_Q2]
        val d1 = state[HovorkaState.IDX_D1]
        val d2 = state[HovorkaState.IDX_D2]
        val c = state[HovorkaState.IDX_C]

        val g = q1 / params.vGL
        val f01c = insulinIndependentFlux(g, params)
        val renal = renalClearance(g, params)
        val egp = egp(x3, params)

        dst[HovorkaState.IDX_S1] = uMuPerMin - s1 / params.tMaxIMin
        dst[HovorkaState.IDX_S2] = (s1 - s2) / params.tMaxIMin
        dst[HovorkaState.IDX_I] = s2 / (params.tMaxIMin * params.vIL) - params.kEPerMin * i
        dst[HovorkaState.IDX_X1] = -params.kA1PerMin * x1 + params.kB1 * i
        dst[HovorkaState.IDX_X2] = -params.kA2PerMin * x2 + params.kB2 * i
        dst[HovorkaState.IDX_X3] = -params.kA3PerMin * x3 + params.kB3 * i
        dst[HovorkaState.IDX_Q1] = -f01c - renal - x1 * q1 + params.k12PerMin * q2 + egp +
            d2 / params.tMaxGMin + glucoseFluxCorrectionMmolPerMin
        dst[HovorkaState.IDX_Q2] = x1 * q1 - (params.k12PerMin + x2) * q2
        dst[HovorkaState.IDX_D1] = -d1 / params.tMaxGMin
        dst[HovorkaState.IDX_D2] = (d1 - d2) / params.tMaxGMin
        dst[HovorkaState.IDX_C] = params.kAIntPerMin * (g - c)
    }
}

class Rk4Scratch {
    val k1: DoubleArray = DoubleArray(HovorkaState.STATE_DIM)
    val k2: DoubleArray = DoubleArray(HovorkaState.STATE_DIM)
    val k3: DoubleArray = DoubleArray(HovorkaState.STATE_DIM)
    val k4: DoubleArray = DoubleArray(HovorkaState.STATE_DIM)
    val tmp: DoubleArray = DoubleArray(HovorkaState.STATE_DIM)
}

object HovorkaIntegrator {

    fun step(
        state: HovorkaState,
        params: HovorkaParameters,
        durationMinutes: Double,
        uMuPerMin: Double,
        glucoseFluxCorrectionMmolPerMin: Double = 0.0,
        subSteps: Int = 2,
        bolusMuAtStart: Double = 0.0,
        mealGramsAtStart: Double = 0.0
    ): HovorkaState {
        require(bolusMuAtStart.isFinite() && bolusMuAtStart >= 0.0) {
            "bolusMuAtStart must be finite >= 0: $bolusMuAtStart"
        }
        require(mealGramsAtStart.isFinite() && mealGramsAtStart >= 0.0) {
            "mealGramsAtStart must be finite >= 0: $mealGramsAtStart"
        }
        val y = state.toDoubleArray()
        y[HovorkaState.IDX_S1] += bolusMuAtStart
        y[HovorkaState.IDX_D1] += params.aG * HovorkaUnits.gramsToMmol(mealGramsAtStart)
        integrate(
            state = y,
            params = params,
            durationMinutes = durationMinutes,
            uMuPerMin = uMuPerMin,
            glucoseFluxCorrectionMmolPerMin = glucoseFluxCorrectionMmolPerMin,
            subSteps = subSteps,
            scratch = Rk4Scratch()
        )
        return HovorkaState.fromDoubleArray(y)
    }

    fun stepInPlace(
        state: DoubleArray,
        params: HovorkaParameters,
        durationMinutes: Double,
        uMuPerMin: Double,
        glucoseFluxCorrectionMmolPerMin: Double = 0.0,
        subSteps: Int = 2,
        scratch: Rk4Scratch = Rk4Scratch()
    ) {
        require(state.size >= HovorkaState.STATE_DIM) {
            "state must have at least ${HovorkaState.STATE_DIM} entries: ${state.size}"
        }
        integrate(
            state = state,
            params = params,
            durationMinutes = durationMinutes,
            uMuPerMin = uMuPerMin,
            glucoseFluxCorrectionMmolPerMin = glucoseFluxCorrectionMmolPerMin,
            subSteps = subSteps,
            scratch = scratch
        )
    }

    private fun integrate(
        state: DoubleArray,
        params: HovorkaParameters,
        durationMinutes: Double,
        uMuPerMin: Double,
        glucoseFluxCorrectionMmolPerMin: Double,
        subSteps: Int,
        scratch: Rk4Scratch
    ) {
        require(durationMinutes.isFinite() && durationMinutes >= 0.0) {
            "durationMinutes must be finite >= 0: $durationMinutes"
        }
        require(uMuPerMin.isFinite()) { "uMuPerMin must be finite: $uMuPerMin" }
        require(glucoseFluxCorrectionMmolPerMin.isFinite()) {
            "glucoseFluxCorrectionMmolPerMin must be finite: $glucoseFluxCorrectionMmolPerMin"
        }
        require(subSteps >= 1) { "subSteps must be >= 1: $subSteps" }

        val dt = durationMinutes / subSteps
        val k1 = scratch.k1
        val k2 = scratch.k2
        val k3 = scratch.k3
        val k4 = scratch.k4
        val tmp = scratch.tmp

        repeat(subSteps) {
            HovorkaModel.derivativesInto(state, params, uMuPerMin, glucoseFluxCorrectionMmolPerMin, k1)
            for (i in 0 until HovorkaState.STATE_DIM) {
                tmp[i] = maxOf(0.0, state[i] + 0.5 * dt * k1[i])
            }
            HovorkaModel.derivativesInto(tmp, params, uMuPerMin, glucoseFluxCorrectionMmolPerMin, k2)
            for (i in 0 until HovorkaState.STATE_DIM) {
                tmp[i] = maxOf(0.0, state[i] + 0.5 * dt * k2[i])
            }
            HovorkaModel.derivativesInto(tmp, params, uMuPerMin, glucoseFluxCorrectionMmolPerMin, k3)
            for (i in 0 until HovorkaState.STATE_DIM) {
                tmp[i] = maxOf(0.0, state[i] + dt * k3[i])
            }
            HovorkaModel.derivativesInto(tmp, params, uMuPerMin, glucoseFluxCorrectionMmolPerMin, k4)

            val weight = dt / 6.0
            for (i in 0 until HovorkaState.STATE_DIM) {
                val next = state[i] + weight * (k1[i] + 2.0 * k2[i] + 2.0 * k3[i] + k4[i])
                check(next.isFinite()) { "Non-finite Hovorka state component $i: $next" }
                state[i] = if (next > 0.0) next else 0.0
            }
        }
    }
}
