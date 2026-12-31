package app.aaps.plus.closedloop.core.mpc

import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaState
import com.google.common.truth.Truth.assertThat
import kotlin.math.max
import kotlin.math.pow
import org.junit.jupiter.api.Test

class HovorkaMpcTest {

    private val params = HovorkaParameters(bwKg = 70.0)
    private val targetMmol = 6.0
    private val targetHighMmol = 10.0
    private val isfMgdlPerU = 50.0
    private val carbRatioGPerU = 10.0
    private val scheduledBasalUph = 0.8

    private fun defaultConstraints(): MpcConstraints = MpcConstraints(
        scheduledBasalUph = scheduledBasalUph,
        maxBasalUph = 5.0,
        maxDailyBasalUph = 25.0,
        maxDailySafetyMultiplier = 3.0,
        currentBasalSafetyMultiplier = 4.0,
        maxBolusUnits = 2.0,
        maxIobUnits = 5.0,
        currentAppIobUnits = 0.0,
        basalStepUph = 0.05,
        bolusStepUnits = 0.05,
        smbAllowed = true,
        tempBasalFallback = false,
        smbIntervalMinutes = 3,
        lastBolusTimeMs = 0L,
        maxSmbBasalMinutes = 30
    )

    private fun steadyState(
        glucoseMmol: Double,
        insulinMuPerL: Double = 10.0,
        gutMmol: Double = 0.0
    ): HovorkaState {
        val uMuPerMin = insulinMuPerL * params.kEPerMin * params.vIL
        val s = uMuPerMin * params.tMaxIMin
        val x1 = params.sItPerMinPerMuL * insulinMuPerL
        val x2 = params.sIdPerMinPerMuL * insulinMuPerL
        val x3 = params.sIePerMuL * insulinMuPerL
        val q1 = glucoseMmol * params.vGL
        val q2 = x1 * q1 / (params.k12PerMin + x2)
        return HovorkaState(
            s1 = s,
            s2 = s,
            i = insulinMuPerL,
            x1 = x1,
            x2 = x2,
            x3 = x3,
            q1 = q1,
            q2 = q2,
            d1 = gutMmol,
            d2 = gutMmol,
            c = glucoseMmol
        )
    }

    private fun lowState(glucoseMmol: Double = 3.4): HovorkaState {
        val q1 = glucoseMmol * params.vGL
        val x1 = 0.05
        return HovorkaState(
            s1 = 0.0,
            s2 = 0.0,
            i = 0.0,
            x1 = x1,
            x2 = 0.0,
            x3 = 1.0,
            q1 = q1,
            q2 = x1 * q1 / params.k12PerMin,
            d1 = 0.0,
            d2 = 0.0,
            c = glucoseMmol
        )
    }

    private fun solve(
        solver: MoveBlockedMpcSolver,
        state: HovorkaState,
        constraints: MpcConstraints = defaultConstraints()
    ): MpcSolveResult = solver.solve(
        initialState = state,
        params = params,
        glucoseFluxCorrectionMmolPerMin = 0.0,
        targetGlucoseMmolL = targetMmol,
        targetHighMmolL = targetHighMmol,
        isfMgdlPerU = isfMgdlPerU,
        carbRatioGPerU = carbRatioGPerU,
        constraints = constraints,
        nowMs = 1_000_000L
    )

    private fun solverResult(
        v0: Double,
        v1: Double,
        minPredicted: Double = 6.0,
        finalPredicted: Double = 7.0,
        usedFallback: Boolean = false,
        fallbackReason: String? = null
    ): MpcSolveResult = MpcSolveResult(
        optimalBlockRatesUph = doubleArrayOf(v0, v1, v1, v1),
        predictedPlasmaMmol = doubleArrayOf((minPredicted + finalPredicted) / 2.0, minPredicted, finalPredicted),
        minPredictedPlasmaMmol = minPredicted,
        finalPredictedPlasmaMmol = finalPredicted,
        cost = 1.0,
        iterations = 1,
        elapsedMs = 1.0,
        converged = !usedFallback,
        usedFallback = usedFallback,
        fallbackReason = fallbackReason
    )

    @Test
    fun targetTrajectoryIsAsymmetricAboveAndBelowTarget() {
        val high = TargetTrajectory.build(10.0, 6.0, steps = 3, stepMinutes = 5)
        assertThat(high[0]).isWithin(1e-9).of(10.0 - 2.0 * 5.0 / 60.0)
        assertThat(high[1]).isWithin(1e-9).of(10.0 - 2.0 * 2.0 * 5.0 / 60.0)
        assertThat(high[2]).isWithin(1e-9).of(10.0 - 2.0 * 3.0 * 5.0 / 60.0)

        val upperBand = TargetTrajectory.build(8.0, 6.0, steps = 2, stepMinutes = 5)
        assertThat(upperBand[0]).isWithin(1e-9).of(8.0 - 1.0 * 5.0 / 60.0)
        assertThat(upperBand[1]).isWithin(1e-9).of(8.0 - 1.0 * 2.0 * 5.0 / 60.0)

        val crossesBand = TargetTrajectory.build(8.01, 6.0, steps = 1, stepMinutes = 5)
        assertThat(crossesBand[0]).isWithin(1e-9).of(8.0)

        val belowTarget = TargetTrajectory.build(5.0, 6.0, steps = 2, stepMinutes = 15)
        assertThat(belowTarget[0]).isWithin(1e-9).of(5.5)
        assertThat(belowTarget[1]).isWithin(1e-9).of(5.75)

        val belowTargetFiveMin = TargetTrajectory.build(5.0, 6.0, steps = 1, stepMinutes = 5)
        assertThat(belowTargetFiveMin[0]).isWithin(1e-9).of(6.0 - 2.0.pow(-5.0 / 15.0))

        val atTarget = TargetTrajectory.build(6.0, 6.0, steps = 2, stepMinutes = 5)
        assertThat(atTarget[0]).isWithin(1e-9).of(6.0)
        assertThat(atTarget[1]).isWithin(1e-9).of(6.0)
    }

