package app.aaps.plus.closedloop.sim.calibration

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
                "| %-10s | %5.1f | %6.3f | %6.2f | %5.1f | %6.1f | %4.1f | %4d | %4d | %3d | %3.1f | %.4f | %5.1f | %6.1f | %5.1f |"
                    .format(
                        subject.id,
                        subject.parameters.bwKg,
                        d.exactFastingBasalUph,
                        p.basalSchedule.first().value,
                        p.isfMgdl,
                        d.clampIsfMgdlPerU,
                        p.carbRatio,
                        d.empiricalPeakActionMin,
                        d.empiricalT90Min,
                        d.fittedPeakMin,
                        d.fittedDiaHours,
                        d.iobCurveFitRmse,
                        d.estimatedTddUnits,
                        d.feasibility.zeroInsulinSteadyGlucoseMgdl,
                        d.feasibility.highInsulinSteadyGlucoseMgdl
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
                    "SUMMARY: sTIR median=%.2f%% (IQR %.2f-%.2f%%, worst=%.2f%%) | sTBR70 med=%.2f%% worst=%.2f%% | sTBR54 worst=%.2f%% | pTIR med=%.2f%% worst=%.2f%% | pTBR70 med=%.2f%% worst=%.2f%% | pTBR54 worst=%.2f%% | pMinWorst=%.1f mg/dL | sMean=%.1f | sCV=%.1f%% | sGMI=%.2f%%"
                        .format(
                            summary.sensorTirMedian,
                            summary.sensorTirQ25,
                            summary.sensorTirQ75,
                            summary.sensorTirWorst,
                            summary.sensorTbr70Median,
                            summary.sensorTbr70Worst,
                            summary.sensorTbr54Worst,
                            summary.plasmaTirMedian,
                            summary.plasmaTirWorst,
                            summary.plasmaTbr70Median,
                            summary.plasmaTbr70Worst,
                            summary.plasmaTbr54Worst,
                            summary.plasmaMinWorstMgdl,
                            summary.sensorMeanMedian,
                            summary.sensorCvMedian,
                            summary.sensorGmiMedian
                        )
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
