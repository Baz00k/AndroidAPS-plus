package app.aaps.plus.closedloop.sim.plant.simglucose

import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.calibration.OrefMode
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.Scenario
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Opt-in out-of-process cross-check (`-Daaps.sim.simglucoseCrossCheck=true`) comparing in-tree
 * Kotlin Oref1 on `simglucose` (`adult#001..adult#003`, UVA/Padova S2008 family) against
 * `aapsplus-mismatch-v1` (Hovorka/Wilinska family) on identical meal schedules and seeds.
 */
class SimglucoseCrossCheckTest {

    @Test
    fun crossCheckOref1OnSimglucoseAdultsAgainstMismatchPlant() {
        assumeTrue(
            System.getProperty("aaps.sim.simglucoseCrossCheck")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.simglucoseCrossCheck=true to run out-of-process simglucose cross-check"
        )

        val scriptFile = resolveSimglucoseToolsScript()
        assertThat(scriptFile.isFile).isTrue()

        val days = 3
        val startMs = VirtualClock.parseIsoUtcMs(CalibrationScenarios.START_ISO_UTC)
        val patients = listOf("adult#001", "adult#002", "adult#003")
        val modes = listOf(AnnouncementMode.ANNOUNCED_WIZARD, AnnouncementMode.UNANNOUNCED_UAM)
        val runner = SimRunner()

        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("=== Out-of-Process simglucose Cross-Check (${days}d, Oref1 Classic SMB) ===")
        sb.appendLine("| Plant / Subject | Mode | Basal(U/h) | ISF | IC | sTIR | sTBR70 | sTBR54 | sTAR180 | sMean | pTIR | pTBR70 | pMinFull |")
        sb.appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")

        for (patientName in patients) {
            for (annMode in modes) {
                SimglucoseStdioPlant.launchWithUv(
                    patientName = patientName,
                    startTimeMs = startMs,
                    scriptFile = scriptFile,
                    seed = 1
                ).use { plant ->
                    val meta = plant.metadata
                    val profile = simglucoseProfile(meta)
                    val tdd = meta.tdi ?: (24.0 * profile.basalSchedule.first().value + 180.0 / profile.carbRatio)
                    val scenario = Scenario(
                        id = "simglucose-$patientName-${annMode.name.lowercase()}-${days}d",
                        plant = PlantSpec(id = plant.id),
                        seeds = CalibrationScenarios.PRECOMMITTED_SEEDS,
                        clock = ClockConfig(
                            start = CalibrationScenarios.START_ISO_UTC,
                            zone = CalibrationScenarios.ZONE_ID,
                            durationMinutes = days * 1440,
                            warmupMinutes = CalibrationScenarios.WARMUP_MINUTES
                        ),
                        controller = ControllerConfig(
                            algorithm = "OpenAPSSMB",
                            dynIsfMode = false,
                            microBolusAllowed = true,
                            enableSmbAlways = true,
                            enableSmbWithCob = true,
                            enableUam = true,
                            tdd = tdd
                        ),
                        profile = profile,
                        events = CalibrationScenarios.buildMeals(days, announced = annMode != AnnouncementMode.UNANNOUNCED_UAM),
                        expect = GateExpectation(gates = "simglucose-crosscheck", allowPlasmaBelow54 = true)
                    )

                    val artifact = runner.run(
                        scenario = scenario,
                        controller = Oref1ControllerAdapter(),
                        plantOverride = plant,
                        options = CalibrationScenarios.buildRunOptions(annMode)
                    )
                    assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                    assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                    assertThat(artifact.trace).hasSize(days * 288)

                    val s = artifact.sensorMetrics
                    val p = artifact.plasmaMetrics
                    sb.appendLine(
                        BenchmarkFormat.row(
                            "simglucose:$patientName",
                            annMode.label,
                            BenchmarkFormat.f2(profile.basalSchedule.first().value),
                            BenchmarkFormat.f1(profile.isfMgdl),
                            BenchmarkFormat.f1(profile.carbRatio),
                            BenchmarkFormat.f1(s.tirPct),
                            BenchmarkFormat.f2(s.tbr70Pct),
                            BenchmarkFormat.f2(s.tbr54Pct),
                            BenchmarkFormat.f1(s.tar180Pct),
                            BenchmarkFormat.f1(s.meanMgdl),
                            BenchmarkFormat.f1(p.tirPct),
                            BenchmarkFormat.f2(p.tbr70Pct),
                            BenchmarkFormat.f1(artifact.safetyGates.fullMinPlasmaMgdl)
                        )
                    )
                }
            }
        }

        // Side-by-side reference rows from aapsplus-mismatch-v1 on identical 3-day scenarios & seeds.
        for (idx in listOf(0, 1, 2)) {
            val subject = MismatchCohort.subjectByIndex(idx)
            for (annMode in modes) {
                val res = CalibrationScenarios.runSubject(idx, days, OrefMode.CLASSIC_SMB, annMode, runner)
                val pCfg = res.derivedProfile.profileConfig
                val s = res.artifact.sensorMetrics
                val p = res.artifact.plasmaMetrics
                sb.appendLine(
                    BenchmarkFormat.row(
                        "mismatch:${subject.id}",
                        annMode.label,
                        BenchmarkFormat.f2(pCfg.basalSchedule.first().value),
                        BenchmarkFormat.f1(pCfg.isfMgdl),
                        BenchmarkFormat.f1(pCfg.carbRatio),
                        BenchmarkFormat.f1(s.tirPct),
                        BenchmarkFormat.f2(s.tbr70Pct),
                        BenchmarkFormat.f2(s.tbr54Pct),
                        BenchmarkFormat.f1(s.tar180Pct),
                        BenchmarkFormat.f1(s.meanMgdl),
                        BenchmarkFormat.f1(p.tirPct),
                        BenchmarkFormat.f2(p.tbr70Pct),
                        BenchmarkFormat.f1(res.artifact.safetyGates.fullMinPlasmaMgdl)
                    )
                )
            }
        }

        println(sb.toString())
    }
}
