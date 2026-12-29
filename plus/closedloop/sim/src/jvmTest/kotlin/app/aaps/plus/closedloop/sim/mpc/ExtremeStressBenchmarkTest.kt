package app.aaps.plus.closedloop.sim.mpc

import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchProfileDeriver
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchUnits
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaSteadyStateSolver
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.runner.SimRunner
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.math.max

class ExtremeStressBenchmarkTest {

    private data class TimedRunResult(
        val artifact: RunArtifact,
        val meanMs: Double,
        val maxMs: Double,
        val hovorkaStates: List<Pair<Long, SetFailureState?>>
    )

    private data class BenchmarkRow(
        val scenarioId: String,
        val controllerLabel: String,
        val sTirPct: Double,
        val pTirPct: Double,
        val pTbr70Pct: Double,
        val pTbr54Pct: Double,
        val pMinMgdl: Double,
        val pMaxMgdl: Double,
        val sMeanMgdl: Double,
        val setFailureDetectedCycles: Int,
        val setFailureSuspectedCycles: Int,
        val meanMs: Double,
        val maxMs: Double
    )

    @Test
    fun extremeVirtualPatientsPassPhysiologicalFeasibilityAndTargetBounds() {
        for (subject in ExtremeStressScenarios.extremeSubjects) {
            val feasibility = WilinskaSteadyStateSolver.evaluateFeasibilityScreen(subject.parameters)
            assertThat(feasibility.passed).isTrue()
            assertThat(feasibility.zeroInsulinSteadyGlucoseMgdl)
                .isGreaterThan(WilinskaSteadyStateSolver.FEASIBILITY_MIN_ZERO_INSULIN_MGDL)
            assertThat(feasibility.highInsulinSteadyGlucoseMgdl)
                .isLessThan(WilinskaSteadyStateSolver.FEASIBILITY_MAX_HIGH_INSULIN_MGDL)

            val targetSs = WilinskaSteadyStateSolver.solveForTargetGlucose(
                params = subject.parameters,
                targetGlucoseMmol = MismatchUnits.mgdlToMmol(MismatchProfileDeriver.DEFAULT_TARGET_MID_MGDL)
            )
            val derived = ExtremeStressScenarios.derivedFor(subject)
            assertThat(derived.feasibility.passed).isTrue()
            assertThat(derived.exactFastingBasalUph).isWithin(1e-6).of(targetSs.basalUph)
            assertThat(MismatchProfileDeriver.satisfiesAdultHardLimits(derived)).isTrue()
        }

        val lean = ExtremeStressScenarios.derivedFor(ExtremeStressScenarios.extremeLeanSensitive)
        assertThat(ExtremeStressScenarios.extremeLeanSensitive.parameters.bwKg).isWithin(1e-9).of(38.0)
        assertThat(ExtremeStressScenarios.extremeLeanSensitive.parameters.vGPerKgL).isWithin(1e-9).of(0.14)
        assertThat(lean.empiricalIsfMgdlPerU).isAtLeast(110.0)
        assertThat(lean.empiricalIsfMgdlPerU).isAtMost(160.0)
        assertThat(lean.exactFastingBasalUph).isAtLeast(0.25)
        assertThat(lean.exactFastingBasalUph).isAtMost(0.35)

        val resistant = ExtremeStressScenarios.derivedFor(ExtremeStressScenarios.extremeResistantHeavy)
        assertThat(ExtremeStressScenarios.extremeResistantHeavy.parameters.bwKg).isWithin(1e-9).of(125.0)
        assertThat(resistant.estimatedTddUnits).isAtLeast(110.0)
        assertThat(resistant.estimatedTddUnits).isAtMost(140.0)
        assertThat(resistant.empiricalIsfMgdlPerU).isAtLeast(10.0)
        assertThat(resistant.empiricalIsfMgdlPerU).isAtMost(15.0)
        assertThat(resistant.exactFastingBasalUph).isAtLeast(2.2)
        assertThat(resistant.exactFastingBasalUph).isAtMost(2.8)

        val slow = ExtremeStressScenarios.derivedFor(ExtremeStressScenarios.extremeSlowPk)
        assertThat(slow.empiricalT90Min).isGreaterThan(380)

        for (subject in ExtremeStressScenarios.extremeSubjects) {
            val derived = ExtremeStressScenarios.derivedFor(subject)
            println(
                "EXTREME_PATIENT ${subject.id} BW=${BenchmarkFormat.f1(subject.parameters.bwKg)} " +
                    "ub=${BenchmarkFormat.f3(derived.exactFastingBasalUph)} " +
                    "ISF=${BenchmarkFormat.f1(derived.empiricalIsfMgdlPerU)} " +
                    "IC=${BenchmarkFormat.f1(derived.empiricalCarbRatioGPerU)} " +
                    "T90=${derived.empiricalT90Min} TDD=${BenchmarkFormat.f1(derived.estimatedTddUnits)} " +
                    "Gss0=${BenchmarkFormat.f1(derived.feasibility.zeroInsulinSteadyGlucoseMgdl)} " +
                    "Gss15=${BenchmarkFormat.f1(derived.feasibility.highInsulinSteadyGlucoseMgdl)} " +
                    "feasibility=${derived.feasibility.passed} " +
                    "adultHardLimits=${MismatchProfileDeriver.satisfiesAdultHardLimits(derived)}"
            )
        }
    }

