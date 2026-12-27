package app.aaps.plus.closedloop.sim.plant.mismatch

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.random.Random

data class MismatchSubject(
    val id: String,
    val provenance: String,
    val parameters: WilinskaMismatchParameters
)

data class DerivedSubjectProfile(
    val subject: MismatchSubject,
    val profileConfig: ProfileConfig,
    val exactFastingBasalUph: Double,
    val empiricalIsfMgdlPerU: Double,
    val clampIsfMgdlPerU: Double,
    val empiricalCarbRatioGPerU: Double,
    val empiricalPeakActionMin: Int,
    val empiricalT90Min: Int,
    val fittedPeakMin: Int,
    val fittedDiaHours: Double,
    val iobCurveFitRmse: Double,
    val estimatedTddUnits: Double,
    val feasibility: FeasibilityScreenResult
)

/**
 * Principled open-loop physiological profile derivation for [WilinskaMismatchPlant] subjects.
 * Derives basal, ISF, IC, AAPS exponential `(peak, DIA)`, and safety limits solely from open-loop
 * plant experiments (fasting equilibrium, bolus impulse response, 50 g meal balance) — never from
 * closed-loop controller outcomes.
 */
object MismatchProfileDeriver {

    const val DEFAULT_TARGET_MIN_MGDL: Double = 100.0
    const val DEFAULT_TARGET_MAX_MGDL: Double = 110.0
    const val DEFAULT_TARGET_MID_MGDL: Double = 105.0
    const val REFERENCE_DAILY_CARBS_G: Double = 180.0
    private const val CLAMP_DURATION_MIN: Int = 720
    private const val FREE_FALL_ISF_DURATION_MIN: Int = 600
    private const val MEAL_TEST_CARBS_G: Double = 50.0
    private const val MEAL_TEST_DURATION_MIN: Int = 480