    @Test
    fun costAttenuatesUpperPenaltyOnFallingGlucose() {
        val config = MpcConfig()
        val trajectory = doubleArrayOf(6.0, 6.0)
        val blocks = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
        val slowFall = TargetTrajectory.evaluateCost(
            predictedPlasmaMmol = doubleArrayOf(8.6, 8.5),
            targetTrajectoryMmol = trajectory,
            blockRatesUph = blocks,
            previousRateUph = 1.0,
            scheduledBasalUph = 1.0,
            currentAppIobUnits = 1.0,
            targetHighMmolL = 10.0,
            config = config
        )
        val fastFall = TargetTrajectory.evaluateCost(
            predictedPlasmaMmol = doubleArrayOf(8.9, 8.5),
            targetTrajectoryMmol = trajectory,
            blockRatesUph = blocks,
            previousRateUph = 1.0,
            scheduledBasalUph = 1.0,
            currentAppIobUnits = 1.0,
            targetHighMmolL = 10.0,
            config = config
        )
        assertThat(fastFall).isLessThan(slowFall)
    }

    @Test
    fun costBoostsHyperglycaemiaPenaltyWhenIobIsLow() {
        val config = MpcConfig()
        val trajectory = doubleArrayOf(6.0, 6.0)
        val predicted = doubleArrayOf(11.0, 11.0)
        val blocks = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
        val lowIob = TargetTrajectory.evaluateCost(
            predicted, trajectory, blocks, 1.0, 1.0, 0.0, 10.0, config
        )
        val fullIob = TargetTrajectory.evaluateCost(
            predicted, trajectory, blocks, 1.0, 1.0, 1.5, 10.0, config
        )
        assertThat(lowIob).isGreaterThan(fullIob)
    }

    @Test
    fun costPenalisesSevereHypoglycaemiaSteeply() {
        val trajectory = doubleArrayOf(4.5)
        val blocks = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        val predicted = doubleArrayOf(3.8)
        val baseConfig = MpcConfig()
        val withSevere = TargetTrajectory.evaluateCost(
            predicted, trajectory, blocks, 1.0, 1.0, 1.0, 10.0, baseConfig
        )
        val withoutSevere = TargetTrajectory.evaluateCost(
            predicted, trajectory, blocks, 1.0, 1.0, 1.0, 10.0,
            baseConfig.copy(weightSevereHypo = 0.0)
        )
        val expectedSevere = baseConfig.weightSevereHypo *
            (baseConfig.severeHypoFloorMmolL - 3.8) * (baseConfig.severeHypoFloorMmolL - 3.8)
        assertThat(withSevere - withoutSevere).isWithin(1e-9).of(expectedSevere)

        val mild = TargetTrajectory.evaluateCost(
            doubleArrayOf(4.4), doubleArrayOf(4.4), blocks, 1.0, 1.0, 1.0, 10.0, baseConfig
        )
        assertThat(withSevere).isGreaterThan(mild * 10.0)
    }

    @Test
    fun costBasalNormalizedMovePenaltyReducesOnlyAboveOnePointFiveUphBasal() {
        val config = MpcConfig()
        val predicted = doubleArrayOf(6.0)
        val trajectory = doubleArrayOf(6.0)
        val blocks = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
        fun costAtScheduled(scheduled: Double): Double = TargetTrajectory.evaluateCost(
            predictedPlasmaMmol = predicted,
            targetTrajectoryMmol = trajectory,
            blockRatesUph = blocks,
            previousRateUph = 3.0,
            scheduledBasalUph = scheduled,
            currentAppIobUnits = 0.0,
            targetHighMmolL = 10.0,
            config = config
        )
        val atOne = costAtScheduled(1.0)
        val atOnePointFive = costAtScheduled(1.5)
        val atThree = costAtScheduled(3.0)
        val atFourPointFive = costAtScheduled(4.5)
        assertThat(atOne).isWithin(1e-12).of(atOnePointFive)
        assertThat(atThree).isWithin(1e-12).of(atOnePointFive / 2.0)
        assertThat(atFourPointFive).isWithin(1e-12).of(atOnePointFive / 3.0)
        assertThat(atThree).isLessThan(atOnePointFive)
    }

