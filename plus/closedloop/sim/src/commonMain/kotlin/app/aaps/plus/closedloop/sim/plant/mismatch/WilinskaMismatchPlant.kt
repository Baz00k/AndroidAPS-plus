package app.aaps.plus.closedloop.sim.plant.mismatch

import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantState

/**
 * Structurally mismatched physiological T1D patient plant (`id = "aapsplus-mismatch-v1"`), built
 * from the variant equations pinned in `docs/closed-loop/inherited/equations.jsonl`:
 * - EQ-PUB-MATH-0003: Wilinska 2005 dual-channel s.c. insulin absorption with Michaelis-Menten local degradation
 * - EQ-PUB-MATH-0004: Remote insulin action (`x1, x2, x3`) with sensitivity shift `s`
 * - EQ-PUB-MATH-0005: Two-compartment glucose kinetics with `EGP >= 0` clamp and corrected `EGP0`
 * - EQ-PUB-MATH-0006: Cambridge-simulator / Wilinska 2010 `F01c` and `F_R`
 * - EQ-PUB-MATH-0007: Gut absorption with Wilinska 2010 mass-conserving flux ceiling
 * - EQ-PUB-MATH-0008: Interstitial glucose compartment (`dC/dt = k_a_int * (G - C)`)
 * - EQ-PUB-MATH-0009: Exact nonlinear fasting steady-state initialization
 *
 * Integrated with sub-stepped classical RK4 (default 5 sub-steps of `0.2 min` per 1-minute step).
 */