    /**
     * Control-subtracted free-fall 1.0 U bolus ISF experiment holding fasting basal `u_b(105)`:
     * starts two identical plants below renal threshold (`G0 <= 180 mg/dL, < R_thr`), holds both
     * at `u_b(105)`, gives `1.0 U` to the treated plant, and measures `max_t (BG_0U(t) - BG_1U(t))`.
     * Captures true Q2 distribution and glucose-effectiveness damping without `u_b(G0)` rebound bias.
     */
    private fun measureControlSubtractedFreeFallIsf(
        params: WilinskaMismatchParameters,
        targetSs: FastingSteadyState
    ): Double {
        val renalMgdl = MismatchUnits.mmolToMgdl(params.rThrMmolL)
        val g0Mgdl = min(180.0, max(120.0, renalMgdl - 2.0))
        val control = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = g0Mgdl)
        val treated = WilinskaMismatchPlant(0L, params, initialGlucoseMgdl = g0Mgdl)
        val basalUph = targetSs.basalUph
        var maxDrop = 0.0
        for (m in 1..FREE_FALL_ISF_DURATION_MIN) {
            val tMs = m * VirtualClock.MS_PER_MINUTE
            val bgCtrl = control.stepOneMinute(tMs, PlantDelivery(basalUph)).plasmaGlucoseMgdl
            val bgBolus = treated.stepOneMinute(
                tMs,
                PlantDelivery(basalUph, bolusUnits = if (m == 1) 1.0 else 0.0)
            ).plasmaGlucoseMgdl
            val diff = bgCtrl - bgBolus
            if (diff > maxDrop) maxDrop = diff
        }
        return max(1.0, maxDrop)
    }

    private data class EuglycaemicClampResult(
        val clampIsfMgdlPerU: Double,
        val empiricalPeakActionMin: Int,
        val empiricalT90Min: Int,
        val remainingFractionByMin: DoubleArray
    )

    /**
     * Exact euglycaemic clamp at `G = G*` after a `1.0 U` bolus above fasting basal `u_b(G*)`.
     * Holds `Q1 = Q1*` fixed and records the glucose infusion rate `GIR(t) [mmol/min]` needed to
     * maintain `dQ1/dt = 0`, giving the undistorted insulin pharmacodynamic (PD) curve and ISF.
     */
    private fun runEuglycaemicClamp1U(
        params: WilinskaMismatchParameters,
        ss: FastingSteadyState
    ): EuglycaemicClampResult {
        val q1Star = ss.state.q1
        val gStar = ss.targetGlucoseMmol
        val f01cStar = WilinskaSteadyStateSolver.insulinIndependentFlux(gStar, params)
        val fRStar = WilinskaSteadyStateSolver.renalClearance(gStar, params)
        val iotaB = ss.basalMuPerMin

        val bolusMu = MismatchUnits.bolusUnitsToMu(1.0)
        var st = ss.state.copy(
            q1a = ss.state.q1a + params.kSlowFraction * bolusMu,
            q1b = ss.state.q1b + (1.0 - params.kSlowFraction) * bolusMu
        )

        fun clampedDeriv(y: WilinskaMismatchState): WilinskaMismatchState {
            val d = WilinskaSteadyStateSolver.derivatives(y.copy(q1 = q1Star), params, iotaB, sensitivityFactor = 1.0)
            return d.copy(q1 = 0.0, d1 = 0.0, d2 = 0.0, c = 0.0)
        }

        fun addScaled(y: WilinskaMismatchState, k: WilinskaMismatchState, h: Double): WilinskaMismatchState =
            y.copy(
                q1a = y.q1a + h * k.q1a,
                q1b = y.q1b + h * k.q1b,
                q2i = y.q2i + h * k.q2i,
                q3 = y.q3 + h * k.q3,
                x1 = y.x1 + h * k.x1,
                x2 = y.x2 + h * k.x2,
                x3 = y.x3 + h * k.x3,
                q2 = y.q2 + h * k.q2
            )

        fun girAt(y: WilinskaMismatchState): Double {
            val egp = max(0.0, params.egp0MmolPerMin * (1.0 - max(0.0, y.x3)))
            val outflow = f01cStar + fRStar + max(0.0, y.x1) * q1Star - params.k12PerMin * max(0.0, y.q2) - egp
            return max(0.0, outflow)
        }

        val girByMin = DoubleArray(CLAMP_DURATION_MIN + 1)
        val cumByMin = DoubleArray(CLAMP_DURATION_MIN + 1)
        girByMin[0] = girAt(st)
        var peakMin = 1
        var peakGir = -1.0
        val subSteps = 5
        val dt = 1.0 / subSteps.toDouble()

        for (m in 1..CLAMP_DURATION_MIN) {
            var minuteIntegral = 0.0
            repeat(subSteps) {
                val gStart = girAt(st)
                val k1 = clampedDeriv(st)
                val k2 = clampedDeriv(addScaled(st, k1, 0.5 * dt))
                val k3 = clampedDeriv(addScaled(st, k2, 0.5 * dt))
                val k4 = clampedDeriv(addScaled(st, k3, dt))
                st = st.copy(
                    q1a = max(0.0, st.q1a + dt * (k1.q1a + 2 * k2.q1a + 2 * k3.q1a + k4.q1a) / 6.0),
                    q1b = max(0.0, st.q1b + dt * (k1.q1b + 2 * k2.q1b + 2 * k3.q1b + k4.q1b) / 6.0),
                    q2i = max(0.0, st.q2i + dt * (k1.q2i + 2 * k2.q2i + 2 * k3.q2i + k4.q2i) / 6.0),
                    q3 = max(0.0, st.q3 + dt * (k1.q3 + 2 * k2.q3 + 2 * k3.q3 + k4.q3) / 6.0),
                    x1 = max(0.0, st.x1 + dt * (k1.x1 + 2 * k2.x1 + 2 * k3.x1 + k4.x1) / 6.0),
                    x2 = max(0.0, st.x2 + dt * (k1.x2 + 2 * k2.x2 + 2 * k3.x2 + k4.x2) / 6.0),
                    x3 = max(0.0, st.x3 + dt * (k1.x3 + 2 * k2.x3 + 2 * k3.x3 + k4.x3) / 6.0),
                    q2 = max(0.0, st.q2 + dt * (k1.q2 + 2 * k2.q2 + 2 * k3.q2 + k4.q2) / 6.0)
                )
                val gEnd = girAt(st)
                minuteIntegral += 0.5 * (gStart + gEnd) * dt
            }
            girByMin[m] = girAt(st)
            cumByMin[m] = cumByMin[m - 1] + minuteIntegral
            if (girByMin[m] > peakGir) {
                peakGir = girByMin[m]
                peakMin = m
            }
        }

        val totalMmol = max(1e-6, cumByMin[CLAMP_DURATION_MIN])
        var t90Min = CLAMP_DURATION_MIN
        val remaining = DoubleArray(CLAMP_DURATION_MIN + 1)
        for (m in 0..CLAMP_DURATION_MIN) {
            val done = (cumByMin[m] / totalMmol).coerceIn(0.0, 1.0)
            remaining[m] = 1.0 - done
            if (t90Min == CLAMP_DURATION_MIN && done >= 0.90) {
                t90Min = m
            }
        }
        val clampIsf = MismatchUnits.mmolToMgdl(totalMmol / params.vGL)
        return EuglycaemicClampResult(
            clampIsfMgdlPerU = clampIsf,
            empiricalPeakActionMin = peakMin,
            empiricalT90Min = t90Min,
            remainingFractionByMin = remaining
        )
    }

    fun derive(
        subject: MismatchSubject,
        sensorNoiseStdMgdl: Double = 0.0
    ): DerivedSubjectProfile {
        val params = subject.parameters
        val feasibility = WilinskaSteadyStateSolver.evaluateFeasibilityScreen(params)

        // 1. Exact fasting basal at target midpoint (105 mg/dL = 5.83 mmol/L).
        val targetSs = WilinskaSteadyStateSolver.solveForTargetGlucose(
            params = params,
            targetGlucoseMmol = MismatchUnits.mgdlToMmol(DEFAULT_TARGET_MID_MGDL)
        )
        val exactBasalUph = targetSs.basalUph
        val scheduledBasalUph = roundTo05(exactBasalUph).coerceAtLeast(0.10)

        // 2a. Open-loop 1.0 U euglycaemic clamp at G* = 105 mg/dL for undistorted insulin PD shape
        // (EmpPeak, T90, and AAPS exponential (peak, DIA) curve fit).
        val clamp = runEuglycaemicClamp1U(params, targetSs)
        val bestPeakMin = clamp.empiricalPeakActionMin
        val t90Min = clamp.empiricalT90Min

        // 2b. Control-subtracted free-fall 1.0 U bolus at fasting basal u_b(105) for realistic ISF
        // (captures Q2 distribution & glucose-effectiveness damping without u_b(G0) rebound truncation).
        val empiricalIsf = measureControlSubtractedFreeFallIsf(params, targetSs)

        val fitGridMinutes = (0..CLAMP_DURATION_MIN step 5).toList()
        val adultDiaRange = HardLimits.LIMIT_DIA.getValue(HardLimits.AgeType.ADULT)
        val peakRange = HardLimits.LIMIT_PEAK
        var bestDia = 6.0
        var bestPeak = 75
        var bestRmse = Double.POSITIVE_INFINITY
        var diaCandidate = adultDiaRange.start
        while (diaCandidate <= adultDiaRange.endInclusive + 1e-9) {
            var peakCandidate = peakRange.first
            while (peakCandidate <= peakRange.last) {
                if (peakCandidate < diaCandidate * 60.0 / 2.0 - 1.0) {
                    val iCfg = ICfg("fit", peak = peakCandidate, dia = diaCandidate, concentration = 1.0)
                    val testBolusRecord = BS(timestamp = 0L, amount = 1.0, type = BS.Type.NORMAL, iCfg = iCfg)
                    var sumSq = 0.0
                    for (t in fitGridMinutes) {
                        val tMs = t * VirtualClock.MS_PER_MINUTE
                        val pred = iCfg.iobCalcForTreatment(testBolusRecord, tMs).iobContrib
                        val diff = pred - clamp.remainingFractionByMin[t]
                        sumSq += diff * diff
                    }
                    val rmse = sqrt(sumSq / fitGridMinutes.size.toDouble())
                    if (rmse < bestRmse) {
                        bestRmse = rmse
                        bestDia = round1(diaCandidate)
                        bestPeak = peakCandidate
                    }
                }
                peakCandidate += 5
            }
            diaCandidate += 0.5
        }

        // 3. Open-loop 50 g meal balance at target G* to derive exact empirical IC [g/U].
        fun postMealFinalBg(bolusU: Double): Double {
            val plant = WilinskaMismatchPlant(
                startTimeMs = 0L,
                parameters = params,
                initialGlucoseMgdl = DEFAULT_TARGET_MID_MGDL
            )
            for (minIdx in 1..MEAL_TEST_DURATION_MIN) {
                val delivery = PlantDelivery(
                    basalRateUph = exactBasalUph,
                    bolusUnits = if (minIdx == 1) bolusU else 0.0
                )
                val events = if (minIdx == 1) listOf(PlantEvent.Meal(MEAL_TEST_CARBS_G, announced = true)) else emptyList()
                plant.stepOneMinute(minIdx * VirtualClock.MS_PER_MINUTE, delivery, events)
            }
            return plant.state().plasmaGlucoseMgdl
        }

        var loB = 0.5
        var hiB = 15.0
        while (postMealFinalBg(loB) < DEFAULT_TARGET_MID_MGDL && loB > 0.05) {
            loB *= 0.5
        }
        while (postMealFinalBg(hiB) > DEFAULT_TARGET_MID_MGDL && hiB < 40.0) {
            hiB *= 1.5
        }
        val bgAtLoB = postMealFinalBg(loB)
        val bgAtHiB = postMealFinalBg(hiB)
        check(bgAtLoB >= DEFAULT_TARGET_MID_MGDL && bgAtHiB <= DEFAULT_TARGET_MID_MGDL) {
            "Meal-balance bisection failed to bracket $DEFAULT_TARGET_MID_MGDL mg/dL for ${subject.id}: " +
                "bg($loB U)=$bgAtLoB, bg($hiB U)=$bgAtHiB"
        }
        repeat(28) {
            val mid = 0.5 * (loB + hiB)
            if (postMealFinalBg(mid) > DEFAULT_TARGET_MID_MGDL) loB = mid else hiB = mid
        }
        val mealBolusFor50g = 0.5 * (loB + hiB)
        val empiricalIc = MEAL_TEST_CARBS_G / mealBolusFor50g

        val icLimits = HardLimits.LIMIT_IC.getValue(HardLimits.AgeType.ADULT)
        val profileIsf = round1(empiricalIsf).coerceIn(HardLimits.LIMIT_ISF.start, HardLimits.LIMIT_ISF.endInclusive)
        val profileIc = round1(empiricalIc).coerceIn(icLimits.start, icLimits.endInclusive)
        val estimatedTdd = round1(24.0 * exactBasalUph + REFERENCE_DAILY_CARBS_G / profileIc)

        val maxBasal = min(
            HardLimits.MAX_BASAL.getValue(HardLimits.AgeType.ADULT),
            max(3.0, roundTo05(4.0 * scheduledBasalUph))
        )
        val maxBolus = min(
            HardLimits.MAX_BOLUS.getValue(HardLimits.AgeType.ADULT),
            max(8.0, roundTo05(120.0 / profileIc))
        )
        val maxIob = min(
            HardLimits.MAX_IOB_SMB.getValue(HardLimits.AgeType.ADULT),
            max(7.0, roundTo05(0.35 * estimatedTdd))
        )

        val profileConfig = ProfileConfig(
            basalSchedule = listOf(ScheduleEntry(0, scheduledBasalUph)),
            isfMgdl = profileIsf,
            carbRatio = profileIc,
            targetMinMgdl = DEFAULT_TARGET_MIN_MGDL,
            targetMaxMgdl = DEFAULT_TARGET_MAX_MGDL,
            diaHours = bestDia,
            peakMinutes = bestPeak,
            maxBasalUph = maxBasal,
            maxIobUnits = maxIob,
            maxBolusUnits = maxBolus,
            basalStepUph = 0.05,
            bolusStepUnits = 0.05,
            sensorNoiseStdMgdl = sensorNoiseStdMgdl
        )

        return DerivedSubjectProfile(
            subject = subject,
            profileConfig = profileConfig,
            exactFastingBasalUph = exactBasalUph,
            empiricalIsfMgdlPerU = empiricalIsf,
            clampIsfMgdlPerU = clamp.clampIsfMgdlPerU,
            empiricalCarbRatioGPerU = empiricalIc,
            empiricalPeakActionMin = bestPeakMin,
            empiricalT90Min = t90Min,
            fittedPeakMin = bestPeak,
            fittedDiaHours = bestDia,
            iobCurveFitRmse = bestRmse,
            estimatedTddUnits = estimatedTdd,
            feasibility = feasibility
        )
    }

    /**
     * Checks both raw unclamped physiological derivations ([DerivedSubjectProfile.empiricalIsfMgdlPerU],
     * [DerivedSubjectProfile.empiricalCarbRatioGPerU]) and the resulting [ProfileConfig] against
     * AAPS adult [HardLimits] (non-tautological admission check).
     */
    fun satisfiesAdultHardLimits(derived: DerivedSubjectProfile): Boolean {
        val icLimits = HardLimits.LIMIT_IC.getValue(HardLimits.AgeType.ADULT)
        return derived.empiricalIsfMgdlPerU in HardLimits.LIMIT_ISF &&
            derived.empiricalCarbRatioGPerU in icLimits &&
            satisfiesAdultHardLimits(derived.profileConfig)
    }

    fun satisfiesAdultHardLimits(profile: ProfileConfig): Boolean {
        val diaLimits = HardLimits.LIMIT_DIA.getValue(HardLimits.AgeType.ADULT)
        val icLimits = HardLimits.LIMIT_IC.getValue(HardLimits.AgeType.ADULT)
        return profile.diaHours in diaLimits &&
            profile.peakMinutes in HardLimits.LIMIT_PEAK &&
            profile.carbRatio in icLimits &&
            profile.isfMgdl in HardLimits.LIMIT_ISF &&
            profile.targetMinMgdl in HardLimits.LIMIT_MIN_BG &&
            profile.targetMaxMgdl in HardLimits.LIMIT_MAX_BG &&
            profile.maxBasalUph <= HardLimits.MAX_BASAL.getValue(HardLimits.AgeType.ADULT) &&
            profile.maxBolusUnits <= HardLimits.MAX_BOLUS.getValue(HardLimits.AgeType.ADULT) &&
            profile.maxIobUnits <= HardLimits.MAX_IOB_SMB.getValue(HardLimits.AgeType.ADULT)
    }

    private fun roundTo05(v: Double): Double = round(v * 20.0) / 20.0
    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
}