    @Test
    fun costStickyHyperBoostAppliesAboveNinePointFiveOnlyWithInsufficientIobAndNoFall() {
        val config = MpcConfig()
        val noSticky = config.copy(stickyHyperBoost = 0.0)
        val target = doubleArrayOf(6.0, 6.0, 6.0)
        val blocks = doubleArrayOf(1.0, 1.0, 1.0, 1.0)
        fun stickyDelta(predicted: DoubleArray, iob: Double): Double {
            val withSticky = TargetTrajectory.evaluateCost(
                predicted, target, blocks, 1.0, 1.0, iob, 10.0, config
            )
            val without = TargetTrajectory.evaluateCost(
                predicted, target, blocks, 1.0, 1.0, iob, 10.0, noSticky
            )
            return withSticky - without
        }
        val flatDelta = stickyDelta(doubleArrayOf(9.4, 10.4, 10.4), 0.0)
        val fallingDelta = stickyDelta(doubleArrayOf(9.4, 10.4, 10.1), 0.0)
        assertThat(flatDelta).isGreaterThan(0.0)
        assertThat(fallingDelta).isLessThan(flatDelta)
        assertThat(stickyDelta(doubleArrayOf(10.5, 10.5, 10.5), 3.0)).isWithin(1e-12).of(0.0)
    }

    @Test
    fun solverPersistsPositiveFluxWithSlowTauAndIgnoresWhenFluxNonPositive() {
        val state = steadyState(12.0, insulinMuPerL = 0.0)
        fun run(flux: Double, persistent: Double): MpcSolveResult = MoveBlockedMpcSolver().solve(
            initialState = state,
            params = params,
            glucoseFluxCorrectionMmolPerMin = flux,
            targetGlucoseMmolL = targetMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = isfMgdlPerU,
            carbRatioGPerU = carbRatioGPerU,
            constraints = defaultConstraints(),
            nowMs = 1_000_000L,
            persistentPositiveFluxMmolPerMin = persistent
        )
        val transientOnly = run(0.25, 0.0)
        val persistent = run(0.25, 0.25)
        assertThat(persistent.usedFallback).isFalse()
        assertThat(persistent.predictedPlasmaMmol.max())
            .isGreaterThan(transientOnly.predictedPlasmaMmol.max())
        assertThat(persistent.optimalBlockRatesUph.sum())
            .isGreaterThan(transientOnly.optimalBlockRatesUph.sum())

        for (flux in listOf(-0.15, 0.0)) {
            val withoutPersistent = run(flux, 0.0)
            val withPersistent = run(flux, 0.25)
            assertThat(withPersistent.optimalBlockRatesUph.toList())
                .isEqualTo(withoutPersistent.optimalBlockRatesUph.toList())
            assertThat(withPersistent.predictedPlasmaMmol.toList())
                .isEqualTo(withoutPersistent.predictedPlasmaMmol.toList())
        }
    }

    @Test
    fun solverSuspendsOnLowGlucose() {
        val result = solve(MoveBlockedMpcSolver(), lowState(3.4))
        assertThat(result.usedFallback).isFalse()
        assertThat(result.optimalBlockRatesUph[0]).isWithin(0.02).of(0.0)
        assertThat(result.optimalBlockRatesUph[1]).isWithin(0.02).of(0.0)
        assertThat(result.minPredictedPlasmaMmol).isLessThan(4.3)
    }

    @Test
    fun solverIncreasesInsulinOnHyperglycaemiaAndMeal() {
        val hyperResult = solve(MoveBlockedMpcSolver(), steadyState(12.0, insulinMuPerL = 0.0))
        assertThat(hyperResult.usedFallback).isFalse()
        val hyperRate = max(hyperResult.optimalBlockRatesUph[0], hyperResult.optimalBlockRatesUph[1])
        assertThat(hyperRate).isGreaterThan(scheduledBasalUph * 1.5)

        val fasting = solve(MoveBlockedMpcSolver(), steadyState(6.0, insulinMuPerL = 10.0))
        val meal = solve(MoveBlockedMpcSolver(), steadyState(6.0, insulinMuPerL = 10.0, gutMmol = 20.0))
        val fastingRate = max(fasting.optimalBlockRatesUph[0], fasting.optimalBlockRatesUph[1])
        val mealRate = max(meal.optimalBlockRatesUph[0], meal.optimalBlockRatesUph[1])
        assertThat(mealRate).isGreaterThan(fastingRate)
    }

    @Test
    fun solverEnforcesEllingsenIobExposureConstraint() {
        val constraints = defaultConstraints().copy(maxIobUnits = 5.0, currentAppIobUnits = 4.9)
        val state = steadyState(20.0, insulinMuPerL = 0.0)
        val result = solve(MoveBlockedMpcSolver(), state, constraints)
        assertThat(result.usedFallback).isFalse()
        val v0 = result.optimalBlockRatesUph[0]
        val v1 = result.optimalBlockRatesUph[1]
        val exposure = max(0.0, v0 - scheduledBasalUph) * 5.0 / 60.0 +
            max(0.0, v1 - scheduledBasalUph) * 25.0 / 60.0
        val correctionRoom = max(
            0.0,
            (HovorkaUnits.mmolToMgdl(20.0) - HovorkaUnits.mmolToMgdl(targetMmol)) / isfMgdlPerU
        )
        val basalHeadroom = 0.5 * scheduledBasalUph
        val dynamicCeiling = minOf(5.0, max(basalHeadroom, correctionRoom + basalHeadroom))
        val expectedRoom = minOf(5.0 - 4.9, max(0.0, dynamicCeiling - 4.9))
        assertThat(expectedRoom).isWithin(1e-9).of(0.1)
        assertThat(exposure).isAtMost(expectedRoom + 1e-6)

        val lgsConstraints = defaultConstraints().copy(maxIobUnits = 0.0)
        val lgsResult = solve(MoveBlockedMpcSolver(), state, lgsConstraints)
        assertThat(lgsResult.usedFallback).isFalse()
        for (rate in lgsResult.optimalBlockRatesUph) {
            assertThat(rate).isAtMost(scheduledBasalUph + 1e-9)
            assertThat(rate).isAtLeast(-1e-9)
        }
    }

