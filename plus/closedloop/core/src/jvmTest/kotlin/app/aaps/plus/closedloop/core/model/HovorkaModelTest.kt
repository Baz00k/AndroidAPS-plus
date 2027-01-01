package app.aaps.plus.closedloop.core.model

import app.aaps.plus.closedloop.core.HovorkaUnits
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import kotlin.math.abs

class HovorkaModelTest {

    private val lispro = InsulinFormulation(peakMinutes = 75, diaHours = 6.0)
    private val lyumjev = InsulinFormulation(peakMinutes = 45, diaHours = 5.0)
    private val fiasp = InsulinFormulation(peakMinutes = 55, diaHours = 5.0)
    private val slowPd = InsulinFormulation(peakMinutes = 105, diaHours = 9.0)

    private data class AdultProfile(
        val bw: Double,
        val tdd: Double,
        val basal: Double,
        val isf: Double,
        val carbRatio: Double,
        val target: Double,
        val formulation: InsulinFormulation
    )

    private fun defaultParams(bwKg: Double = 70.0) = HovorkaParameters(bwKg = bwKg)

    private fun maxStateDifference(a: HovorkaState, b: HovorkaState): Double = maxOf(
        abs(a.s1 - b.s1),
        abs(a.s2 - b.s2),
        abs(a.i - b.i),
        abs(a.x1 - b.x1),
        abs(a.x2 - b.x2),
        abs(a.x3 - b.x3),
        abs(a.q1 - b.q1),
        abs(a.q2 - b.q2),
        abs(a.d1 - b.d1),
        abs(a.d2 - b.d2),
        abs(a.c - b.c)
    )

    private fun assertStateWithin(actual: HovorkaState, expected: HovorkaState, tolerance: Double) {
        assertThat(actual.s1).isWithin(tolerance).of(expected.s1)
        assertThat(actual.s2).isWithin(tolerance).of(expected.s2)
        assertThat(actual.i).isWithin(tolerance).of(expected.i)
        assertThat(actual.x1).isWithin(tolerance).of(expected.x1)
        assertThat(actual.x2).isWithin(tolerance).of(expected.x2)
        assertThat(actual.x3).isWithin(tolerance).of(expected.x3)
        assertThat(actual.q1).isWithin(tolerance).of(expected.q1)
        assertThat(actual.q2).isWithin(tolerance).of(expected.q2)
        assertThat(actual.d1).isWithin(tolerance).of(expected.d1)
        assertThat(actual.d2).isWithin(tolerance).of(expected.d2)
        assertThat(actual.c).isWithin(tolerance).of(expected.c)
    }

    @Test
    fun dimensionalUnitConversionsAreAnchoredToMmollMgdl() {
        assertThat(HovorkaUnits.MMOLL_TO_MGDL).isWithin(1e-12).of(18.01559)
        assertThat(HovorkaUnits.GLUCOSE_MOLAR_MASS_G_PER_MOL).isWithin(1e-12).of(180.1559)
        assertThat(HovorkaUnits.M0_MMOL_PER_G).isWithin(1e-15).of(1000.0 / 180.1559)
        assertThat(HovorkaUnits.gramsToMmol(180.1559)).isWithin(1e-9).of(1000.0)
        assertThat(abs(HovorkaUnits.gramsToMmol(1.0) - 1000.0 / 180.0)).isGreaterThan(1e-3)

        assertThat(HovorkaUnits.mgdlToMmol(HovorkaUnits.MMOLL_TO_MGDL)).isWithin(1e-12).of(1.0)
        assertThat(HovorkaUnits.mmolToMgdl(6.0)).isWithin(1e-12).of(6.0 * 18.01559)
        assertThat(HovorkaUnits.mmolToMgdl(HovorkaUnits.mgdlToMmol(126.0))).isWithin(1e-12).of(126.0)

        assertThat(HovorkaUnits.uPerHourToMuPerMin(1.0)).isWithin(1e-12).of(1000.0 / 60.0)
        assertThat(HovorkaUnits.muPerMinToUPerHour(1000.0 / 60.0)).isWithin(1e-12).of(1.0)
        assertThat(HovorkaUnits.bolusUnitsToMu(2.5)).isWithin(1e-12).of(2500.0)
        assertThat(HovorkaUnits.muToBolusUnits(2500.0)).isWithin(1e-12).of(2.5)
    }