/**
 * Pre-committed 11-subject adult virtual cohort (`jacobs-ref` + `adult-01`..`adult-10`) drawn
 * deterministically from [COHORT_SEED] using documented priors in
 * `docs/closed-loop/inherited/equations.jsonl` (EQ-PUB-MATH-0002 through EQ-PUB-MATH-0009).
 *
 * Documented prior interpretations and truncation rules:
 * - `exp(x) ~ N(...)` in Wilinska 2010 Table 2 (`V_G`, `1/t_maxG`, `k_a_int`) is read as
 *   `ln(x) ~ N(...)` per `docs/closed-loop/research/hovorka-and-camaps.md §2.1`.
 * - Renal clearance prior `R_cl ~ N(0.01, 0.025^2)` (34% negative mass, CLM-PUB-MATH-REVIEW-0010)
 *   is resampled until `R_cl in [0.001, 0.035] min^-1` (strictly positive).
 * - Bioavailability `A_G` is sampled from `U(0.70, 1.00)` (capped at 100% physical conservation).
 * - Sensitivities `(S_IT, S_ID, S_IE)` are correlated lognormal (`r ≈ 0.65`) around Wilinska 2010
 *   Table 1 T1D population means (`18.41e-4`, `5.05e-4`, `0.019`).
 * - Dual-channel absorption rates `(k_ia1, k_ia2)` span Jacobs (`0.0113, 0.0197`) through rapid-acting
 *   aspart PK variability (CV 25%, `SRC-PUB-MATH-0020`).
 * - Candidate draws are screened ONLY on physiological feasibility (`G_ss(0) > 300`, `G_ss(15) < 100`),
 *   fasting basal in `[0.25, 2.8] U/h`, and adult AAPS `HardLimits` — NEVER on controller performance.
 */
