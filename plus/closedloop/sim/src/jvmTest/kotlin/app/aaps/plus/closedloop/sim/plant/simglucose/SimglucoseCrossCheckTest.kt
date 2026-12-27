package app.aaps.plus.closedloop.sim.plant.simglucose

import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.calibration.OrefMode
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Opt-in out-of-process cross-check (`-Daaps.sim.simglucoseCrossCheck=true`) comparing in-tree
 * Kotlin Oref1 on `simglucose` (`adult#001..adult#003`, UVA/Padova S2008 family) against
 * `aapsplus-mismatch-v1` (Hovorka/Wilinska family) on identical meal schedules and seeds.
 */
class SimglucoseCrossCheckTest {

    private fun resolveToolsScript(): File {
        val fromProp = System.getProperty("aaps.sim.toolsDir")
        val dir = if (fromProp != null) File(fromProp) else File("tools")
        return File(dir, "simglucose_stdio_plant.py")
    }

    @Test
    fun crossCheckOref1OnSimglucoseAdultsAgainstMismatchPlant() {
        assumeTrue(
            System.getProperty("aaps.sim.simglucoseCrossCheck")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.simglucoseCrossCheck=true to run out-of-process simglucose cross-check"
        )

        val scriptFile = resolveToolsScript()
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
                    val schedBasal = roundTo05(meta.basalUph).coerceAtLeast(0.10)
                    val ic = meta.cr ?: 12.0
                    val isf = meta.cf ?: 40.0
                    val tdd = meta.tdi ?: (24.0 * schedBasal + 180.0 / ic)
                    val profile = ProfileConfig(
                        basalSchedule = listOf(ScheduleEntry(0, schedBasal)),
                        isfMgdl = round(isf * 10.0) / 10.0,
                        carbRatio = round(ic * 10.0) / 10.0,
                        targetMinMgdl = 100.0,
                        targetMaxMgdl = 110.0,
                        diaHours = 6.0,
                        peakMinutes = 75,
                        maxBasalUph = min(10.0, max(3.0, roundTo05(4.0 * schedBasal))),
                        maxIobUnits = min(22.0, max(7.0, roundTo05(0.35 * tdd))),
                        maxBolusUnits = min(17.0, max(8.0, roundTo05(120.0 / ic))),
                        basalStepUph = 0.05,
                        bolusStepUnits = 0.05,
                        sensorNoiseStdMgdl = CalibrationScenarios.SENSOR_NOISE_STD_MGDL
                    )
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
                        "| simglucose:%-9s | %-18s | %6.2f | %5.1f | %4.1f | %5.1f | %5.2f | %5.2f | %6.1f | %5.1f | %5.1f | %5.2f | %6.1f |"
                            .format(
                                patientName, annMode.label, schedBasal, profile.isfMgdl, profile.carbRatio,
                                s.tirPct, s.tbr70Pct, s.tbr54Pct, s.tar180Pct, s.meanMgdl,
                                p.tirPct, p.tbr70Pct, artifact.safetyGates.fullMinPlasmaMgdl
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
                    "| mismatch:%-11s | %-18s | %6.2f | %5.1f | %4.1f | %5.1f | %5.2f | %5.2f | %6.1f | %5.1f | %5.1f | %5.2f | %6.1f |"
                        .format(
                            subject.id, annMode.label, pCfg.basalSchedule.first().value, pCfg.isfMgdl, pCfg.carbRatio,
                            s.tirPct, s.tbr70Pct, s.tbr54Pct, s.tar180Pct, s.meanMgdl,
                            p.tirPct, p.tbr70Pct, res.artifact.safetyGates.fullMinPlasmaMgdl
                        )
                )
            }
        }

        println(sb.toString())
    }

    private fun roundTo05(v: Double): Double = round(v * 20.0) / 20.0
}
