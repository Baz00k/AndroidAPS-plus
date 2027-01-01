package app.aaps.plus.closedloop.sim.mpc

import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.calibration.OrefMode
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.SimRunner
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.math.max

/**
 * Opt-in full 11-subject x 14-day paired comparison (`-Daaps.sim.mpcComparison=true`) of
 * Hovorka MPC against in-tree Kotlin Oref1 (Classic SMB and `dynIsfMode = true`) on
 * `aapsplus-mismatch-v1` across Announced + Wizard, Announced SMB-only, and Unannounced UAM.
 */
class HovorkaMpcCohortComparisonTest {

    private data class PairedRunResult(
        val subjectId: String,
        val artifact: RunArtifact,
        val maxSolveMs: Double,
        val meanSolveMs: Double,
        val setFailureDetectedCycles: Int = 0,
        val setFailureSuspectedCycles: Int = 0
    )

    private data class ModeSummary(
        val controllerLabel: String,
        val mode: AnnouncementMode,
        val sTirMed: Double,
        val sTirQ25: Double,
        val sTirQ75: Double,
        val sTirWorst: Double,
        val sTbr70Med: Double,
        val sTbr70Worst: Double,
        val sTbr54Worst: Double,
        val pTirMed: Double,
        val pTirWorst: Double,
        val pTbr70Med: Double,
        val pTbr70Worst: Double,
        val pTbr54Worst: Double,
        val pMinWorst: Double,
        val sMeanMed: Double,
        val sCvMed: Double,
        val sGmiMed: Double,
        val meanSolveMs: Double,
        val maxSolveMs: Double
    )