object MismatchCohort {

    const val COHORT_SEED: Long = 20260206L

    val jacobsReference: MismatchSubject = MismatchSubject(
        id = "jacobs-ref",
        provenance = "Paoletti / Jacobs Table 2 published adult reference (SRC-PUB-MATH-0009, BW=75 kg)",
        parameters = WilinskaMismatchParameters.jacobsReference()
    )

    val adults: List<MismatchSubject> by lazy { generateAdultCohort() }

    val allSubjects: List<MismatchSubject> by lazy { listOf(jacobsReference) + adults }

    val allDerivedProfiles: Map<String, DerivedSubjectProfile> by lazy {
        allSubjects.associate { subject ->
            subject.id to MismatchProfileDeriver.derive(subject)
        }
    }

    fun subjectById(id: String): MismatchSubject =
        allSubjects.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Unknown mismatch cohort subject: $id")

    /**
     * Index lookup for `PlantSpec.parameters["subjectIndex"]`: `0` -> `jacobs-ref`, `1..10` -> `adult-01..adult-10`.
     */
    fun subjectByIndex(index: Int): MismatchSubject =
        allSubjects.getOrElse(index) {
            throw IllegalArgumentException("Unknown mismatch cohort subjectIndex: $index (valid 0..${allSubjects.lastIndex})")
        }