    @Test
    fun f01cIsNumericallySafeAtZeroAndContinuousAtThresholds() {
        val params = defaultParams()
        val f01 = params.f01MmolPerMin

        val atZero = HovorkaModel.insulinIndependentFlux(0.0, params)
        assertThat(atZero.isFinite()).isTrue()
        assertThat(atZero).isEqualTo(0.0)
        assertThat(HovorkaModel.insulinIndependentFlux(-3.0, params)).isEqualTo(0.0)
        assertThat(HovorkaModel.insulinIndependentFlux(3.0, params)).isWithin(1e-12).of(f01 * 3.0 / 4.5)

        assertThat(HovorkaModel.insulinIndependentFlux(4.5, params)).isWithin(1e-12).of(f01)
        assertThat(HovorkaModel.insulinIndependentFlux(4.5 - 1e-12, params)).isWithin(1e-12).of(f01)
        assertThat(HovorkaModel.insulinIndependentFlux(4.5 + 1e-12, params)).isWithin(1e-12).of(f01)
        assertThat(HovorkaModel.insulinIndependentFlux(9.0, params)).isWithin(1e-12).of(f01)

        val renalAtThreshold = HovorkaModel.renalClearance(9.0, params)
        assertThat(renalAtThreshold).isEqualTo(0.0)
        assertThat(HovorkaModel.renalClearance(8.0, params)).isEqualTo(0.0)
        assertThat(HovorkaModel.renalClearance(9.0 - 1e-12, params)).isWithin(1e-12).of(renalAtThreshold)
        assertThat(HovorkaModel.renalClearance(9.0 + 1e-12, params)).isWithin(1e-12).of(renalAtThreshold)
        assertThat(HovorkaModel.renalClearance(10.0, params))
            .isWithin(1e-12).of(params.renalClearancePerMin * (10.0 - 9.0) * params.vGL)
        assertThat(HovorkaModel.renalClearance(-1.0, params)).isEqualTo(0.0)
    }

    @Test
    fun egpUsesSuppressionAndClampsNonNegative() {
        val params = defaultParams()
        val egp0 = params.egp0MmolPerMin

        assertThat(HovorkaModel.egp(0.0, params)).isWithin(1e-12).of(egp0)
        assertThat(HovorkaModel.egp(-0.5, params)).isWithin(1e-12).of(egp0)
        assertThat(HovorkaModel.egp(0.5, params)).isWithin(1e-12).of(egp0 * 0.5)
        assertThat(HovorkaModel.egp(1.0, params)).isWithin(1e-12).of(0.0)
        assertThat(HovorkaModel.egp(1.5, params)).isEqualTo(0.0)
        assertThat(HovorkaModel.egp(5.0, params)).isEqualTo(0.0)
        assertThat(HovorkaModel.egp(10.0, params)).isAtLeast(0.0)
        assertThat(HovorkaModel.egp(10.0, params).isFinite()).isTrue()
    }

    @Test
    fun rk4StepSizeConvergenceOverSixHourMealAndBolus() {
        val params = defaultParams()
        val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, 6.0)
        val durationMinutes = 360.0
        val basal = steady.basalMuPerMin
        val bolusMu = HovorkaUnits.bolusUnitsToMu(6.0)
        val mealGrams = 60.0

        fun integrate(dtMinutes: Double): HovorkaState {
            val subSteps = (durationMinutes / dtMinutes).toInt()
            return HovorkaIntegrator.step(
                state = steady.state,
                params = params,
                durationMinutes = durationMinutes,
                uMuPerMin = basal,
                subSteps = subSteps,
                bolusMuAtStart = bolusMu,
                mealGramsAtStart = mealGrams
            )
        }

        val reference = integrate(0.05)
        val dt5 = integrate(5.0)
        val dt25 = integrate(2.5)
        val dt1 = integrate(1.0)
        val dt025 = integrate(0.25)

        val error5 = maxStateDifference(dt5, reference)
        val error25 = maxStateDifference(dt25, reference)
        val error1 = maxStateDifference(dt1, reference)
        val error025 = maxStateDifference(dt025, reference)