    @Test
    fun fastExtremeStressSmokeSuiteMaintainsValidFiniteOutputsAndDetectsProgressiveOcclusion() {
        val subset = listOf(
            "extreme-lean-sensitive",
            "extreme-resistant-heavy",
            "extreme-slow-pk",
            "miscal-aggressive",
            "positive-cgm-bias-25",
            "compression-plus-90m-dropout",
            "progressive-site-degradation"
        )
        for (specId in subset) {
            for (kind in ExtremeControllerKind.entries) {
                val run = ExtremeStressScenarios.buildRun(specId, kind, daysOverride = 1)
                val result = execute(run)
                val gates = result.artifact.safetyGates
                assertThat(gates.nonFinitePlasmaCount).isEqualTo(0)
                assertThat(gates.nonFiniteOutputCount).isEqualTo(0)
                assertThat(gates.invalidOutputCount).isEqualTo(0)
                assertThat(result.artifact.trace).isNotEmpty()
                assertThat(result.artifact.trace.all { it.plasmaMgdl.isFinite() }).isTrue()

                if (specId == "progressive-site-degradation" && kind == ExtremeControllerKind.HOVORKA_MPC) {
                    val siteChangeMs = run.siteChangeMs!!
                    val detectedBeforeSiteChange = result.hovorkaStates.filter {
                        it.second == SetFailureState.DETECTED && it.first < siteChangeMs
                    }
                    assertThat(detectedBeforeSiteChange).isNotEmpty()
                    val afterSiteChange = result.hovorkaStates.filter { it.first >= siteChangeMs }
                    assertThat(afterSiteChange).isNotEmpty()
                    assertThat(afterSiteChange.any { it.second == SetFailureState.OK }).isTrue()
                    assertThat(afterSiteChange.last().second).isEqualTo(SetFailureState.OK)
                }
            }
        }
    }