    fun derivedProfile(subjectId: String, sensorNoiseStdMgdl: Double = 0.0): DerivedSubjectProfile {
        val base = allDerivedProfiles.getValue(subjectId)
        return if (sensorNoiseStdMgdl == base.profileConfig.sensorNoiseStdMgdl) {
            base
        } else {
            base.copy(profileConfig = base.profileConfig.copy(sensorNoiseStdMgdl = sensorNoiseStdMgdl))
        }
    }

    private fun generateAdultCohort(): List<MismatchSubject> {
        val rng = Random(COHORT_SEED)
        val result = mutableListOf<MismatchSubject>()
        var drawAttempt = 0
        while (result.size < 10 && drawAttempt < 500) {
            drawAttempt += 1
            val candidate = sampleCandidate(rng) ?: continue
            val feasibility = WilinskaSteadyStateSolver.evaluateFeasibilityScreen(candidate)
            if (!feasibility.passed) continue
            val ss = try {
                WilinskaSteadyStateSolver.solveForTargetGlucose(
                    candidate,
                    MismatchUnits.mgdlToMmol(MismatchProfileDeriver.DEFAULT_TARGET_MID_MGDL)
                )
            } catch (_: IllegalArgumentException) {
                continue
            }
            if (ss.basalUph !in 0.25..2.8) continue
            val subjectId = "adult-${(result.size + 1).toString().padStart(2, '0')}"
            val subject = MismatchSubject(
                id = subjectId,
                provenance = "Pre-committed Wilinska/Jacobs prior draw (seed=$COHORT_SEED, attempt=$drawAttempt)",
                parameters = candidate
            )
            val derived = MismatchProfileDeriver.derive(subject)
            if (!MismatchProfileDeriver.satisfiesAdultHardLimits(derived)) continue
            result += subject
        }
        check(result.size == 10) { "Expected 10 feasible adult subjects, got ${result.size}" }
        return result
    }