class WilinskaMismatchPlant(
    startTimeMs: Long,
    val parameters: WilinskaMismatchParameters,
    initialGlucoseMgdl: Double = DEFAULT_INITIAL_GLUCOSE_MGDL,
    private val subStepsPerMinute: Int = DEFAULT_SUB_STEPS_PER_MINUTE
) : Plant {

    init {
        require(subStepsPerMinute >= 1) { "subStepsPerMinute must be >= 1: $subStepsPerMinute" }
        require(initialGlucoseMgdl.isFinite() && initialGlucoseMgdl > 0.0) {
            "initialGlucoseMgdl must be finite and > 0: $initialGlucoseMgdl"
        }
    }

    override val id: String = ID

    val initialSteadyState: FastingSteadyState = WilinskaSteadyStateSolver.solveForTargetGlucose(
        params = parameters,
        targetGlucoseMmol = MismatchUnits.mgdlToMmol(initialGlucoseMgdl)
    )

    private var currentTimeMs: Long = startTimeMs
    private var odeState: WilinskaMismatchState = initialSteadyState.state
    private val activeShifts = mutableListOf<ActiveShift>()

    private data class ActiveShift(
        val factor: Double,
        var remainingMinutes: Int
    )

    fun odeState(): WilinskaMismatchState = odeState

    override fun state(): PlantState = PlantState(
        timeMs = currentTimeMs,
        plasmaGlucoseMgdl = MismatchUnits.mmolToMgdl(odeState.plasmaGlucoseMmol(parameters)),
        sensitivityFactor = currentSensitivityFactor(),
        activeCarbGrams = (odeState.d1 + odeState.d2) / (parameters.aG * MismatchUnits.M0_MMOL_PER_G),
        interstitialGlucoseMgdl = MismatchUnits.mmolToMgdl(odeState.c)
    )

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        require(delivery.basalRateUph.isFinite() && delivery.basalRateUph >= 0.0) {
            "basalRateUph must be finite and >= 0: ${delivery.basalRateUph}"
        }
        require(delivery.bolusUnits.isFinite() && delivery.bolusUnits >= 0.0) {
            "bolusUnits must be finite and >= 0: ${delivery.bolusUnits}"
        }

        // Apply instantaneous meal impulses and register sensitivity shifts at step start.
        var d1AddMmol = 0.0
        for (event in events) {
            when (event) {
                is PlantEvent.Meal -> {
                    require(event.grams.isFinite() && event.grams >= 0.0) {
                        "Meal grams must be finite and >= 0: ${event.grams}"
                    }
                    if (event.grams > 0.0) {
                        d1AddMmol += parameters.aG * MismatchUnits.gramsToMmol(event.grams)
                    }
                }
                is PlantEvent.SensitivityShift -> {
                    require(event.factor.isFinite() && event.factor > 0.0) {
                        "SensitivityShift factor must be finite and > 0: ${event.factor}"
                    }
                    if (event.durationMinutes > 0) {
                        activeShifts += ActiveShift(event.factor, event.durationMinutes)
                    }
                }
            }
        }

        // Split bolus impulse [mU] across slow (K) and fast (1-K) s.c. channels.
        val bolusMu = MismatchUnits.bolusUnitsToMu(delivery.bolusUnits)
        if (bolusMu > 0.0 || d1AddMmol > 0.0) {
            odeState = odeState.copy(
                q1a = odeState.q1a + parameters.kSlowFraction * bolusMu,
                q1b = odeState.q1b + (1.0 - parameters.kSlowFraction) * bolusMu,
                d1 = odeState.d1 + d1AddMmol
            )
        }

        val iotaMuPerMin = MismatchUnits.uPerHourToMuPerMin(delivery.basalRateUph)
        val sensitivity = currentSensitivityFactor()
        val dt = 1.0 / subStepsPerMinute.toDouble()

        repeat(subStepsPerMinute) {
            odeState = rk4SubStep(odeState, dt, iotaMuPerMin, sensitivity)
        }

        currentTimeMs = timeMs

        val shiftIter = activeShifts.iterator()
        while (shiftIter.hasNext()) {
            val shift = shiftIter.next()
            shift.remainingMinutes -= 1
            if (shift.remainingMinutes <= 0) shiftIter.remove()
        }

        return state()
    }

    private fun rk4SubStep(
        y: WilinskaMismatchState,
        dt: Double,
        iotaMuPerMin: Double,
        sensitivity: Double
    ): WilinskaMismatchState {
        val k1 = WilinskaSteadyStateSolver.derivatives(y, parameters, iotaMuPerMin, sensitivity)
        val k2 = WilinskaSteadyStateSolver.derivatives(addScaled(y, k1, 0.5 * dt), parameters, iotaMuPerMin, sensitivity)
        val k3 = WilinskaSteadyStateSolver.derivatives(addScaled(y, k2, 0.5 * dt), parameters, iotaMuPerMin, sensitivity)
        val k4 = WilinskaSteadyStateSolver.derivatives(addScaled(y, k3, dt), parameters, iotaMuPerMin, sensitivity)

        val next = WilinskaMismatchState(
            q1a = y.q1a + dt * (k1.q1a + 2.0 * k2.q1a + 2.0 * k3.q1a + k4.q1a) / 6.0,
            q1b = y.q1b + dt * (k1.q1b + 2.0 * k2.q1b + 2.0 * k3.q1b + k4.q1b) / 6.0,
            q2i = y.q2i + dt * (k1.q2i + 2.0 * k2.q2i + 2.0 * k3.q2i + k4.q2i) / 6.0,
            q3 = y.q3 + dt * (k1.q3 + 2.0 * k2.q3 + 2.0 * k3.q3 + k4.q3) / 6.0,
            x1 = y.x1 + dt * (k1.x1 + 2.0 * k2.x1 + 2.0 * k3.x1 + k4.x1) / 6.0,
            x2 = y.x2 + dt * (k1.x2 + 2.0 * k2.x2 + 2.0 * k3.x2 + k4.x2) / 6.0,
            x3 = y.x3 + dt * (k1.x3 + 2.0 * k2.x3 + 2.0 * k3.x3 + k4.x3) / 6.0,
            q1 = y.q1 + dt * (k1.q1 + 2.0 * k2.q1 + 2.0 * k3.q1 + k4.q1) / 6.0,
            q2 = y.q2 + dt * (k1.q2 + 2.0 * k2.q2 + 2.0 * k3.q2 + k4.q2) / 6.0,
            d1 = y.d1 + dt * (k1.d1 + 2.0 * k2.d1 + 2.0 * k3.d1 + k4.d1) / 6.0,
            d2 = y.d2 + dt * (k1.d2 + 2.0 * k2.d2 + 2.0 * k3.d2 + k4.d2) / 6.0,
            c = y.c + dt * (k1.c + 2.0 * k2.c + 2.0 * k3.c + k4.c) / 6.0
        )

        check(next.allFinite()) {
            "WilinskaMismatchPlant encountered non-finite ODE state at t=$currentTimeMs: $next"
        }
        val minVal = next.minComponent()
        check(minVal >= -UNDERFLOW_CLAMP_TOL) {
            "WilinskaMismatchPlant encountered significant negative ODE state ($minVal) at t=$currentTimeMs: $next"
        }
        return if (minVal < 0.0) {
            WilinskaMismatchState(
                q1a = clampUnderflow(next.q1a),
                q1b = clampUnderflow(next.q1b),
                q2i = clampUnderflow(next.q2i),
                q3 = clampUnderflow(next.q3),
                x1 = clampUnderflow(next.x1),
                x2 = clampUnderflow(next.x2),
                x3 = clampUnderflow(next.x3),
                q1 = clampUnderflow(next.q1),
                q2 = clampUnderflow(next.q2),
                d1 = clampUnderflow(next.d1),
                d2 = clampUnderflow(next.d2),
                c = clampUnderflow(next.c)
            )
        } else {
            next
        }
    }

    private fun clampUnderflow(v: Double): Double = if (v < 0.0) 0.0 else v

    private fun addScaled(
        y: WilinskaMismatchState,
        k: WilinskaMismatchState,
        scale: Double
    ): WilinskaMismatchState = WilinskaMismatchState(
        q1a = y.q1a + scale * k.q1a,
        q1b = y.q1b + scale * k.q1b,
        q2i = y.q2i + scale * k.q2i,
        q3 = y.q3 + scale * k.q3,
        x1 = y.x1 + scale * k.x1,
        x2 = y.x2 + scale * k.x2,
        x3 = y.x3 + scale * k.x3,
        q1 = y.q1 + scale * k.q1,
        q2 = y.q2 + scale * k.q2,
        d1 = y.d1 + scale * k.d1,
        d2 = y.d2 + scale * k.d2,
        c = y.c + scale * k.c
    )

    private fun currentSensitivityFactor(): Double =
        activeShifts.fold(1.0) { acc, shift -> acc * shift.factor }

    companion object {

        const val ID: String = "aapsplus-mismatch-v1"
        const val DEFAULT_INITIAL_GLUCOSE_MGDL: Double = 108.0
        const val DEFAULT_SUB_STEPS_PER_MINUTE: Int = 5
        private const val UNDERFLOW_CLAMP_TOL: Double = 1e-9
    }
}