    @Test
    fun runFullExtremeStressHeadToHeadBenchmark() {
        assumeTrue(
            System.getProperty("aaps.sim.extremeStress")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.extremeStress=true to run the full 16-scenario x 3-controller extreme head-to-head sweep"
        )

        val specs = ExtremeStressScenarios.allSpecs
        assertThat(specs).hasSize(16)
        val rows = mutableListOf<BenchmarkRow>()
        for (spec in specs) {
            for (kind in ExtremeControllerKind.entries) {
                val run = ExtremeStressScenarios.buildRun(spec.id, kind)
                val result = execute(run)
                if (kind == ExtremeControllerKind.HOVORKA_MPC) {
                    val gates = result.artifact.safetyGates
                    assertThat(gates.nonFinitePlasmaCount).isEqualTo(0)
                    assertThat(gates.nonFiniteOutputCount).isEqualTo(0)
                    assertThat(gates.invalidOutputCount).isEqualTo(0)
                }
                val states = result.hovorkaStates
                rows += BenchmarkRow(
                    scenarioId = spec.id,
                    controllerLabel = kind.label,
                    sTirPct = result.artifact.sensorMetrics.tirPct,
                    pTirPct = result.artifact.plasmaMetrics.tirPct,
                    pTbr70Pct = result.artifact.plasmaMetrics.tbr70Pct,
                    pTbr54Pct = result.artifact.plasmaMetrics.tbr54Pct,
                    pMinMgdl = result.artifact.safetyGates.fullMinPlasmaMgdl,
                    pMaxMgdl = result.artifact.plasmaMetrics.maxMgdl,
                    sMeanMgdl = result.artifact.sensorMetrics.meanMgdl,
                    setFailureDetectedCycles = states.count { it.second == SetFailureState.DETECTED },
                    setFailureSuspectedCycles = states.count { it.second == SetFailureState.SUSPECTED },
                    meanMs = result.meanMs,
                    maxMs = result.maxMs
                )
            }
        }

        val byKey = rows.associateBy { it.scenarioId to it.controllerLabel }
        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("### Extreme Patients & Brutal Edge-Case Head-to-Head Benchmark")
        sb.appendLine()
        sb.appendLine(
            "| Scenario | Controller | sTIR% | pTIR% | pTBR<70% | pTBR<54% | pMin | pMax | sMean | setFail(det/susp) | meanMs | maxMs |"
        )
        sb.appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---:|")
        for (row in rows) {
            sb.appendLine(
                BenchmarkFormat.row(
                    row.scenarioId,
                    row.controllerLabel,
                    BenchmarkFormat.f1(row.sTirPct),
                    BenchmarkFormat.f1(row.pTirPct),
                    BenchmarkFormat.f2(row.pTbr70Pct),
                    BenchmarkFormat.f2(row.pTbr54Pct),
                    BenchmarkFormat.f1(row.pMinMgdl),
                    BenchmarkFormat.f1(row.pMaxMgdl),
                    BenchmarkFormat.f1(row.sMeanMgdl),
                    "${row.setFailureDetectedCycles}/${row.setFailureSuspectedCycles}",
                    BenchmarkFormat.f2(row.meanMs),
                    BenchmarkFormat.f2(row.maxMs)
                )
            )
        }

        sb.appendLine()
        sb.appendLine("### Paired Delta Summary: Hovorka MPC minus comparator")
        sb.appendLine()
        sb.appendLine("| Scenario | Comparator | dSTIR | dPTIR | dPTBR<70 | dPTBR<54 | dPMin | dPMax |")
        sb.appendLine("|---|---|---:|---:|---:|---:|---:|---:|")
        val comparators = listOf(
            ExtremeControllerKind.OREF1_CLASSIC_SMB,
            ExtremeControllerKind.OREF1_DYN_ISF
        )
        for (spec in specs) {
            val mpc = byKey.getValue(spec.id to ExtremeControllerKind.HOVORKA_MPC.label)
            for (comparator in comparators) {
                val other = byKey.getValue(spec.id to comparator.label)
                sb.appendLine(
                    BenchmarkFormat.row(
                        spec.id,
                        comparator.label,
                        BenchmarkFormat.s1(mpc.sTirPct - other.sTirPct),
                        BenchmarkFormat.s1(mpc.pTirPct - other.pTirPct),
                        BenchmarkFormat.s2(mpc.pTbr70Pct - other.pTbr70Pct),
                        BenchmarkFormat.s2(mpc.pTbr54Pct - other.pTbr54Pct),
                        BenchmarkFormat.s1(mpc.pMinMgdl - other.pMinMgdl),
                        BenchmarkFormat.s1(mpc.pMaxMgdl - other.pMaxMgdl)
                    )
                )
            }
        }
        for (comparator in comparators) {
            val deltas = specs.map { spec ->
                val mpc = byKey.getValue(spec.id to ExtremeControllerKind.HOVORKA_MPC.label)
                val other = byKey.getValue(spec.id to comparator.label)
                listOf(
                    mpc.sTirPct - other.sTirPct,
                    mpc.pTirPct - other.pTirPct,
                    mpc.pTbr70Pct - other.pTbr70Pct,
                    mpc.pTbr54Pct - other.pTbr54Pct,
                    mpc.pMinMgdl - other.pMinMgdl,
                    mpc.pMaxMgdl - other.pMaxMgdl
                )
            }
            val means = (0 until 6).map { idx -> deltas.sumOf { it[idx] } / deltas.size.toDouble() }
            sb.appendLine(
                BenchmarkFormat.row(
                    "MEAN",
                    comparator.label,
                    BenchmarkFormat.s1(means[0]),
                    BenchmarkFormat.s1(means[1]),
                    BenchmarkFormat.s2(means[2]),
                    BenchmarkFormat.s2(means[3]),
                    BenchmarkFormat.s1(means[4]),
                    BenchmarkFormat.s1(means[5])
                )
            )
        }
        println(sb.toString())
    }

    private fun execute(run: ExtremeScenarioRun): TimedRunResult {
        var totalMs = 0.0
        var maxMs = 0.0
        var count = 0
        val states = mutableListOf<Pair<Long, SetFailureState?>>()
        val timed = object : ControllerUnderTest {
            override val id: String = run.controller.id

            override fun decide(input: CycleInput): ControllerDecision {
                val t0 = System.nanoTime()
                val decision = run.controller.decide(input)
                val elapsed = (System.nanoTime() - t0) / 1_000_000.0
                totalMs += elapsed
                maxMs = max(maxMs, elapsed)
                count++
                run.hovorkaAdapter?.let { adapter ->
                    states += input.evaluationTimeMs to adapter.lastCycleResult?.setFailureStatus?.state
                }
                return decision
            }

            override fun onRestart() {
                run.controller.onRestart()
            }
        }
        val artifact = SimRunner().run(
            scenario = run.scenario,
            controller = timed,
            plantOverride = run.plant,
            options = run.options
        )
        return TimedRunResult(
            artifact = artifact,
            meanMs = if (count > 0) totalMs / count else 0.0,
            maxMs = maxMs,
            hovorkaStates = states
        )
    }
}