    @Test
    fun solverTimeoutReturnsDeterministicSafeFallback() {
        fun advancingClock(): () -> Long {
            var now = 0L
            return {
                now += 20_000_000L
                now
            }
        }

        val timeoutConfig = MpcConfig().copy(maxWallClockMs = 5L)
        val lowSolver = MoveBlockedMpcSolver(timeoutConfig, advancingClock())
        val lowResult = solve(lowSolver, lowState(3.4))
        assertThat(lowResult.usedFallback).isTrue()
        assertThat(lowResult.fallbackReason).isEqualTo("TIMEOUT")
        assertThat(lowResult.optimalBlockRatesUph[0]).isWithin(1e-9).of(0.0)
        assertThat(lowResult.optimalBlockRatesUph[1]).isWithin(1e-9).of(0.0)

        val euglycaemicSolver = MoveBlockedMpcSolver(timeoutConfig, advancingClock())
        val euglycaemicResult = solve(euglycaemicSolver, steadyState(6.0, insulinMuPerL = 10.0))
        assertThat(euglycaemicResult.usedFallback).isTrue()
        assertThat(euglycaemicResult.fallbackReason).isEqualTo("TIMEOUT")
        assertThat(euglycaemicResult.optimalBlockRatesUph[0]).isWithin(1e-9).of(scheduledBasalUph)
        assertThat(euglycaemicResult.optimalBlockRatesUph[1]).isWithin(1e-9).of(scheduledBasalUph)
    }

    @Test
    fun solverRejectsNonFiniteInputWithFallback() {
        val badState = steadyState(6.0).copy(q1 = Double.NaN)
        val result = solve(MoveBlockedMpcSolver(), badState)
        assertThat(result.usedFallback).isTrue()
        assertThat(result.fallbackReason).isEqualTo("NON_FINITE_INPUT")
        assertThat(result.optimalBlockRatesUph[0]).isWithin(1e-9).of(0.0)
        assertThat(result.predictedPlasmaMmol.all { it.isFinite() }).isTrue()
    }

    @Test
    fun solverRuntimeIsBelowFifteenMillisecondsPerSolve() {
        val state = steadyState(12.0, insulinMuPerL = 0.0)
        repeat(5) {
            val warm = solve(MoveBlockedMpcSolver(), state)
            assertThat(warm.usedFallback).isFalse()
        }
        var totalNanos = 0L
        val trials = 6
        repeat(trials) {
            val solver = MoveBlockedMpcSolver()
            val start = System.nanoTime()
            val result = solve(solver, state)
            totalNanos += System.nanoTime() - start
            assertThat(result.usedFallback).isFalse()
        }
        val averageMs = totalNanos / 1_000_000.0 / trials
        assertThat(averageMs).isLessThan(15.0)
    }

    @Test
    fun maxSafeBasalHonoursAapsSafetyCapsAndLgs() {
        val base = defaultConstraints()
        assertThat(AapsActuationMapper.maxSafeBasalUph(base)).isWithin(1e-9).of(3.2)

        assertThat(
            AapsActuationMapper.maxSafeBasalUph(base.copy(maxBasalUph = 2.0))
        ).isWithin(1e-9).of(2.0)

        assertThat(
            AapsActuationMapper.maxSafeBasalUph(
                base.copy(
                    scheduledBasalUph = 2.0,
                    maxBasalUph = 10.0,
                    maxDailyBasalUph = 1.0,
                    maxDailySafetyMultiplier = 3.0,
                    currentBasalSafetyMultiplier = 4.0
                )
            )
        ).isWithin(1e-9).of(3.0)

        assertThat(
            AapsActuationMapper.maxSafeBasalUph(base.copy(maxIobUnits = 0.0))
        ).isWithin(1e-9).of(scheduledBasalUph)

        assertThat(
            AapsActuationMapper.maxSafeBasalUph(base.copy(scheduledBasalUph = -1.0))
        ).isWithin(1e-9).of(0.0)

        assertThat(
            AapsActuationMapper.maxSafeBasalUph(base.copy(maxBasalUph = Double.NaN))
        ).isWithin(1e-9).of(0.0)
    }

