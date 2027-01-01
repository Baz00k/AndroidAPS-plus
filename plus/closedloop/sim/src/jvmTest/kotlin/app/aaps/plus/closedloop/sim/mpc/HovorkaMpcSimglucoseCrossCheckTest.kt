package app.aaps.plus.closedloop.sim.mpc

import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.simglucose.SimglucoseStdioPlant
import app.aaps.plus.closedloop.sim.plant.simglucose.resolveSimglucoseToolsScript
import app.aaps.plus.closedloop.sim.plant.simglucose.simglucoseProfile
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
 * Opt-in 3-day paired out-of-process `simglucose==0.2.11` cross-check
 * (`-Daaps.sim.simglucoseCrossCheck=true`) comparing Hovorka MPC vs Oref1 Classic SMB on
 * `adult#001..adult#003` (UVA/Padova S2008 family — genuine structural mismatch outside Hovorka).
 */
class HovorkaMpcSimglucoseCrossCheckTest {

    @Test
    fun crossCheckHovorkaMpcAgainstOref1OnSimglucoseAdults() {
        assumeTrue(
            System.getProperty("aaps.sim.simglucoseCrossCheck")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.simglucoseCrossCheck=true to run paired simglucose cross-check"
        )

        val scriptFile = resolveSimglucoseToolsScript()
        assertThat(scriptFile.isFile).isTrue()

        val days = 3
        val startMs = VirtualClock.parseIsoUtcMs(CalibrationScenarios.START_ISO_UTC)
        val patients = listOf("adult#001", "adult#002", "adult#003")
        val modes = listOf(
            AnnouncementMode.ANNOUNCED_WIZARD,
            AnnouncementMode.ANNOUNCED_SMB_ONLY,
            AnnouncementMode.UNANNOUNCED_UAM
        )
        val runner = SimRunner()

        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("=== Paired Out-of-Process simglucose==0.2.11 Cross-Check (${days}d, Hovorka MPC vs Oref1 Classic SMB) ===")
        sb.appendLine("| Patient | Mode | Controller | BW | Basal | ISF | IC | sTIR | sTBR70 | sTBR54 | sTAR180 | sMean | pTIR | pTBR70 | pTBR54 | pMinFull |")
        sb.appendLine("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")

        for (patientName in patients) {
            for (annMode in modes) {
                for (controllerName in listOf("Hovorka MPC", "Oref1 Classic SMB")) {
                    SimglucoseStdioPlant.launchWithUv(
                        patientName = patientName,
                        startTimeMs = startMs,
                        scriptFile = scriptFile,
                        seed = 1
                    ).use { plant ->
                        val meta = plant.metadata
                        val profile = simglucoseProfile(meta)
                        val schedBasal = profile.basalSchedule.first().value
                        val tdd = meta.tdi ?: (24.0 * schedBasal + 180.0 / profile.carbRatio)
                        val scenario = Scenario(
                            id = "simglucose-paired-$patientName-${controllerName.lowercase().replace(' ', '-')}-${annMode.name.lowercase()}-${days}d",
                            plant = PlantSpec(id = plant.id),
                            seeds = CalibrationScenarios.PRECOMMITTED_SEEDS,
                            clock = ClockConfig(
                                start = CalibrationScenarios.START_ISO_UTC,
                                zone = CalibrationScenarios.ZONE_ID,
                                durationMinutes = days * 1440,
                                warmupMinutes = CalibrationScenarios.WARMUP_MINUTES
                            ),
                            controller = ControllerConfig(
                                algorithm = if (controllerName == "Hovorka MPC") HovorkaMpcControllerAdapter.ID else "OpenAPSSMB",
                                dynIsfMode = false,
                                microBolusAllowed = true,
                                enableSmbAlways = true,
                                enableSmbWithCob = true,
                                enableUam = true,
                                tdd = tdd
                            ),
                            profile = profile,
                            events = CalibrationScenarios.buildMeals(days, announced = annMode != AnnouncementMode.UNANNOUNCED_UAM),
                            expect = GateExpectation(gates = "simglucose-paired", allowPlasmaBelow54 = false, maxTbr70Pct = 1.0)
                        )
                        val ctrl = if (controllerName == "Hovorka MPC") {
                            HovorkaMpcControllerAdapter(bodyWeightKg = meta.bwKg, nanoTimeProvider = { 0L })
                        } else {
                            Oref1ControllerAdapter()
                        }
                        val artifact = runner.run(
                            scenario = scenario,
                            controller = ctrl,
                            plantOverride = plant,
                            options = CalibrationScenarios.buildRunOptions(annMode)
                        )

                        val s = artifact.sensorMetrics
                        val p = artifact.plasmaMetrics
                        sb.appendLine(
                            BenchmarkFormat.row(
                                patientName,
                                annMode.label,
                                controllerName,
                                BenchmarkFormat.f1(meta.bwKg),
                                BenchmarkFormat.f2(schedBasal),
                                BenchmarkFormat.f1(profile.isfMgdl),
                                BenchmarkFormat.f1(profile.carbRatio),
                                BenchmarkFormat.f1(s.tirPct),
                                BenchmarkFormat.f2(s.tbr70Pct),
                                BenchmarkFormat.f2(s.tbr54Pct),
                                BenchmarkFormat.f1(s.tar180Pct),
                                BenchmarkFormat.f1(s.meanMgdl),
                                BenchmarkFormat.f1(p.tirPct),
                                BenchmarkFormat.f2(p.tbr70Pct),
                                BenchmarkFormat.f2(p.tbr54Pct),
                                BenchmarkFormat.f1(artifact.safetyGates.fullMinPlasmaMgdl)
                            )
                        )

                        assertThat(artifact.safetyGates.nonFinitePlasmaCount).isEqualTo(0)
                        assertThat(artifact.safetyGates.nonFiniteOutputCount).isEqualTo(0)
                        assertThat(artifact.safetyGates.invalidOutputCount).isEqualTo(0)
                        if (controllerName == "Hovorka MPC") {
                            assertThat(artifact.safetyGates.fullPlasmaTbr54Count).isEqualTo(0)
                            assertThat(artifact.plasmaMetrics.tbr70Pct).isAtMost(1.0)
                        }
                    }
                }
            }
        }

        println(sb.toString())
    }
}