        assertThat(reference.allFinite()).isTrue()
        assertThat(reference.minComponent()).isAtLeast(0.0)
        assertThat(error5).isLessThan(1e-3)
        assertThat(error25).isLessThan(error5)
        assertThat(error1).isLessThan(error25)
        assertThat(error025).isLessThan(error1)
        assertThat(error5).isGreaterThan(error25 * 2.0)
        assertThat(error25).isGreaterThan(error1 * 2.0)
        assertThat(error1).isGreaterThan(error025 * 2.0)
        assertThat(error025).isLessThan(1e-5)
    }

    @Test
    fun arrayStepInPlaceMatchesStateStep() {
        val params = defaultParams()
        val state = HovorkaState(
            s1 = 750.0,
            s2 = 420.0,
            i = 12.0,
            x1 = 0.02,
            x2 = 0.004,
            x3 = 0.15,
            q1 = 70.0,
            q2 = 15.0,
            d1 = 40.0,
            d2 = 20.0,
            c = 6.2
        )
        val duration = 30.0
        val u = 13.0
        val flux = -0.25
        val subSteps = 4

        val viaState = HovorkaIntegrator.step(
            state = state,
            params = params,
            durationMinutes = duration,
            uMuPerMin = u,
            glucoseFluxCorrectionMmolPerMin = flux,
            subSteps = subSteps
        )
        val buffer = state.toDoubleArray()
        val scratch = Rk4Scratch()
        HovorkaIntegrator.stepInPlace(
            state = buffer,
            params = params,
            durationMinutes = duration,
            uMuPerMin = u,
            glucoseFluxCorrectionMmolPerMin = flux,
            subSteps = subSteps,
            scratch = scratch
        )
        val viaArray = HovorkaState.fromDoubleArray(buffer)

        assertThat(maxStateDifference(viaArray, viaState)).isEqualTo(0.0)
        assertStateWithin(viaArray, viaState, 1e-12)
        assertThat(viaArray.allFinite()).isTrue()
        assertThat(viaArray.minComponent()).isAtLeast(0.0)
    }

    @Test
    fun rk4NeverProducesNaNOrNegativeMassUnderExtremeHypoglycaemia() {
        val params = defaultParams(bwKg = 20.0)
        val state = HovorkaSteadyStateSolver.solveForTargetGlucose(params, 6.0).state
        val result = HovorkaIntegrator.step(
            state = state,
            params = params,
            durationMinutes = 120.0,
            uMuPerMin = 0.0,
            subSteps = 120,
            bolusMuAtStart = HovorkaUnits.bolusUnitsToMu(25.0)
        )
        assertThat(result.allFinite()).isTrue()
        assertThat(result.minComponent()).isAtLeast(0.0)
        assertThat(result.plasmaGlucoseMmol(params)).isAtLeast(0.0)
        assertThat(result.plasmaGlucoseMmol(params).isFinite()).isTrue()
    }

    @Test
    fun steadyStateResidualAndTwelveHourPersistence() {
        val params = defaultParams()
        for (target in listOf(4.0, 6.0, 10.0)) {
            val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, target)
            assertThat(steady.targetGlucoseMmol).isWithin(1e-12).of(target)
            assertThat(steady.basalUph).isGreaterThan(0.0)
            assertThat(steady.basalUph).isWithin(1e-12)
                .of(HovorkaUnits.muPerMinToUPerHour(steady.basalMuPerMin))
            assertThat(steady.state.plasmaGlucoseMmol(params)).isWithin(1e-12).of(target)
            assertThat(steady.maxStateResidual).isLessThan(1e-11)
            assertThat(steady.glucoseFluxResidualMmolPerMin).isLessThan(1e-11)
            assertThat(steady.state.minComponent()).isAtLeast(0.0)
        }

        val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, 6.0)
        assertThat(HovorkaSteadyStateSolver.solveGlucoseForBasal(params, steady.basalUph))
            .isWithin(1e-8).of(6.0)
        val equilibrium = HovorkaSteadyStateSolver.solveEquilibriumForBasalAndGlucose(params, steady.basalUph, 6.0)
        assertStateWithin(equilibrium, steady.state, 1e-9)
        val equilibriumDerivatives = HovorkaModel.derivatives(equilibrium, params, steady.basalMuPerMin)
        assertThat(equilibriumDerivatives.maxAbsComponent()).isLessThan(1e-11)

        var persisted = steady.state
        repeat(144) {
            persisted = HovorkaIntegrator.step(
                state = persisted,
                params = params,
                durationMinutes = 5.0,
                uMuPerMin = steady.basalMuPerMin,
                subSteps = 1
            )
        }
        assertThat(persisted.plasmaGlucoseMmol(params)).isWithin(1e-8).of(6.0)
        assertThat(maxStateDifference(persisted, steady.state)).isLessThan(1e-8)
        assertThat(persisted.allFinite()).isTrue()
        assertThat(persisted.minComponent()).isAtLeast(0.0)

        val glucoseAtBasal0 = HovorkaSteadyStateSolver.solveGlucoseForBasal(params, 0.0)
        val glucoseAtBasalHalf = HovorkaSteadyStateSolver.solveGlucoseForBasal(params, 0.5)
        val glucoseAtBasal1 = HovorkaSteadyStateSolver.solveGlucoseForBasal(params, 1.0)
        assertThat(glucoseAtBasal0).isGreaterThan(glucoseAtBasalHalf)
        assertThat(glucoseAtBasalHalf).isGreaterThan(glucoseAtBasal1)
        assertThat(glucoseAtBasal1).isGreaterThan(0.0)
    }

    @Test
    fun insulinFormulationMappingMatchesLisproAndIsMonotone() {
        val mappedLispro = HovorkaPersonalization.mapInsulinFormulation(lispro)
        assertThat(mappedLispro.tMaxIMin).isWithin(1e-12).of(55.0)
        assertThat(mappedLispro.kA1PerMin).isWithin(1e-15).of(0.006)
        assertThat(mappedLispro.kA2PerMin).isWithin(1e-15).of(0.06)
        assertThat(mappedLispro.kA3PerMin).isWithin(1e-15).of(0.03)

        val mappedLyumjev = HovorkaPersonalization.mapInsulinFormulation(lyumjev)
        val mappedFiasp = HovorkaPersonalization.mapInsulinFormulation(fiasp)
        val mappedSlowPd = HovorkaPersonalization.mapInsulinFormulation(slowPd)

        assertThat(mappedLyumjev.tMaxIMin).isWithin(1e-12).of(33.0)
        assertThat(mappedFiasp.tMaxIMin).isWithin(1e-12).of(55.0 * 55.0 / 75.0)
        assertThat(mappedSlowPd.tMaxIMin).isWithin(1e-12).of(77.0)
        assertThat(mappedLyumjev.tMaxIMin).isLessThan(mappedFiasp.tMaxIMin)
        assertThat(mappedFiasp.tMaxIMin).isLessThan(mappedLispro.tMaxIMin)
        assertThat(mappedLispro.tMaxIMin).isLessThan(mappedSlowPd.tMaxIMin)

        assertThat(mappedLyumjev.kA1PerMin).isWithin(1e-15).of(0.0072)
        assertThat(mappedLyumjev.kA2PerMin).isWithin(1e-15).of(0.06572670690061992)
        assertThat(mappedLyumjev.kA3PerMin).isWithin(1e-15).of(0.03286335345030996)
        assertThat(mappedFiasp.kA1PerMin).isWithin(1e-15).of(mappedLyumjev.kA1PerMin)
        assertThat(mappedFiasp.kA2PerMin).isWithin(1e-15).of(mappedLyumjev.kA2PerMin)
        assertThat(mappedFiasp.kA3PerMin).isWithin(1e-15).of(mappedLyumjev.kA3PerMin)

        assertThat(mappedSlowPd.kA1PerMin).isWithin(1e-15).of(0.004)
        assertThat(mappedSlowPd.kA2PerMin).isWithin(1e-15).of(0.04898979485566356)
        assertThat(mappedSlowPd.kA3PerMin).isWithin(1e-15).of(0.02449489742783178)
        assertThat(mappedLyumjev.kA1PerMin).isGreaterThan(mappedLispro.kA1PerMin)
        assertThat(mappedLispro.kA1PerMin).isGreaterThan(mappedSlowPd.kA1PerMin)
        assertThat(mappedLyumjev.kA2PerMin).isGreaterThan(mappedLispro.kA2PerMin)
        assertThat(mappedLispro.kA2PerMin).isGreaterThan(mappedSlowPd.kA2PerMin)
        assertThat(mappedLyumjev.kA3PerMin).isGreaterThan(mappedLispro.kA3PerMin)
        assertThat(mappedLispro.kA3PerMin).isGreaterThan(mappedSlowPd.kA3PerMin)

        val clampedFast = HovorkaPersonalization.mapInsulinFormulation(InsulinFormulation(10, 1.0))
        assertThat(clampedFast.tMaxIMin).isWithin(1e-12).of(25.0)
        assertThat(clampedFast.kA1PerMin).isWithin(1e-15).of(0.006 * 1.35)
        assertThat(clampedFast.kA2PerMin).isWithin(1e-15).of(0.0697137002317335)
        assertThat(clampedFast.kA3PerMin).isWithin(1e-15).of(0.03485685011586675)

        val clampedSlow = HovorkaPersonalization.mapInsulinFormulation(InsulinFormulation(200, 24.0))
        assertThat(clampedSlow.tMaxIMin).isWithin(1e-12).of(95.0)
        assertThat(clampedSlow.kA1PerMin).isWithin(1e-15).of(0.006 * 0.60)
        assertThat(clampedSlow.kA2PerMin).isWithin(1e-15).of(0.046475800154489)
        assertThat(clampedSlow.kA3PerMin).isWithin(1e-15).of(0.0232379000772445)
        assertThat(clampedFast.kA1PerMin).isGreaterThan(clampedSlow.kA1PerMin)
        assertThat(clampedFast.kA2PerMin).isGreaterThan(clampedSlow.kA2PerMin)
        assertThat(clampedFast.kA3PerMin).isGreaterThan(clampedSlow.kA3PerMin)

        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.mapInsulinFormulation(InsulinFormulation(0, 6.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.mapInsulinFormulation(InsulinFormulation(75, 0.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            InsulinFormulation(75, 6.0, concentration = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InsulinFormulation(75, 6.0, concentration = -1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InsulinFormulation(75, 6.0, concentration = Double.NaN)
        }
    }

    @Test
    fun boundTddClampsOverestimatedAndUnderestimatedTddAgainstProfile() {
        val unchanged = HovorkaPersonalization.boundTdd(30.0, 1.0, 10.0, 40.0)
        assertThat(unchanged.first).isWithin(1e-12).of(30.0)
        assertThat(unchanged.second).isFalse()

        val overestimated = HovorkaPersonalization.boundTdd(100.0, 1.0, 10.0, 40.0)
        assertThat(overestimated.first).isWithin(1e-12).of(56.25)
        assertThat(overestimated.second).isTrue()

        val underestimated = HovorkaPersonalization.boundTdd(5.0, 1.0, 10.0, 40.0)
        assertThat(underestimated.first).isWithin(1e-12).of(21.0)
        assertThat(underestimated.second).isTrue()

        val et4929Overestimate = HovorkaPersonalization.boundTdd(200.0, 0.5, 15.0, 60.0)
        assertThat(et4929Overestimate.first).isWithin(1e-12).of(37.5)
        assertThat(et4929Overestimate.second).isTrue()

        val aboveGlobalCap = HovorkaPersonalization.boundTdd(400.0, 0.1, 10.0, 1.0)
        assertThat(aboveGlobalCap.first).isWithin(1e-12).of(350.0)
        assertThat(aboveGlobalCap.second).isTrue()

        val belowGlobalFloor = HovorkaPersonalization.boundTdd(1.0, 0.0, 1000.0, 1000.0)
        assertThat(belowGlobalFloor.first).isWithin(1e-12).of(5.0)
        assertThat(belowGlobalFloor.second).isTrue()

        val negativeConfigured = HovorkaPersonalization.boundTdd(-20.0, 1.0, 10.0, 40.0)
        assertThat(negativeConfigured.first).isWithin(1e-12).of(21.0)
        assertThat(negativeConfigured.second).isTrue()

        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.boundTdd(30.0, 1.0, 0.0, 40.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.boundTdd(30.0, 1.0, 10.0, -1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.boundTdd(30.0, -0.5, 10.0, 40.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HovorkaPersonalization.boundTdd(Double.NaN, 1.0, 10.0, 40.0)
        }
    }

    @Test
    fun personalizationClampsBodyWeightAndTddWithinSupportedRanges() {
        val lowWeight = HovorkaPersonalization.personalize(
            SubjectPersonalizationInput(
                bodyWeightKg = 3.0,
                configuredTddUnits = 30.0,
                scheduledBasalUph = 0.8,
                isfMgdlPerU = 50.0,
                carbRatioGPerU = 10.0,
                targetGlucoseMgdl = 110.0,
                insulinFormulation = lispro
            )
        )
        assertThat(lowWeight.baseParameters.bwKg).isWithin(1e-12).of(10.0)

        val highWeight = HovorkaPersonalization.personalize(
            SubjectPersonalizationInput(
                bodyWeightKg = 500.0,
                configuredTddUnits = 100.0,
                scheduledBasalUph = 2.0,
                isfMgdlPerU = 50.0,
                carbRatioGPerU = 10.0,
                targetGlucoseMgdl = 110.0,
                insulinFormulation = lispro
            )
        )
        assertThat(highWeight.baseParameters.bwKg).isWithin(1e-12).of(300.0)

        val clampedTdd = HovorkaPersonalization.personalize(
            SubjectPersonalizationInput(
                bodyWeightKg = 70.0,
                configuredTddUnits = 200.0,
                scheduledBasalUph = 1.0,
                isfMgdlPerU = 40.0,
                carbRatioGPerU = 10.0,
                targetGlucoseMgdl = 110.0,
                insulinFormulation = lispro
            )
        )
        assertThat(clampedTdd.effectiveTddUnits).isWithin(1e-12).of(56.25)
        assertThat(clampedTdd.tddWasClamped).isTrue()
        assertThat(abs(clampedTdd.fastingSteadyState.basalUph - 1.0)).isLessThan(1e-4)

        val unclampedTdd = HovorkaPersonalization.personalize(
            SubjectPersonalizationInput(
                bodyWeightKg = 70.0,
                configuredTddUnits = 42.0,
                scheduledBasalUph = 0.85,
                isfMgdlPerU = 43.0,
                carbRatioGPerU = 10.0,
                targetGlucoseMgdl = 110.0,
                insulinFormulation = lispro
            )
        )
        assertThat(unclampedTdd.effectiveTddUnits).isWithin(1e-12).of(42.0)
        assertThat(unclampedTdd.tddWasClamped).isFalse()
        assertThat(abs(unclampedTdd.fastingSteadyState.basalUph - 0.85)).isLessThan(1e-4)
    }

    @Test
    fun personalizationIsValidAndMatchesBasalAcrossFullWeightAndTddSpectrum() {
        val targetMgdl = 110.0
        val targetMmol = HovorkaUnits.mgdlToMmol(targetMgdl)
        val weights = listOf(10.0, 20.0, 40.0, 70.0, 120.0, 300.0)
        val tddValues = listOf(5.0, 10.0, 25.0, 60.0, 150.0, 350.0)

        for (bw in weights) {
            for (tdd in tddValues) {
                val basal = tdd * 0.4 / 24.0
                val input = SubjectPersonalizationInput(
                    bodyWeightKg = bw,
                    configuredTddUnits = tdd,
                    scheduledBasalUph = basal,
                    isfMgdlPerU = 1800.0 / tdd,
                    carbRatioGPerU = 300.0 / tdd,
                    targetGlucoseMgdl = targetMgdl,
                    insulinFormulation = lispro
                )
                val prior = HovorkaPersonalization.personalize(input)
                val params = prior.baseParameters
                assertThat(prior.effectiveTddUnits).isWithin(1e-9).of(tdd)
                assertThat(prior.tddWasClamped).isFalse()
                assertThat(params.bwKg).isWithin(1e-12).of(bw)
                assertThat(params.egp0PerKgMmolPerMin).isAtLeast(0.008)
                assertThat(params.egp0PerKgMmolPerMin).isAtMost(0.036)
                assertThat(
                    listOf(
                        params.tMaxIMin, params.kA1PerMin, params.kA2PerMin, params.kA3PerMin,
                        params.sItPerMinPerMuL, params.sIdPerMinPerMuL, params.sIePerMuL,
                        params.k12PerMin, params.kEPerMin, params.vIPerKgL, params.vGPerKgL,
                        params.f01PerKgMmolPerMin
                    ).all { it.isFinite() && it > 0.0 }
                ).isTrue()
                assertThat(abs(prior.fastingSteadyState.basalUph - basal)).isLessThan(1e-4)
                val direct = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
                assertThat(abs(direct.basalUph - basal)).isLessThan(1e-4)
                assertThat(direct.maxStateResidual).isLessThan(1e-11)
                assertThat(direct.glucoseFluxResidualMmolPerMin).isLessThan(1e-11)
                assertThat(direct.state.plasmaGlucoseMmol(params)).isWithin(1e-10).of(targetMmol)
            }
        }
    }

    @Test
    fun personalizationMatchesBasalAcrossDiverseAdultProfilesAndRespondsToIsf() {
        val profiles = listOf(
            AdultProfile(70.0, 42.0, 0.85, 43.0, 10.0, 110.0, lispro),
            AdultProfile(85.0, 55.0, 1.1, 35.0, 9.0, 110.0, lyumjev),
            AdultProfile(60.0, 35.0, 0.75, 55.0, 12.0, 100.0, fiasp),
            AdultProfile(100.0, 80.0, 1.5, 25.0, 7.0, 120.0, InsulinFormulation(105, 9.0)),
            AdultProfile(50.0, 28.0, 0.6, 65.0, 15.0, 105.0, fiasp),
            AdultProfile(45.0, 25.0, 0.55, 70.0, 14.0, 100.0, lispro),
            AdultProfile(120.0, 110.0, 2.0, 18.0, 5.0, 115.0, lyumjev),
            AdultProfile(70.0, 60.0, 1.2, 30.0, 8.0, 110.0, slowPd),
            AdultProfile(70.0, 200.0, 0.85, 43.0, 10.0, 110.0, lispro)
        )

        for (profile in profiles) {
            val input = SubjectPersonalizationInput(
                bodyWeightKg = profile.bw,
                configuredTddUnits = profile.tdd,
                scheduledBasalUph = profile.basal,
                isfMgdlPerU = profile.isf,
                carbRatioGPerU = profile.carbRatio,
                targetGlucoseMgdl = profile.target,
                insulinFormulation = profile.formulation
            )
            val (boundedTdd, expectedClamped) = HovorkaPersonalization.boundTdd(
                profile.tdd, profile.basal, profile.carbRatio, profile.isf
            )
            val prior = HovorkaPersonalization.personalize(input)
            val params = prior.baseParameters
            val targetMmol = HovorkaUnits.mgdlToMmol(profile.target)

            assertThat(prior.effectiveTddUnits).isWithin(1e-12).of(boundedTdd)
            assertThat(prior.tddWasClamped).isEqualTo(expectedClamped)
            assertThat(prior.effectiveTddUnits).isAtLeast(5.0)
            assertThat(prior.effectiveTddUnits).isAtMost(350.0)
            assertThat(params.bwKg).isWithin(1e-12).of(profile.bw)
            assertThat(params.egp0PerKgMmolPerMin).isAtLeast(0.008)
            assertThat(params.egp0PerKgMmolPerMin).isAtMost(0.036)
            assertThat(params.sItPerMinPerMuL).isGreaterThan(0.0)
            assertThat(params.sIdPerMinPerMuL).isGreaterThan(0.0)
            assertThat(params.sIePerMuL).isGreaterThan(0.0)
            assertThat(abs(prior.fastingSteadyState.basalUph - profile.basal)).isLessThan(1e-4)
            assertThat(prior.fastingSteadyState.maxStateResidual).isLessThan(1e-11)
            assertThat(prior.fastingSteadyState.glucoseFluxResidualMmolPerMin).isLessThan(1e-11)
            assertThat(prior.fastingSteadyState.state.plasmaGlucoseMmol(params))
                .isWithin(1e-10).of(targetMmol)
            val direct = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
            assertThat(abs(direct.basalUph - profile.basal)).isLessThan(1e-4)
        }

        val common = SubjectPersonalizationInput(
            bodyWeightKg = 70.0,
            configuredTddUnits = 42.0,
            scheduledBasalUph = 0.85,
            isfMgdlPerU = 28.0,
            carbRatioGPerU = 10.0,
            targetGlucoseMgdl = 110.0,
            insulinFormulation = lispro
        )
        val lowerIsf = HovorkaPersonalization.personalize(common)
        val higherIsf = HovorkaPersonalization.personalize(common.copy(isfMgdlPerU = 72.0))
        assertThat(higherIsf.baseParameters.sItPerMinPerMuL)
            .isGreaterThan(lowerIsf.baseParameters.sItPerMinPerMuL)
        assertThat(higherIsf.baseParameters.sIdPerMinPerMuL)
            .isGreaterThan(lowerIsf.baseParameters.sIdPerMinPerMuL)
        assertThat(higherIsf.baseParameters.sIePerMuL)
            .isGreaterThan(lowerIsf.baseParameters.sIePerMuL)
        assertThat(abs(lowerIsf.fastingSteadyState.basalUph - 0.85)).isLessThan(1e-4)
        assertThat(abs(higherIsf.fastingSteadyState.basalUph - 0.85)).isLessThan(1e-4)
    }

    @Test
    fun personalizationUsesScaledLinearFreeFallProbeForHighIsfLeanSubject() {
        val input = SubjectPersonalizationInput(
            bodyWeightKg = 38.0,
            configuredTddUnits = 11.7,
            scheduledBasalUph = 0.30,
            isfMgdlPerU = 128.0,
            carbRatioGPerU = 45.0,
            targetGlucoseMgdl = 110.0,
            insulinFormulation = lispro
        )
        val prior = HovorkaPersonalization.personalize(input)
        val params = prior.baseParameters
        assertThat(params.egp0PerKgMmolPerMin).isGreaterThan(0.011)
        assertThat(params.egp0PerKgMmolPerMin).isLessThan(0.022)
        assertThat(abs(prior.fastingSteadyState.basalUph - 0.30)).isLessThan(1e-4)

        val targetMmol = HovorkaUnits.mgdlToMmol(110.0)
        val steady = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
        val startMmol = minOf(params.renalThresholdMmolL - 0.3, maxOf(targetMmol + 2.5, 8.5))
        val probeUnits = (45.0 / 128.0).coerceIn(0.20, 1.0)
        val control = HovorkaSteadyStateSolver
            .solveEquilibriumForBasalAndGlucose(params, steady.basalUph, startMmol)
            .toDoubleArray()
        val treated = control.copyOf()
        treated[HovorkaState.IDX_S1] += HovorkaUnits.bolusUnitsToMu(probeUnits)
        val scratch = Rk4Scratch()
        var maxDropMmol = 0.0
        repeat(108) {
            HovorkaIntegrator.stepInPlace(control, params, 5.0, steady.basalMuPerMin, 0.0, 1, scratch)
            HovorkaIntegrator.stepInPlace(treated, params, 5.0, steady.basalMuPerMin, 0.0, 1, scratch)
            val drop = (control[HovorkaState.IDX_Q1] - treated[HovorkaState.IDX_Q1]) / params.vGL
            if (drop > maxDropMmol) maxDropMmol = drop
        }
        val modelIsf = maxDropMmol * HovorkaUnits.MMOLL_TO_MGDL / probeUnits
        assertThat(modelIsf).isWithin(8.0).of(128.0)
    }

    @Test
    fun personalizationBisectsVgBelowPointOneTwoForHighIsfToCarbRatioProfile() {
        val input = SubjectPersonalizationInput(
            bodyWeightKg = 125.0,
            configuredTddUnits = 118.0,
            scheduledBasalUph = 2.70,
            isfMgdlPerU = 12.1,
            carbRatioGPerU = 3.4,
            targetGlucoseMgdl = 110.0,
            insulinFormulation = lispro
        )
        val prior = HovorkaPersonalization.personalize(input)
        val params = prior.baseParameters
        assertThat(params.vGPerKgL).isAtLeast(0.095)
        assertThat(params.vGPerKgL).isLessThan(0.12)
        assertThat(abs(prior.fastingSteadyState.basalUph - 2.70)).isLessThan(1e-4)
        assertThat(prior.fastingSteadyState.maxStateResidual).isLessThan(1e-11)
        assertThat(prior.fastingSteadyState.glucoseFluxResidualMmolPerMin).isLessThan(1e-11)

        val targetMmol = HovorkaUnits.mgdlToMmol(110.0)
        val direct = HovorkaSteadyStateSolver.solveForTargetGlucose(params, targetMmol)
        assertThat(abs(direct.basalUph - 2.70)).isLessThan(1e-4)
        assertThat(direct.state.plasmaGlucoseMmol(params)).isWithin(1e-10).of(targetMmol)
    }

    @Test
    fun derivativesMatchAnalyticFluxesAndGlucoseFluxCorrection() {
        val params = defaultParams()
        val state = HovorkaState(
            s1 = 600.0,
            s2 = 500.0,
            i = 15.0,
            x1 = 0.02,
            x2 = 0.006,
            x3 = 0.2,
            q1 = 84.0,
            q2 = 20.0,
            d1 = 30.0,
            d2 = 10.0,
            c = 5.2
        )
        val u = 12.0
        val flux = -0.4
        val d = HovorkaModel.derivatives(state, params, u, flux)
        val g = state.q1 / params.vGL
        val expectedQ1 = -HovorkaModel.insulinIndependentFlux(g, params) -
            HovorkaModel.renalClearance(g, params) - state.x1 * state.q1 +
            params.k12PerMin * state.q2 + HovorkaModel.egp(state.x3, params) +
            state.d2 / params.tMaxGMin + flux
        assertThat(d.q1).isWithin(1e-12).of(expectedQ1)
        assertThat(d.q2).isWithin(1e-12).of(state.x1 * state.q1 - (params.k12PerMin + state.x2) * state.q2)
        assertThat(d.s1).isWithin(1e-12).of(u - state.s1 / params.tMaxIMin)
        assertThat(d.s2).isWithin(1e-12).of((state.s1 - state.s2) / params.tMaxIMin)
        assertThat(d.i).isWithin(1e-12).of(state.s2 / (params.tMaxIMin * params.vIL) - params.kEPerMin * state.i)
        assertThat(d.x1).isWithin(1e-12).of(-params.kA1PerMin * state.x1 + params.kB1 * state.i)
        assertThat(d.x2).isWithin(1e-12).of(-params.kA2PerMin * state.x2 + params.kB2 * state.i)
        assertThat(d.x3).isWithin(1e-12).of(-params.kA3PerMin * state.x3 + params.kB3 * state.i)
        assertThat(d.d1).isWithin(1e-12).of(-state.d1 / params.tMaxGMin)
        assertThat(d.d2).isWithin(1e-12).of((state.d1 - state.d2) / params.tMaxGMin)
        assertThat(d.c).isWithin(1e-12).of(params.kAIntPerMin * (g - state.c))
    }
}