    @Test
    fun pumpQuantisationRoundsToStepAndHonoursCaps() {
        assertThat(AapsActuationMapper.quantizeBasalRate(1.023, 0.05, 3.0)).isWithin(1e-9).of(1.0)
        assertThat(AapsActuationMapper.quantizeBasalRate(1.03, 0.05, 3.0)).isWithin(1e-9).of(1.05)
        assertThat(AapsActuationMapper.quantizeBasalRate(1.04, 0.05, 1.04)).isWithin(1e-9).of(1.0)
        assertThat(AapsActuationMapper.quantizeBasalRate(-1.0, 0.05, 3.0)).isWithin(1e-9).of(0.0)
        assertThat(AapsActuationMapper.quantizeBasalRate(Double.NaN, 0.05, 3.0)).isWithin(1e-9).of(0.0)

        assertThat(AapsActuationMapper.quantizeBolusDown(0.17, 0.05, 2.0)).isWithin(1e-9).of(0.15)
        assertThat(AapsActuationMapper.quantizeBolusDown(0.17, 0.05, 0.12)).isWithin(1e-9).of(0.10)
        assertThat(AapsActuationMapper.quantizeBolusDown(0.04, 0.05, 2.0)).isWithin(1e-9).of(0.0)
        assertThat(
            AapsActuationMapper.quantizeBolusDown(Double.POSITIVE_INFINITY, 0.05, 2.0)
        ).isWithin(1e-9).of(0.0)
    }