    private fun sampleCandidate(rng: Random): WilinskaMismatchParameters? {
        val bw = sampleTruncatedNormal(rng, mean = 75.0, sd = 12.0, minV = 52.0, maxV = 105.0)

        // EQ-PUB-MATH-0003 + EQ-PUB-MATH-0002 (aspart inter-subject CV 25-33%)
        val kSlow = sampleTruncatedNormal(rng, mean = 0.7958, sd = 0.06, minV = 0.65, maxV = 0.90)
        val kIa1 = sampleTruncatedLogNormal(rng, median = 0.0155, logSd = 0.22, minV = 0.010, maxV = 0.026)
        val kIa2 = max(
            kIa1 * 1.15,
            sampleTruncatedLogNormal(rng, median = 0.025, logSd = 0.22, minV = 0.015, maxV = 0.045)
        )
        val kE = sampleTruncatedNormal(rng, mean = 0.14, sd = 0.035, minV = 0.085, maxV = 0.24)
        val vMaxLd = sampleTruncatedLogNormal(rng, median = 2.9639, logSd = 0.20, minV = 1.5, maxV = 4.5)
        val kMLd = sampleTruncatedLogNormal(rng, median = 47.5305, logSd = 0.20, minV = 25.0, maxV = 80.0)
        val vIPerKg = sampleTruncatedNormal(rng, mean = 0.12, sd = 0.012, minV = 0.09, maxV = 0.16)

        // EQ-PUB-MATH-0004: correlated T1D sensitivities around Wilinska 2010 Table 1 means
        val zShared = nextGaussian(rng)
        val logSdSens = 0.32
        val rho = 0.65
        val rhoComp = sqrt(1.0 - rho * rho)
        val sIt = (18.41e-4 * exp(logSdSens * (rho * zShared + rhoComp * nextGaussian(rng))))
            .coerceIn(7.0e-4, 60.0e-4)
        val sId = (5.05e-4 * exp(logSdSens * (rho * zShared + rhoComp * nextGaussian(rng))))
            .coerceIn(1.8e-4, 15.0e-4)
        val sIe = (0.019 * exp(logSdSens * (rho * zShared + rhoComp * nextGaussian(rng))))
            .coerceIn(0.008, 0.055)

        val kA1 = sampleTruncatedLogNormal(rng, median = 0.0065, logSd = 0.18, minV = 0.0042, maxV = 0.011)
        val kA2 = sampleTruncatedLogNormal(rng, median = 0.045, logSd = 0.20, minV = 0.025, maxV = 0.085)
        val kA3 = sampleTruncatedLogNormal(rng, median = 0.028, logSd = 0.18, minV = 0.016, maxV = 0.050)

        // EQ-PUB-MATH-0005: Wilinska 2010 Table 1 & 2 glucose kinetics
        val egp0PerKg = sampleTruncatedLogNormal(rng, median = 0.0169, logSd = 0.12, minV = 0.0125, maxV = 0.0235)
        val f01PerKg = sampleTruncatedLogNormal(rng, median = 0.0111, logSd = 0.12, minV = 0.0078, maxV = 0.0148)
        val k12 = sampleTruncatedLogNormal(rng, median = 0.060, logSd = 0.20, minV = 0.035, maxV = 0.105)
        val vGPerKg = sampleTruncatedLogNormal(rng, median = 0.15, logSd = 0.23, minV = 0.105, maxV = 0.235)

        // EQ-PUB-MATH-0006: Wilinska 2010 Table 2 renal clearance (truncated positive)
        val rThr = sampleTruncatedNormal(rng, mean = 9.0, sd = 1.5, minV = 6.5, maxV = 12.5)
        val rCl = sampleTruncatedNormal(rng, mean = 0.01, sd = 0.025, minV = 0.001, maxV = 0.035)

        // EQ-PUB-MATH-0007: Wilinska 2010 Table 2 & Appendix gut absorption
        val aG = 0.70 + rng.nextDouble() * 0.30
        val invTMaxG = sampleTruncatedLogNormal(rng, median = exp(-3.689), logSd = 0.25, minV = 1.0 / 75.0, maxV = 1.0 / 25.0)
        val tMaxG = 1.0 / invTMaxG
        val uGCeilPerKg = 0.020 + rng.nextDouble() * 0.015

        // EQ-PUB-MATH-0008: Wilinska 2010 Table 2 interstitial transfer rate (lag 4..25 min)
        val kAInt = sampleTruncatedLogNormal(rng, median = exp(-2.372), logSd = 1.092, minV = 0.04, maxV = 0.25)

        return try {
            WilinskaMismatchParameters(
                bwKg = bw,
                kSlowFraction = kSlow,
                kIa1PerMin = kIa1,
                kIa2PerMin = kIa2,
                kEPerMin = kE,
                vMaxLdMuPerMin = vMaxLd,
                kMLdMu = kMLd,
                vIPerKgL = vIPerKg,
                sItPerMinPerMuL = sIt,
                sIdPerMinPerMuL = sId,
                sIePerMuL = sIe,
                kA1PerMin = kA1,
                kA2PerMin = kA2,
                kA3PerMin = kA3,
                egp0PerKgMmolPerMin = egp0PerKg,
                f01PerKgMmolPerMin = f01PerKg,
                k12PerMin = k12,
                vGPerKgL = vGPerKg,
                rThrMmolL = rThr,
                rClPerMin = rCl,
                aG = aG,
                tMaxGMin = tMaxG,
                uGCeilPerKgMmolPerMin = uGCeilPerKg,
                kAIntPerMin = kAInt
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun sampleTruncatedNormal(rng: Random, mean: Double, sd: Double, minV: Double, maxV: Double): Double {
        repeat(64) {
            val v = mean + nextGaussian(rng) * sd
            if (v in minV..maxV) return v
        }
        return mean.coerceIn(minV, maxV)
    }

    private fun sampleTruncatedLogNormal(rng: Random, median: Double, logSd: Double, minV: Double, maxV: Double): Double {
        val logMed = ln(median)
        repeat(64) {
            val v = exp(logMed + nextGaussian(rng) * logSd)
            if (v in minV..maxV) return v
        }
        return median.coerceIn(minV, maxV)
    }

    private fun nextGaussian(rng: Random): Double {
        val u1 = max(1e-12, rng.nextDouble())
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }
}
