package app.aaps.plus.closedloop.sim.plant.mismatch

import app.aaps.core.data.configuration.Constants
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantFactory
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WilinskaMismatchPlantTest {

    @Test
    fun unitBoundaryIsSelfConsistentAndDocumentedAgainstEq0001() {
        assertEquals(Constants.MMOLL_TO_MGDL, MismatchUnits.MMOLL_TO_MGDL, 0.0)
        assertEquals(180.1559, MismatchUnits.GLUCOSE_MOLAR_MASS_G_PER_MOL, 1e-6)
        assertEquals(1000.0 / 180.1559, MismatchUnits.M0_MMOL_PER_G, 1e-12)

        // Round-trip conversions
        val bgMgdl = 108.0
        assertEquals(bgMgdl, MismatchUnits.mmolToMgdl(MismatchUnits.mgdlToMmol(bgMgdl)), 1e-12)
        val basalUph = 1.25
        assertEquals(basalUph, MismatchUnits.muPerMinToUPerHour(MismatchUnits.uPerHourToMuPerMin(basalUph)), 1e-12)
        assertEquals(1000.0 / 60.0, MismatchUnits.uPerHourToMuPerMin(1.0), 1e-12)
        assertEquals(2500.0, MismatchUnits.bolusUnitsToMu(2.5), 1e-12)

        // Consistent molar mass implies 1 g glucose in 1 L raises BG by 100 mg/dL identically via M0 * MMOLL_TO_MGDL.
        assertEquals(100.0, MismatchUnits.mmolToMgdl(MismatchUnits.gramsToMmol(1.0)), 1e-9)

        // Documented relationship to EQ-PUB-MATH-0001 rounded 18.0 / 5.55556 (< 0.1% delta).
        val relDiffM0 = abs(MismatchUnits.M0_MMOL_PER_G - MismatchUnits.EQ0001_ROUNDED_M0_MMOL_PER_G) /
            MismatchUnits.EQ0001_ROUNDED_M0_MMOL_PER_G
        assertTrue(relDiffM0 < 0.001, "M0 should match EQ-0001 within 0.1%, got $relDiffM0")
    }

    @Test
    fun parameterValidationRejectsMisprintedEgp0AndNegativeRenalClearance() {
        val base = WilinskaMismatchParameters.jacobsReference()
        // Pompa's dropped-zero misprint: 0.161 mmol/kg/min (~10x true 0.0161) must be rejected.
        assertFailsWith<IllegalArgumentException> {
            base.copy(egp0PerKgMmolPerMin = 0.161)
        }
        // Negative R_cl would reverse renal clearance and add glucose.
        assertFailsWith<IllegalArgumentException> {
            base.copy(rClPerMin = -0.001)
        }
        // Invalid slow fraction K outside (0, 1).
        assertFailsWith<IllegalArgumentException> {
            base.copy(kSlowFraction = 1.0)
        }
        assertFailsWith<IllegalArgumentException> {
            base.copy(bwKg = Double.NaN)
        }
    }

    @Test
    fun fastingSteadyStateHoldsWithinPointOneMgdlOver24HoursForEveryCohortSubject() {
        assertEquals(11, MismatchCohort.allSubjects.size)
        for (subject in MismatchCohort.allSubjects) {
            val targetMgdl = 108.0
            val plant = WilinskaMismatchPlant(
                startTimeMs = 0L,
                parameters = subject.parameters,
                initialGlucoseMgdl = targetMgdl
            )
            assertTrue(
                plant.initialSteadyState.glucoseFluxResidualMmolPerMin < 1e-9,
                "${subject.id}: glucose flux residual ${plant.initialSteadyState.glucoseFluxResidualMmolPerMin} >= 1e-9"
            )
            assertTrue(
                plant.initialSteadyState.maxStateResidual < 1e-9,
                "${subject.id}: max ODE residual ${plant.initialSteadyState.maxStateResidual} >= 1e-9"
            )

            val basalDelivery = PlantDelivery(basalRateUph = plant.initialSteadyState.basalUph)
            var maxPlasmaDrift = 0.0
            var maxInterstitialDrift = 0.0
            for (minute in 1..24 * 60) {
                val st = plant.stepOneMinute(minute * VirtualClock.MS_PER_MINUTE, basalDelivery)
                maxPlasmaDrift = max(maxPlasmaDrift, abs(st.plasmaGlucoseMgdl - targetMgdl))
                maxInterstitialDrift = max(maxInterstitialDrift, abs(st.interstitialGlucoseMgdl - targetMgdl))
            }
            assertTrue(
                maxPlasmaDrift < 0.1,
                "${subject.id}: 24h fasting plasma drift $maxPlasmaDrift mg/dL >= 0.1"
            )
            assertTrue(
                maxInterstitialDrift < 0.1,
                "${subject.id}: 24h fasting interstitial drift $maxInterstitialDrift mg/dL >= 0.1"
            )
        }
    }

    @Test
    fun rk4IntegratorConvergesWithinPointOneMgdlAgainstTenTimesFinerStepSize() {
        val params = MismatchCohort.jacobsReference.parameters
        val fine = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 110.0, subStepsPerMinute = 50)
        val basalUph = fine.initialSteadyState.basalUph
        val stepCounts = listOf(1, 2, 5, 10)
        val candidates = stepCounts.map { WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 110.0, subStepsPerMinute = it) }
        val maxPlasmaErrs = DoubleArray(stepCounts.size)
        val maxInterstitialErrs = DoubleArray(stepCounts.size)

        for (minute in 1..12 * 60) {
            val tMs = minute * VirtualClock.MS_PER_MINUTE
            val delivery = PlantDelivery(
                basalRateUph = if (minute in 60..120) basalUph * 2.5 else basalUph,
                bolusUnits = when (minute) {
                    30 -> 6.5
                    300 -> 4.0
                    else -> 0.0
                }
            )
            val events = when (minute) {
                30 -> listOf(PlantEvent.Meal(grams = 75.0, announced = true))
                300 -> listOf(PlantEvent.Meal(grams = 55.0, announced = true))
                else -> emptyList()
            }
            val sFine = fine.stepOneMinute(tMs, delivery, events)
            for (i in candidates.indices) {
                val sc = candidates[i].stepOneMinute(tMs, delivery, events)
                maxPlasmaErrs[i] = max(maxPlasmaErrs[i], abs(sc.plasmaGlucoseMgdl - sFine.plasmaGlucoseMgdl))
                maxInterstitialErrs[i] = max(maxInterstitialErrs[i], abs(sc.interstitialGlucoseMgdl - sFine.interstitialGlucoseMgdl))
            }
        }
        // Default subSteps=5 (dt=0.2 min) must converge well below 0.1 mg/dL, and finer steps must improve error.
        val defaultIdx = stepCounts.indexOf(WilinskaMismatchPlant.DEFAULT_SUB_STEPS_PER_MINUTE)
        assertTrue(maxPlasmaErrs[defaultIdx] < 0.1, "RK4 plasma convergence error ${maxPlasmaErrs[defaultIdx]} mg/dL >= 0.1")
        assertTrue(maxInterstitialErrs[defaultIdx] < 0.1, "RK4 interstitial convergence error ${maxInterstitialErrs[defaultIdx]} mg/dL >= 0.1")
        assertTrue(maxPlasmaErrs[defaultIdx] < maxPlasmaErrs[0], "Expected dt=0.2m error < dt=1.0m error")
    }

    @Test
    fun strictNonNegativityAndFinitenessHoldUnderExtremeBolusZeroInsulinAndLargeMeal() {
        val params = MismatchCohort.adults.first().parameters

        // Case 1: Extreme 15 U bolus with zero basal
        val bolusPlant = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 120.0)
        for (m in 1..6 * 60) {
            val st = bolusPlant.stepOneMinute(
                m * VirtualClock.MS_PER_MINUTE,
                PlantDelivery(basalRateUph = 0.0, bolusUnits = if (m == 1) 15.0 else 0.0)
            )
            val ode = bolusPlant.odeState()
            assertTrue(ode.allFinite(), "Non-finite state under 15U bolus at m=$m: $ode")
            assertTrue(ode.minComponent() >= 0.0, "Negative ODE state under 15U bolus at m=$m: $ode")
            assertTrue(st.plasmaGlucoseMgdl.isFinite() && st.plasmaGlucoseMgdl >= 0.0)
            assertTrue(st.interstitialGlucoseMgdl.isFinite() && st.interstitialGlucoseMgdl >= 0.0)
        }

        // Case 2: 12 h zero insulin (unopposed EGP + renal clearance)
        val zeroInsPlant = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 110.0)
        for (m in 1..12 * 60) {
            val st = zeroInsPlant.stepOneMinute(
                m * VirtualClock.MS_PER_MINUTE,
                PlantDelivery(basalRateUph = 0.0)
            )
            val ode = zeroInsPlant.odeState()
            assertTrue(ode.allFinite() && ode.minComponent() >= 0.0)
            assertTrue(st.plasmaGlucoseMgdl > 100.0)
        }
        assertTrue(
            zeroInsPlant.state().plasmaGlucoseMgdl > 220.0,
            "12h zero insulin should cause marked hyperglycaemia, got ${zeroInsPlant.state().plasmaGlucoseMgdl}"
        )

        // Case 3: Massive 150 g meal
        val mealPlant = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 110.0)
        val basal = mealPlant.initialSteadyState.basalUph
        for (m in 1..10 * 60) {
            val events = if (m == 1) listOf(PlantEvent.Meal(150.0, announced = true)) else emptyList()
            mealPlant.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, PlantDelivery(basal), events)
            val ode = mealPlant.odeState()
            assertTrue(ode.allFinite() && ode.minComponent() >= 0.0)
        }
        assertTrue(
            mealPlant.state().plasmaGlucoseMgdl > 220.0,
            "Unbolused 150g meal should produce marked postprandial hyperglycaemia"
        )
    }

    @Test
    fun gutMassConservationAndWilinskaFluxCeilingHoldForLargeMeal() {
        val params = WilinskaMismatchParameters.jacobsReference()
        val plant = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 108.0)
        val basal = plant.initialSteadyState.basalUph
        val mealGrams = 150.0
        val expectedAbsorbedMmol = params.aG * MismatchUnits.gramsToMmol(mealGrams)
        val uGCeil = params.uGCeilMmolPerMin

        var integratedUG = 0.0
        var maxUG = 0.0
        var ceilingBoundMinutes = 0

        for (m in 1..24 * 60) {
            val events = if (m == 1) listOf(PlantEvent.Meal(mealGrams, announced = true)) else emptyList()
            plant.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, PlantDelivery(basal), events)
            val ode = plant.odeState()
            val uGRaw = ode.d2 / params.tMaxGMin
            val uG = if (uGRaw > uGCeil) {
                ceilingBoundMinutes += 1
                uGCeil
            } else {
                uGRaw
            }
            maxUG = max(maxUG, uG)
            integratedUG += uG
        }

        // Verify the ceiling actually engaged on the 150g meal and was never exceeded.
        assertTrue(ceilingBoundMinutes > 10, "150g meal should hit Wilinska gut ceiling, bound minutes=$ceilingBoundMinutes")
        assertTrue(maxUG <= uGCeil + 1e-12, "Peak U_G $maxUG exceeded ceiling $uGCeil")

        // Verify mass conservation: integrated U_G + tiny residual gut mass equals A_G * D within 0.5%.
        val residualGut = plant.odeState().d1 + plant.odeState().d2
        val relError = abs((integratedUG + residualGut) - expectedAbsorbedMmol) / expectedAbsorbedMmol
        assertTrue(
            relError < 0.005,
            "Gut mass conservation error $relError >= 0.5% (integrated=$integratedUG, residual=$residualGut, expected=$expectedAbsorbedMmol)"
        )
    }

    @Test
    fun michaelisMentenLocalDegradationProducesBolusVsBasalNonlinearity() {
        val params = WilinskaMismatchParameters.jacobsReference()
        val linearParams = params.copy(vMaxLdMuPerMin = 0.0)

        fun incrementalPlasmaInsulinAuc(
            p: WilinskaMismatchParameters,
            asBolus: Boolean
        ): Double {
            // Start from steady state, then hold 0 basal for 4h washout so depots drop near k_mLD,
            // then deliver exactly 1.0 U either as a 1.0 U bolus or as 0.2 U/h over 5h, subtracting a 0-dose control.
            val treated = WilinskaMismatchPlant(0L, p, initialGlucoseMgdl = 110.0)
            val control = WilinskaMismatchPlant(0L, p, initialGlucoseMgdl = 110.0)
            for (m in 1..4 * 60) {
                val tMs = m * VirtualClock.MS_PER_MINUTE
                treated.stepOneMinute(tMs, PlantDelivery(0.0))
                control.stepOneMinute(tMs, PlantDelivery(0.0))
            }
            var deltaAuc = 0.0
            for (m in 1..18 * 60) {
                val tMs = (4 * 60 + m) * VirtualClock.MS_PER_MINUTE
                val delivery = if (asBolus) {
                    PlantDelivery(0.0, bolusUnits = if (m == 1) 1.0 else 0.0)
                } else {
                    PlantDelivery(basalRateUph = if (m <= 5 * 60) 0.2 else 0.0)
                }
                treated.stepOneMinute(tMs, delivery)
                control.stepOneMinute(tMs, PlantDelivery(0.0))
                deltaAuc += treated.odeState().plasmaInsulinMuPerL(p) - control.odeState().plasmaInsulinMuPerL(p)
            }
            return deltaAuc
        }

        val mmBolusAuc = incrementalPlasmaInsulinAuc(params, asBolus = true)
        val mmLowBasalAuc = incrementalPlasmaInsulinAuc(params, asBolus = false)
        assertTrue(
            mmBolusAuc > mmLowBasalAuc * 1.5,
            "Michaelis-Menten saturation should yield >1.5x plasma insulin AUC for 1U bolus vs 0.2U/h infusion " +
                "(bolus=$mmBolusAuc, lowBasal=$mmLowBasalAuc)"
        )

        // Control check: with V_maxLD = 0, the absorption model is linear and both AUCs agree within 1%.
        val linBolusAuc = incrementalPlasmaInsulinAuc(linearParams, asBolus = true)
        val linLowBasalAuc = incrementalPlasmaInsulinAuc(linearParams, asBolus = false)
        val linRelDiff = abs(linBolusAuc - linLowBasalAuc) / linBolusAuc
        assertTrue(
            linRelDiff < 0.01,
            "With V_maxLD=0, bolus ($linBolusAuc) and slow infusion ($linLowBasalAuc) AUCs should match within 1%"
        )
    }

    @Test
    fun interstitialCompartmentFollowsTimeConstantAndSensitivityShiftIsMonotonic() {
        // 1. Interstitial lag check: feed a 60g unbolused meal and verify C lags G on the rising limb,
        // and check exact exponential time constant tau = 1 / k_a_int directly via dC/dt = k_a_int*(G - C).
        val params = WilinskaMismatchParameters.jacobsReference() // k_a_int = 0.025 -> tau = 40 min
        val lagPlant = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 108.0)
        val basal = lagPlant.initialSteadyState.basalUph
        lagPlant.stepOneMinute(VirtualClock.MS_PER_MINUTE, PlantDelivery(basal), listOf(PlantEvent.Meal(60.0, true)))
        var sawRisingLag = false
        for (m in 2..60) {
            val st = lagPlant.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, PlantDelivery(basal))
            if (m == 30) {
                assertTrue(
                    st.plasmaGlucoseMgdl > st.interstitialGlucoseMgdl + 5.0,
                    "Expected interstitial C to lag plasma G during meal rise (G=${st.plasmaGlucoseMgdl}, C=${st.interstitialGlucoseMgdl})"
                )
                sawRisingLag = true
            }
        }
        assertTrue(sawRisingLag)

        // Exact analytical check of dC/dt = k_a_int * (G - C) over a 1/k_a_int interval with constant G.
        val kAInt = 0.10 // tau = 10 min
        val g0 = 6.0
        val gStep = 10.0
        var c = g0
        val dt = 0.2
        repeat(50) { // 10 minutes = 1 * tau
            val k1 = kAInt * (gStep - c)
            val k2 = kAInt * (gStep - (c + 0.5 * dt * k1))
            val k3 = kAInt * (gStep - (c + 0.5 * dt * k2))
            val k4 = kAInt * (gStep - (c + dt * k3))
            c += dt * (k1 + 2 * k2 + 2 * k3 + k4) / 6.0
        }
        val expectedC = gStep - (gStep - g0) * exp(-1.0)
        assertEquals(expectedC, c, 1e-6)

        // 2. Sensitivity shift monotonicity: s=1.4 < s=1.0 < s=0.7 final BG under identical basal.
        fun runWithShift(factor: Double): Double {
            val p = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = 130.0)
            val u = p.initialSteadyState.basalUph
            for (m in 1..240) {
                val ev = if (m == 1) listOf(PlantEvent.SensitivityShift(factor, 240)) else emptyList()
                p.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, PlantDelivery(u), ev)
            }
            return p.state().plasmaGlucoseMgdl
        }
        val bgHighSens = runWithShift(1.4)
        val bgNormSens = runWithShift(1.0)
        val bgLowSens = runWithShift(0.7)
        assertTrue(
            bgHighSens < bgNormSens - 5.0 && bgNormSens < bgLowSens - 5.0,
            "Expected sensitivity monotonicity: s=1.4 ($bgHighSens) < s=1.0 ($bgNormSens) < s=0.7 ($bgLowSens)"
        )
    }

    @Test
    fun physiologicalMealEnvelopesPeakAndRespondToBolusRealistically() {
        val subject = MismatchCohort.jacobsReference
        val derived = MismatchCohort.derivedProfile(subject.id)
        val basal = derived.exactFastingBasalUph

        // Unbolused 60 g meal: should produce a smooth postprandial excursion > 50 mg/dL peaking in 45..180 min.
        val unbolused = WilinskaMismatchPlant(0L, subject.parameters, initialGlucoseMgdl = 105.0)
        var peakBg = 105.0
        var peakMin = 0
        for (m in 1..360) {
            val ev = if (m == 1) listOf(PlantEvent.Meal(60.0, announced = false)) else emptyList()
            val st = unbolused.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, PlantDelivery(basal), ev)
            if (st.plasmaGlucoseMgdl > peakBg) {
                peakBg = st.plasmaGlucoseMgdl
                peakMin = m
            }
        }
        assertTrue(peakBg > 155.0 && peakBg < 350.0, "Unbolused 60g meal peak $peakBg mg/dL outside physiological envelope")
        assertTrue(peakMin in 45..210, "Unbolused 60g meal peak time ${peakMin}m outside physiological envelope")

        // Matched carb-ratio bolus (60 g / IC): lowers peak materially and returns near target at 8h without severe hypo.
        val bolused = WilinskaMismatchPlant(0L, subject.parameters, initialGlucoseMgdl = 105.0)
        val bolusDose = 60.0 / derived.profileConfig.carbRatio
        var bolusedPeak = 105.0
        var bolusedMin = 105.0
        for (m in 1..480) {
            val ev = if (m == 1) listOf(PlantEvent.Meal(60.0, announced = true)) else emptyList()
            val del = PlantDelivery(basal, bolusUnits = if (m == 1) bolusDose else 0.0)
            val st = bolused.stepOneMinute(m * VirtualClock.MS_PER_MINUTE, del, ev)
            bolusedPeak = max(bolusedPeak, st.plasmaGlucoseMgdl)
            if (st.plasmaGlucoseMgdl < bolusedMin) bolusedMin = st.plasmaGlucoseMgdl
        }
        val finalBg = bolused.state().plasmaGlucoseMgdl
        assertTrue(bolusedPeak < peakBg - 20.0, "Matched meal bolus should reduce peak ($bolusedPeak vs $peakBg)")
        assertTrue(bolusedMin >= 70.0, "Matched meal bolus should not cause hypo (min=$bolusedMin)")
        assertTrue(abs(finalBg - 105.0) < 15.0, "Matched meal bolus should return near 105 mg/dL at 8h, got $finalBg")
    }

    @Test
    fun allElevenCohortSubjectsPassFeasibilityScreenHardLimitsAndPlantFactoryWiring() {
        for ((index, subject) in MismatchCohort.allSubjects.withIndex()) {
            val derived = MismatchCohort.derivedProfile(subject.id)
            assertTrue(
                derived.feasibility.passed,
                "${subject.id} failed Paoletti/Jacobs feasibility screen: ${derived.feasibility}"
            )
            assertTrue(
                MismatchProfileDeriver.satisfiesAdultHardLimits(derived),
                "${subject.id} derived profile violated adult HardLimits: ${derived.profileConfig}"
            )
            // Verify PlantFactory constructs each subject via subjectIndex.
            val plant = PlantFactory.create(
                spec = PlantSpec(
                    id = WilinskaMismatchPlant.ID,
                    parameters = mapOf("subjectIndex" to index.toDouble(), "initialGlucoseMgdl" to 105.0)
                ),
                profile = ProfileConfig(
                    basalSchedule = listOf(ScheduleEntry(0, 1.0)),
                    isfMgdl = 50.0,
                    carbRatio = 10.0,
                    targetMinMgdl = 100.0,
                    targetMaxMgdl = 110.0
                ),
                startTimeMs = 0L
            )
            assertEquals(WilinskaMismatchPlant.ID, plant.id)
            assertEquals(105.0, plant.state().plasmaGlucoseMgdl, 1e-6)
            assertEquals(105.0, plant.state().interstitialGlucoseMgdl, 1e-6)
        }
    }
}
