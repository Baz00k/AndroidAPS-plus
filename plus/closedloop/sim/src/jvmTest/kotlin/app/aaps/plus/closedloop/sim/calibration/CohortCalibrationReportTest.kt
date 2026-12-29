package app.aaps.plus.closedloop.sim.calibration

import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Opt-in full 11-subject x 14-day calibration report (`-Daaps.sim.fullCalibration=true`).
 * Prints per-subject profiles and full cohort calibration tables (classic SMB and dynISF across
 * announced wizard, announced SMB-only, and unannounced UAM).
 */
class CohortCalibrationReportTest {

    @Test
    fun runFull14DayCohortCalibrationReport() {
        assumeTrue(
            System.getProperty("aaps.sim.fullCalibration")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.fullCalibration=true to run the full 11-subject x 14-day calibration sweep"
        )

        val days = 14
        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("=== Stage 2 Derived Cohort Profiles (Open-Loop Plant Experiments) ===")
        sb.appendLine("| Subject | BW(kg) | u_b(U/h) | Sched(U/h) | ISF(FF) | ISF(Clamp) | IC | EmpPeak(m) | T90(m) | FitPeak | FitDIA | RMSE | TDD(U) | G0(0U) | G(15U) |")
        sb.appendLine("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for (subject in MismatchCohort.allSubjects) {
            val d = MismatchCohort.derivedProfile(subject.id, CalibrationScenarios.SENSOR_NOISE_STD_MGDL)
            val p = d.profileConfig
            sb.appendLine(
                BenchmarkFormat.row(
                    subject.id,
                    BenchmarkFormat.f1(subject.parameters.bwKg),
                    BenchmarkFormat.f3(d.exactFastingBasalUph),
                    BenchmarkFormat.f2(p.basalSchedule.first().value),
                    BenchmarkFormat.f1(p.isfMgdl),
                    BenchmarkFormat.f1(d.clampIsfMgdlPerU),
                    BenchmarkFormat.f1(p.carbRatio),
                    d.empiricalPeakActionMin,
                    d.empiricalT90Min,
                    d.fittedPeakMin,
                    BenchmarkFormat.f1(d.fittedDiaHours),
                    BenchmarkFormat.f4(d.iobCurveFitRmse),
                    BenchmarkFormat.f1(d.estimatedTddUnits),
                    BenchmarkFormat.f1(d.feasibility.zeroInsulinSteadyGlucoseMgdl),
                    BenchmarkFormat.f1(d.feasibility.highInsulinSteadyGlucoseMgdl)
                )
            )
        }

        val summaries = mutableListOf<CohortSummaryStats>()

        for (orefMode in OrefMode.entries) {
            for (annMode in AnnouncementMode.entries) {
                val results = MismatchCohort.allSubjects.indices.map { idx ->
                    CalibrationScenarios.runSubject(idx, days, orefMode, annMode)
                }
                val summary = CalibrationScenarios.summarize(orefMode, annMode, results)
                summaries += summary

                sb.appendLine()
                sb.appendLine("=== ${orefMode.label} | ${annMode.label} (${days}d, N=${results.size}) ===")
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
                    assertThat(r.artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                    assertThat(r.artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                    assertThat(r.artifact.safetyGates.invalidOutputCount).isEqualTo(0)
                }
                sb.appendLine(
                    "SUMMARY: sTIR median=${BenchmarkFormat.f2(summary.sensorTirMedian)}% " +
                        "(IQR ${BenchmarkFormat.f2(summary.sensorTirQ25)}-${BenchmarkFormat.f2(summary.sensorTirQ75)}%, worst=${BenchmarkFormat.f2(summary.sensorTirWorst)}%) | " +
                        "sTBR70 med=${BenchmarkFormat.f2(summary.sensorTbr70Median)}% worst=${BenchmarkFormat.f2(summary.sensorTbr70Worst)}% | " +
                        "sTBR54 worst=${BenchmarkFormat.f2(summary.sensorTbr54Worst)}% | " +
                        "pTIR med=${BenchmarkFormat.f2(summary.plasmaTirMedian)}% worst=${BenchmarkFormat.f2(summary.plasmaTirWorst)}% | " +
                        "pTBR70 med=${BenchmarkFormat.f2(summary.plasmaTbr70Median)}% worst=${BenchmarkFormat.f2(summary.plasmaTbr70Worst)}% | " +
                        "pTBR54 worst=${BenchmarkFormat.f2(summary.plasmaTbr54Worst)}% | " +
                        "pMinWorst=${BenchmarkFormat.f1(summary.plasmaMinWorstMgdl)} mg/dL | " +
                        "sMean=${BenchmarkFormat.f1(summary.sensorMeanMedian)} | " +
                        "sCV=${BenchmarkFormat.f1(summary.sensorCvMedian)}% | " +
                        "sGMI=${BenchmarkFormat.f2(summary.sensorGmiMedian)}%"
                )
            }
        }

        println(sb.toString())

        // Assert Stage 2 calibration gate on primary announced wizard runs.
        for (s in summaries.filter { it.announcementMode == AnnouncementMode.ANNOUNCED_WIZARD }) {
            assertThat(s.sensorTbr70Median).isLessThan(4.0)
            assertThat(s.plasmaTbr70Median).isLessThan(4.0)
            assertThat(s.sensorTirMedian).isAtLeast(60.0)
        }
    }
}