    @Test
    fun mapperSplitsSmbAndTbrWithinJointExposureBound() {
        val command = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0, finalPredicted = 7.0),
            currentGlucoseMmolL = 6.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(command.valid).isTrue()
        assertThat(command.limitingFactor).isEqualTo("SMB")
        assertThat(command.rateUph!!).isWithin(1e-9).of(1.0)
        assertThat(command.durationMinutes).isEqualTo(30)
        assertThat(command.bolusUnits!!).isWithin(1e-9).of(0.25)
        assertThat(command.targetBgMgdl!!).isWithin(1e-9).of(HovorkaUnits.mmolToMgdl(targetMmol))
        assertThat(command.eventualBgMgdl!!).isWithin(1e-9).of(HovorkaUnits.mmolToMgdl(7.0))
        assertThat(command.insulinReqUnits!!).isWithin(1e-9).of((5.0 * 5.0 + 1.0 * 25.0) / 60.0)
    }

    @Test
    fun mapperEnforcesJointExposureEqualityAboveLimitAndNegativeDeviation() {
        val equalityConstraints = defaultConstraints().copy(maxIobUnits = 1.0, currentAppIobUnits = 0.9)
        val equality = AapsActuationMapper.map(
            solveResult = solverResult(10.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = equalityConstraints,
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(equality.valid).isTrue()
        assertThat(equality.rateUph!!).isWithin(1e-9).of(1.0)
        assertThat(equality.bolusUnits).isNull()
        assertThat(0.9 + (equality.rateUph - scheduledBasalUph) * 0.5).isWithin(1e-9).of(1.0)
        assertThat(equality.smbAllowed).isFalse()

        val aboveLimitConstraints = defaultConstraints().copy(maxIobUnits = 1.0, currentAppIobUnits = 1.2)
        val aboveLimit = AapsActuationMapper.map(
            solveResult = solverResult(10.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = aboveLimitConstraints,
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(aboveLimit.valid).isTrue()
        assertThat(aboveLimit.rateUph!!).isWithin(1e-9).of(scheduledBasalUph)
        assertThat(aboveLimit.bolusUnits).isNull()
        assertThat(aboveLimit.smbAllowed).isFalse()

        val negativeDeviationConstraints = defaultConstraints().copy(
            scheduledBasalUph = 1.0,
            maxIobUnits = 1.0,
            currentAppIobUnits = 0.8
        )
        val negativeDeviation = AapsActuationMapper.map(
            solveResult = solverResult(10.0, 0.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = negativeDeviationConstraints,
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(negativeDeviation.valid).isTrue()
        assertThat(negativeDeviation.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(negativeDeviation.bolusUnits!!).isWithin(1e-9).of(0.2)
        assertThat(0.8 + 0.0 + negativeDeviation.bolusUnits).isAtMost(1.0 + 1e-9)
        assertThat(negativeDeviation.smbAllowed).isTrue()
    }

    /**
     * Max IOB 0 is not only the loop's low-glucose suspend: a CGM gap or a cold start holds delivery the same
     * way. A log or a shadow report must not read as a hypo suspend at a high glucose.
     */
    @Test
    fun mapperNamesWhyDeliveryIsHeldInsteadOfClaimingALowGlucoseSuspend() {
        fun held(label: String?) = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 12.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxIobUnits = 0.0, basalHoldLabel = label),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )

        val gap = held("CGM_GAP")
        assertThat(gap.limitingFactor).isEqualTo("CGM_GAP")
        assertThat(gap.reason).doesNotContain("Low-glucose")
        assertThat(gap.rateUph!!).isAtMost(scheduledBasalUph + 1e-9)
        assertThat(gap.bolusUnits).isNull()
        assertThat(gap.smbAllowed).isFalse()

        // The loop's own LGS mode keeps the wording it had
        val lgs = held(null)
        assertThat(lgs.limitingFactor).isEqualTo("LGS")
        assertThat(lgs.reason).contains("Low-glucose suspend")
        assertThat(lgs.smbAllowed).isFalse()
    }

    @Test
    fun mapperReportsSmbAllowedFromTheGatesEvenWhenItNeedsNoBolus() {
        val allowed = AapsActuationMapper.map(
            solveResult = solverResult(1.0, 2.0, minPredicted = 6.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(allowed.bolusUnits).isNull()
        assertThat(allowed.smbAllowed).isTrue()

        val zeroMaxBolus = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 12.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxBolusUnits = 0.0),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(zeroMaxBolus.bolusUnits).isNull()
        assertThat(zeroMaxBolus.smbAllowed).isFalse()

        val hypoSuppressed = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 4.0),
            currentGlucoseMmolL = 6.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(hypoSuppressed.smbAllowed).isFalse()

        val intervalGated = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 6.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(lastBolusTimeMs = 1_000_000L - 60_000L),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(intervalGated.smbAllowed).isFalse()

        val lgs = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 12.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxIobUnits = 0.0),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(lgs.smbAllowed).isFalse()

        val hardLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.5),
            currentGlucoseMmolL = 4.2,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(hardLow.smbAllowed).isFalse()

        val nearLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.5),
            currentGlucoseMmolL = 4.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(nearLow.smbAllowed).isFalse()
    }

    @Test
    fun mapperHonoursLgsSmbPermissionAndTempBasalFallback() {
        val lgs = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxIobUnits = 0.0),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(lgs.valid).isTrue()
        assertThat(lgs.limitingFactor).isEqualTo("LGS")
        assertThat(lgs.bolusUnits).isNull()
        assertThat(lgs.rateUph!!).isAtMost(scheduledBasalUph + 1e-9)

        val smbDisabled = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(smbAllowed = false),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(smbDisabled.valid).isTrue()
        assertThat(smbDisabled.limitingFactor).isEqualTo("TBR")
        assertThat(smbDisabled.bolusUnits).isNull()
        assertThat(smbDisabled.rateUph!!).isWithin(1e-9).of(1.65)

        val tempFallback = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(tempBasalFallback = true),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(tempFallback.valid).isTrue()
        assertThat(tempFallback.limitingFactor).isEqualTo("TBR")
        assertThat(tempFallback.bolusUnits).isNull()
        assertThat(tempFallback.rateUph!!).isWithin(1e-9).of(1.65)
    }

    @Test
    fun mapperSuppressesSmbOnHypoAndIntervalGate() {
        val predictedLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 4.0),
            currentGlucoseMmolL = 6.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(predictedLow.valid).isTrue()
        assertThat(predictedLow.limitingFactor).isEqualTo("HYPO_SUSPEND")
        assertThat(predictedLow.bolusUnits).isNull()
        assertThat(predictedLow.rateUph!!).isWithin(1e-9).of(1.0)

        val currentLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 5.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(currentLow.limitingFactor).isEqualTo("HYPO_SUSPEND")
        assertThat(currentLow.bolusUnits).isNull()

        val nowMs = 1_000_000L
        val gated = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 6.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(lastBolusTimeMs = nowMs - 60_000L),
            config = MpcConfig(),
            nowMs = nowMs
        )
        assertThat(gated.valid).isTrue()
        assertThat(gated.bolusUnits).isNull()
        assertThat(gated.rateUph!!).isWithin(1e-9).of(1.0)

        val spacingElapsed = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 6.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(lastBolusTimeMs = nowMs - 180_000L),
            config = MpcConfig(),
            nowMs = nowMs
        )
        assertThat(spacingElapsed.bolusUnits!!).isWithin(1e-9).of(0.25)
    }

    @Test
    fun mapperHonoursMaxBolusAndMaxSmbBasalMinutes() {
        val maxBolusCap = AapsActuationMapper.map(
            solveResult = solverResult(8.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxBolusUnits = 0.25),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(maxBolusCap.bolusUnits!!).isAtMost(0.25 + 1e-9)
        assertThat(maxBolusCap.bolusUnits).isWithin(1e-9).of(0.25)

        val basalMinutesCap = AapsActuationMapper.map(
            solveResult = solverResult(8.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxSmbBasalMinutes = 15),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(basalMinutesCap.bolusUnits!!).isAtMost(0.2 + 1e-9)
        assertThat(basalMinutesCap.bolusUnits).isWithin(1e-9).of(0.2)

        val zeroBasalMinutes = AapsActuationMapper.map(
            solveResult = solverResult(8.0, 1.0, minPredicted = 5.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(maxSmbBasalMinutes = 0, maxBolusUnits = 0.3),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(zeroBasalMinutes.bolusUnits!!).isAtMost(0.3 + 1e-9)
    }

    @Test
    fun mapperReportsFallbackLimitingFactors() {
        val suspend = AapsActuationMapper.map(
            solveResult = solverResult(0.0, 0.0, minPredicted = 5.0, usedFallback = true, fallbackReason = "TIMEOUT"),
            currentGlucoseMmolL = 4.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(suspend.valid).isTrue()
        assertThat(suspend.limitingFactor).isEqualTo("FALLBACK_SUSPEND")
        assertThat(suspend.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(suspend.bolusUnits).isNull()
        assertThat(suspend.smbAllowed).isFalse()

        val basal = AapsActuationMapper.map(
            solveResult = solverResult(scheduledBasalUph, scheduledBasalUph, minPredicted = 6.0, usedFallback = true, fallbackReason = "TIMEOUT"),
            currentGlucoseMmolL = 6.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(basal.valid).isTrue()
        assertThat(basal.limitingFactor).isEqualTo("FALLBACK_BASAL")
        assertThat(basal.rateUph!!).isWithin(1e-9).of(scheduledBasalUph)
        assertThat(basal.bolusUnits).isNull()
        assertThat(basal.smbAllowed).isFalse()

        // Even if a fallback solve result carries v0 > v1, SMB must remain strictly suppressed.
        val fallbackHighV0 = AapsActuationMapper.map(
            solveResult = solverResult(6.0, 1.0, minPredicted = 6.0, usedFallback = true, fallbackReason = "TIMEOUT"),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(fallbackHighV0.valid).isTrue()
        assertThat(fallbackHighV0.bolusUnits).isNull()
        assertThat(fallbackHighV0.smbAllowed).isFalse()
    }

    @Test
    fun mapperEnforcesHardSuspendBelowFallbackFloorAndCapsBasalBelowHypoFloor() {
        val hardLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.5),
            currentGlucoseMmolL = 4.2,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(hardLow.valid).isTrue()
        assertThat(hardLow.rateUph!!).isWithin(1e-9).of(0.0)
        assertThat(hardLow.bolusUnits).isNull()
        assertThat(hardLow.limitingFactor).isEqualTo("HYPO_SUSPEND")
        assertThat(hardLow.smbAllowed).isFalse()

        val nearLow = AapsActuationMapper.map(
            solveResult = solverResult(5.0, 2.0, minPredicted = 5.5),
            currentGlucoseMmolL = 4.5,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints(),
            config = MpcConfig(),
            nowMs = 1_000_000L
        )
        assertThat(nearLow.valid).isTrue()
        assertThat(nearLow.rateUph!!).isAtMost(scheduledBasalUph + 1e-9)
        assertThat(nearLow.bolusUnits).isNull()
        assertThat(nearLow.smbAllowed).isFalse()
    }

    @Test
    fun mapperUsesConfigStepAndTbrDurationRatherThanHardcodedConstants() {
        val customConfig = MpcConfig(stepMinutes = 10, tbrDurationMinutes = 60)
        val cmd = AapsActuationMapper.map(
            solveResult = solverResult(6.0, 1.0, minPredicted = 6.0),
            currentGlucoseMmolL = 8.0,
            targetGlucoseMmolL = targetMmol,
            constraints = defaultConstraints().copy(smbAllowed = false),
            config = customConfig,
            nowMs = 1_000_000L
        )
        assertThat(cmd.valid).isTrue()
        assertThat(cmd.durationMinutes).isEqualTo(60)
        assertThat(cmd.insulinReqUnits!!).isWithin(1e-9).of((6.0 * 10.0 + 1.0 * 50.0) / 60.0)
        assertThat(cmd.rateUph!!).isWithin(1e-9).of(1.85)
    }

    @Test
    fun solverMidOptimizationTimeoutAlwaysReturnsDeterministicFallback() {
        var calls = 0
        val midTimeoutClock: () -> Long = {
            calls++
            // Allow seeds + 1st iteration, then exceed timeout on subsequent checks.
            if (calls <= 22) 0L else 500_000_000L
        }
        val solver = MoveBlockedMpcSolver(MpcConfig(maxWallClockMs = 5L), midTimeoutClock)
        val result = solve(solver, steadyState(12.0, insulinMuPerL = 0.0))
        assertThat(result.usedFallback).isTrue()
        assertThat(result.fallbackReason).isEqualTo("TIMEOUT")
        assertThat(result.optimalBlockRatesUph[0]).isWithin(1e-9).of(scheduledBasalUph)
    }

    @Test
    fun mapperRejectsNonFiniteInputsAndOutputs() {
        val baseResult = solverResult(5.0, 1.0, minPredicted = 5.0)
        val baseConstraints = defaultConstraints()

        val badCurrent = AapsActuationMapper.map(
            baseResult, Double.NaN, targetMmol, baseConstraints, MpcConfig(), 1_000_000L
        )
        assertThat(badCurrent.valid).isFalse()
        assertThat(badCurrent.limitingFactor).isEqualTo("NON_FINITE")
        assertThat(badCurrent.rateUph).isNull()
        assertThat(badCurrent.bolusUnits).isNull()

        val badRateResult = baseResult.copy(optimalBlockRatesUph = doubleArrayOf(5.0, Double.POSITIVE_INFINITY, 1.0, 1.0))
        val badRate = AapsActuationMapper.map(
            badRateResult, 6.0, targetMmol, baseConstraints, MpcConfig(), 1_000_000L
        )
        assertThat(badRate.valid).isFalse()
        assertThat(badRate.limitingFactor).isEqualTo("NON_FINITE")

        val badPredictionResult = baseResult.copy(predictedPlasmaMmol = doubleArrayOf(6.0, Double.NaN, 7.0))
        val badPrediction = AapsActuationMapper.map(
            badPredictionResult, 6.0, targetMmol, baseConstraints, MpcConfig(), 1_000_000L
        )
        assertThat(badPrediction.valid).isFalse()
        assertThat(badPrediction.limitingFactor).isEqualTo("NON_FINITE")

        val badConstraints = AapsActuationMapper.map(
            baseResult, 6.0, targetMmol, baseConstraints.copy(maxIobUnits = Double.NaN), MpcConfig(), 1_000_000L
        )
        assertThat(badConstraints.valid).isFalse()
        assertThat(badConstraints.limitingFactor).isEqualTo("NON_FINITE")
    }

    @Test
    fun solverDoesNotStackBasalOnUnconfirmedAnnouncedMealWithHighIobAndNegativeFlux() {
        val bolusState = steadyState(glucoseMmol = 5.6, insulinMuPerL = 35.0, gutMmol = 110.0)
        val highIobConstraints = defaultConstraints().copy(
            scheduledBasalUph = 1.0,
            maxIobUnits = 8.0,
            currentAppIobUnits = 4.6
        )
        val result = MoveBlockedMpcSolver().solve(
            initialState = bolusState,
            params = params,
            glucoseFluxCorrectionMmolPerMin = -0.8,
            targetGlucoseMmolL = targetMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = isfMgdlPerU,
            carbRatioGPerU = carbRatioGPerU,
            constraints = highIobConstraints,
            nowMs = 1_000_000L
        )
        assertThat(result.usedFallback).isFalse()
        assertThat(result.optimalBlockRatesUph[0]).isLessThan(0.25)
        assertThat(result.optimalBlockRatesUph[1]).isLessThan(0.25)
    }

    @Test
    fun solverPersistsNegativeFluxLongerThanPositiveFluxInPredictionRollout() {
        val euglycaemic = steadyState(glucoseMmol = 6.5, insulinMuPerL = 10.0, gutMmol = 0.0)
        val shortNegSolver = MoveBlockedMpcSolver(
            MpcConfig(fcPredictionTauMinutes = 22.0, negativeFcPredictionTauMinutes = 22.0)
        )
        val longNegSolver = MoveBlockedMpcSolver(
            MpcConfig(fcPredictionTauMinutes = 22.0, negativeFcPredictionTauMinutes = 60.0)
        )
        val shortRes = shortNegSolver.solve(
            initialState = euglycaemic,
            params = params,
            glucoseFluxCorrectionMmolPerMin = -0.35,
            targetGlucoseMmolL = targetMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = isfMgdlPerU,
            carbRatioGPerU = carbRatioGPerU,
            constraints = defaultConstraints(),
            nowMs = 1_000_000L
        )
        val longRes = longNegSolver.solve(
            initialState = euglycaemic,
            params = params,
            glucoseFluxCorrectionMmolPerMin = -0.35,
            targetGlucoseMmolL = targetMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = isfMgdlPerU,
            carbRatioGPerU = carbRatioGPerU,
            constraints = defaultConstraints(),
            nowMs = 1_000_000L
        )
        assertThat(longRes.minPredictedPlasmaMmol).isLessThan(shortRes.minPredictedPlasmaMmol)
    }

    @Test
    fun announcedMealHypoGuardScalesByIsfForLeanSensitiveSubjectsBelowOnePointFiveUnitsIob() {
        val leanParams = params.copy(
            bwKg = 38.0,
            sItPerMinPerMuL = params.sItPerMinPerMuL * 3.0,
            sIdPerMinPerMuL = params.sIdPerMinPerMuL * 3.0,
            sIePerMuL = params.sIePerMuL * 2.5
        )
        // 60 g phantom meal at 1.3 U wizard bolus (ISF = 128 mg/dL/U -> ~166 mg/dL drop, IOB < 1.5 U)
        val leanState = HovorkaState(
            s1 = 750.0,
            s2 = 550.0,
            i = 18.0,
            x1 = leanParams.sItPerMinPerMuL * 14.0,
            x2 = leanParams.sIdPerMinPerMuL * 14.0,
            x3 = (leanParams.sIePerMuL * 14.0).coerceAtMost(0.95),
            q1 = 7.4 * leanParams.vGL,
            q2 = 1.2,
            d1 = 160.0,
            d2 = 90.0,
            c = 7.4
        )
        val leanConstraints = defaultConstraints().copy(
            scheduledBasalUph = 0.25,
            maxBasalUph = 1.5,
            maxDailyBasalUph = 0.30,
            maxIobUnits = 4.0,
            currentAppIobUnits = 1.30
        )
        val result = MoveBlockedMpcSolver().solve(
            initialState = leanState,
            params = leanParams,
            glucoseFluxCorrectionMmolPerMin = -0.35,
            targetGlucoseMmolL = targetMmol,
            targetHighMmolL = targetHighMmol,
            isfMgdlPerU = 128.0,
            carbRatioGPerU = 45.0,
            constraints = leanConstraints,
            nowMs = 1_000_000L
        )
        assertThat(result.usedFallback).isFalse()
        assertThat(result.optimalBlockRatesUph[0]).isLessThan(0.10)
        assertThat(result.optimalBlockRatesUph[1]).isLessThan(0.10)
        assertThat(result.minPredictedPlasmaMmol).isLessThan(3.95)
    }
}