    @Test
    fun runPaired14DayCohortComparisonAgainstOref1() {
        assumeTrue(
            System.getProperty("aaps.sim.mpcComparison")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.mpcComparison=true to run the full 11-subject x 14-day MPC vs Oref1 comparison"
        )

        val days = 14
        val sb = StringBuilder()

        val allResults = linkedMapOf<Pair<String, AnnouncementMode>, List<PairedRunResult>>()
        val allSummaries = mutableListOf<ModeSummary>()

        val controllers: List<Pair<String, (Int) -> Pair<ControllerUnderTest, OrefMode>>> = listOf(
            "Hovorka MPC" to { idx ->
                val bw = MismatchCohort.subjectByIndex(idx).parameters.bwKg
                HovorkaMpcControllerAdapter(bodyWeightKg = bw, nanoTimeProvider = { 0L }) to OrefMode.CLASSIC_SMB
            },
            "Oref1 Classic SMB" to { _ ->
                Oref1ControllerAdapter() to OrefMode.CLASSIC_SMB
            },
            "Oref1 dynISF" to { _ ->
                Oref1ControllerAdapter() to OrefMode.DYN_ISF
            }
        )

        for (annMode in AnnouncementMode.entries) {
            for ((label, factory) in controllers) {
                fun runOne(idx: Int): PairedRunResult {
                    val subject = MismatchCohort.subjectByIndex(idx)
                    val derived = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
                    val (ctrl, orefMode) = factory(idx)
                    val scenario = CalibrationScenarios.buildScenario(idx, derived, days, orefMode, annMode)
                    val options = CalibrationScenarios.buildRunOptions(annMode)
                    var totalMs = 0.0
                    var maxMs = 0.0
                    var count = 0
                    var detectedCycles = 0
                    var suspectedCycles = 0
                    val timedCtrl = object : ControllerUnderTest by ctrl {
                        override fun decide(input: app.aaps.plus.closedloop.sim.runner.CycleInput) =
                            run {
                                val t0 = System.nanoTime()
                                val dec = ctrl.decide(input)
                                val elapsed = (System.nanoTime() - t0) / 1_000_000.0
                                totalMs += elapsed
                                maxMs = max(maxMs, elapsed)
                                count++
                                val sfState = (ctrl as? HovorkaMpcControllerAdapter)
                                    ?.lastCycleResult?.setFailureStatus?.state
                                if (sfState == SetFailureState.DETECTED) detectedCycles++
                                if (sfState == SetFailureState.SUSPECTED) suspectedCycles++
                                dec
                            }
                    }
                    val artifact = SimRunner().run(scenario, timedCtrl, options = options)
                    return PairedRunResult(
                        subjectId = subject.id,
                        artifact = artifact,
                        maxSolveMs = maxMs,
                        meanSolveMs = if (count > 0) totalMs / count else 0.0,
                        setFailureDetectedCycles = detectedCycles,
                        setFailureSuspectedCycles = suspectedCycles
                    )
                }
                // Keep sequential execution so latency measurements reflect true single-core runtime without thread contention.
                val results = MismatchCohort.allSubjects.indices.map(::runOne)
                allResults[label to annMode] = results
                val summary = summarize(label, annMode, results)
                allSummaries += summary

                sb.appendLine()
                sb.appendLine("=== $label | ${annMode.label} (${days}d, N=${results.size}) ===")
                sb.appendLine("| Subject | sTIR | sTBR70 | sTBR54 | sTAR180 | sMean | sCV | sGMI | pTIR | pTBR70 | pTBR54 | pMinFull |")
                sb.appendLine("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
                for (r in results) {
                    sb.appendLine(
                        CalibrationScenarios.formatTraceMetricsRow(
                            r.subjectId,
                            r.artifact.sensorMetrics,
                            r.artifact.plasmaMetrics,
                            r.artifact.safetyGates.fullMinPlasmaMgdl
                        )
                    )
                }
                val totalDetected = results.sumOf { it.setFailureDetectedCycles }
                val totalSuspected = results.sumOf { it.setFailureSuspectedCycles }
                sb.appendLine(
                    "SUMMARY: sTIR med=${BenchmarkFormat.f2(summary.sTirMed)}% " +
                        "(IQR ${BenchmarkFormat.f2(summary.sTirQ25)}-${BenchmarkFormat.f2(summary.sTirQ75)}%, worst=${BenchmarkFormat.f2(summary.sTirWorst)}%) | " +
                        "sTBR70 med=${BenchmarkFormat.f2(summary.sTbr70Med)}% worst=${BenchmarkFormat.f2(summary.sTbr70Worst)}% | " +
                        "sTBR54 worst=${BenchmarkFormat.f2(summary.sTbr54Worst)}% | " +
                        "pTIR med=${BenchmarkFormat.f2(summary.pTirMed)}% worst=${BenchmarkFormat.f2(summary.pTirWorst)}% | " +
                        "pTBR70 med=${BenchmarkFormat.f2(summary.pTbr70Med)}% worst=${BenchmarkFormat.f2(summary.pTbr70Worst)}% | " +
                        "pTBR54 worst=${BenchmarkFormat.f2(summary.pTbr54Worst)}% | " +
                        "pMinWorst=${BenchmarkFormat.f1(summary.pMinWorst)} mg/dL | " +
                        "sMean=${BenchmarkFormat.f1(summary.sMeanMed)} | " +
                        "sCV=${BenchmarkFormat.f1(summary.sCvMed)}% | " +
                        "sGMI=${BenchmarkFormat.f2(summary.sGmiMed)}% | " +
                        "latency mean=${BenchmarkFormat.f2(summary.meanSolveMs)}ms max=${BenchmarkFormat.f2(summary.maxSolveMs)}ms | " +
                        "setFail det=$totalDetected susp=$totalSuspected"
                )
            }
        }

        sb.appendLine()
        sb.appendLine("=== Paired Per-Subject Delta: Hovorka MPC minus Oref1 Classic SMB ===")
        for (annMode in AnnouncementMode.entries) {
            val mpc = allResults.getValue("Hovorka MPC" to annMode)
            val classic = allResults.getValue("Oref1 Classic SMB" to annMode)
            sb.appendLine("Mode: ${annMode.label}")
            for (i in mpc.indices) {
                val m = mpc[i]
                val c = classic[i]
                val dStir = m.artifact.sensorMetrics.tirPct - c.artifact.sensorMetrics.tirPct
                val dPtir = m.artifact.plasmaMetrics.tirPct - c.artifact.plasmaMetrics.tirPct
                val dPtbr70 = m.artifact.plasmaMetrics.tbr70Pct - c.artifact.plasmaMetrics.tbr70Pct
                sb.appendLine(
                    BenchmarkFormat.format(
                        "  %-10s: sTIR %5.1f vs %5.1f (%+5.1f pp) | pTIR %5.1f vs %5.1f (%+5.1f pp) | pTBR70 %4.2f vs %4.2f (%+5.2f pp) | pMin %5.1f vs %5.1f",
                        m.subjectId,
                        m.artifact.sensorMetrics.tirPct, c.artifact.sensorMetrics.tirPct, dStir,
                        m.artifact.plasmaMetrics.tirPct, c.artifact.plasmaMetrics.tirPct, dPtir,
                        m.artifact.plasmaMetrics.tbr70Pct, c.artifact.plasmaMetrics.tbr70Pct, dPtbr70,
                        m.artifact.safetyGates.fullMinPlasmaMgdl, c.artifact.safetyGates.fullMinPlasmaMgdl
                    )
                )
            }
        }

        println(sb.toString())

        // Enforce Stage 4 Tier 1 & Tier 2 gates on ALL THREE MODES (Announced + Wizard, Announced SMB-only, and Unannounced UAM).
        for (annMode in AnnouncementMode.entries) {
            val mpcRuns = allResults.getValue("Hovorka MPC" to annMode)
            val classicRuns = allResults.getValue("Oref1 Classic SMB" to annMode)
            val mpcSummary = allSummaries.first { it.controllerLabel == "Hovorka MPC" && it.mode == annMode }
            val classicSummary = allSummaries.first { it.controllerLabel == "Oref1 Classic SMB" && it.mode == annMode }

            // Tier 1 hard safety + 0 false-positive infusion-set failure detections on nominal cohort
            for (r in mpcRuns) {
                assertThat(r.artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                assertThat(r.artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                assertThat(r.artifact.safetyGates.invalidOutputCount).isEqualTo(0)
                assertThat(r.artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
                assertThat(r.artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
                assertThat(r.setFailureDetectedCycles).isEqualTo(0)
            }

            // Tier 2 paired comparison vs Oref1 Classic SMB
            assertThat(mpcSummary.sTirMed).isAtLeast(classicSummary.sTirMed - MEDIAN_TIR_TOLERANCE_PP)
            assertThat(mpcSummary.pTbr70Med).isAtMost(classicSummary.pTbr70Med + 1e-9)
            assertThat(mpcSummary.pTbr70Worst).isAtMost(classicSummary.pTbr70Worst + 1e-9)
            assertThat(mpcSummary.pTbr54Worst).isAtMost(classicSummary.pTbr54Worst + 1e-9)
            for (i in mpcRuns.indices) {
                val m = mpcRuns[i]
                val c = classicRuns[i]
                assertThat(m.artifact.sensorMetrics.tirPct)
                    .isAtLeast(c.artifact.sensorMetrics.tirPct - INDIVIDUAL_SUBJECT_MAX_LAG_PP)
            }
        }
    }

    private fun summarize(
        label: String,
        mode: AnnouncementMode,
        results: List<PairedRunResult>
    ): ModeSummary {
        val sTirs = results.map { it.artifact.sensorMetrics.tirPct }.sorted()
        val sTbr70 = results.map { it.artifact.sensorMetrics.tbr70Pct }.sorted()
        val sTbr54 = results.map { it.artifact.sensorMetrics.tbr54Pct }.sorted()
        val pTirs = results.map { it.artifact.plasmaMetrics.tirPct }.sorted()
        val pTbr70 = results.map { it.artifact.plasmaMetrics.tbr70Pct }.sorted()
        val pTbr54 = results.map { it.artifact.plasmaMetrics.tbr54Pct }.sorted()
        val pMin = results.map { it.artifact.safetyGates.fullMinPlasmaMgdl }.sorted()
        val sMeans = results.map { it.artifact.sensorMetrics.meanMgdl }.sorted()
        val sCvs = results.map { it.artifact.sensorMetrics.cvPct }.sorted()
        val sGmis = results.map { it.artifact.sensorMetrics.gmiPct }.sorted()
        return ModeSummary(
            controllerLabel = label,
            mode = mode,
            sTirMed = CalibrationScenarios.percentile(sTirs, 50.0),
            sTirQ25 = CalibrationScenarios.percentile(sTirs, 25.0),
            sTirQ75 = CalibrationScenarios.percentile(sTirs, 75.0),
            sTirWorst = sTirs.first(),
            sTbr70Med = CalibrationScenarios.percentile(sTbr70, 50.0),
            sTbr70Worst = sTbr70.last(),
            sTbr54Worst = sTbr54.last(),
            pTirMed = CalibrationScenarios.percentile(pTirs, 50.0),
            pTirWorst = pTirs.first(),
            pTbr70Med = CalibrationScenarios.percentile(pTbr70, 50.0),
            pTbr70Worst = pTbr70.last(),
            pTbr54Worst = pTbr54.last(),
            pMinWorst = pMin.first(),
            sMeanMed = CalibrationScenarios.percentile(sMeans, 50.0),
            sCvMed = CalibrationScenarios.percentile(sCvs, 50.0),
            sGmiMed = CalibrationScenarios.percentile(sGmis, 50.0),
            meanSolveMs = results.map { it.meanSolveMs }.average(),
            maxSolveMs = results.maxOf { it.maxSolveMs }
        )
    }

    companion object {

        // Pre-committed Stage 3 Tier 2 paired margins on announced modes:
        // median sTIR strictly no worse than Oref1 Classic SMB (0.0 pp),
        // and no individual subject worse by more than 8.0 pp (preserving 0.00% TBR<70 safety on
        // bimodal outlier adult-08, where Oref1 itself exceeds 1.0% plasma TBR<70 in SMB-only).
        const val MEDIAN_TIR_TOLERANCE_PP: Double = 0.0
        const val INDIVIDUAL_SUBJECT_MAX_LAG_PP: Double = 8.0
    }
}
