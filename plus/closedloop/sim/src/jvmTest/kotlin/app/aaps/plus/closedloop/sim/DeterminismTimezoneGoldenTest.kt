package app.aaps.plus.closedloop.sim

import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.fakes.SimGolden
import app.aaps.plus.closedloop.sim.fakes.SimTestPaths
import app.aaps.plus.closedloop.sim.fakes.inZone
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScenarioJson
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale

class DeterminismTimezoneGoldenTest {

    private fun loadScenario(name: String) =
        ScenarioJson.decode(File(SimTestPaths.resolveResDir(), "scenarios/$name").readText())

    @Test
    fun sameScenarioAndSeedsProduceBitForBitIdenticalArtifacts() {
        val scenario = loadScenario("steady-meal-smb-utc.json")
        val runner = SimRunner()

        val run1 = runner.run(scenario, Oref1ControllerAdapter())
        val run2 = runner.run(scenario, Oref1ControllerAdapter())

        assertThat(run1.toJson()).isEqualTo(run2.toJson())
        assertThat(run1.formatGoldenSummary()).isEqualTo(run2.formatGoldenSummary())
        assertThat(run1.safetyGates.passed).isTrue()
    }

    @Test
    fun namedRandomSeedsAreIndependentAcrossStreams() {
        val base = loadScenario("kathmandu-announced-sensitivity.json")
        val changedMealSeed = base.copy(seeds = base.seeds.copy(mealJitter = base.seeds.mealJitter + 7))
        val changedNoiseSeed = base.copy(seeds = base.seeds.copy(sensorNoise = base.seeds.sensorNoise + 999))

        val runner = SimRunner()
        val aBase = runner.run(base, Oref1ControllerAdapter())
        val aMeal = runner.run(changedMealSeed, Oref1ControllerAdapter())
        val aNoise = runner.run(changedNoiseSeed, Oref1ControllerAdapter())

        assertThat(aBase.trace.map { it.cob }).isNotEqualTo(aMeal.trace.map { it.cob })
        assertThat(aBase.trace.take(4).map { it.sensorMgdl }).isEqualTo(aMeal.trace.take(4).map { it.sensorMgdl })

        assertThat(aBase.trace.map { it.sensorMgdl }).isNotEqualTo(aNoise.trace.map { it.sensorMgdl })
        assertThat(aBase.trace.map { it.cob }).isEqualTo(aNoise.trace.map { it.cob })
    }

    @Test
    fun pinnedTimezoneRunsAreIsolatedFromAmbientJvmZoneAndLocale() {
        val scenarioFiles = listOf(
            "steady-meal-smb-utc.json",
            "dst-prague-faults.json",
            "kathmandu-announced-sensitivity.json"
        )
        val runner = SimRunner()

        for (file in scenarioFiles) {
            val scenario = loadScenario(file)
            val fromNewYorkDe = inZone("America/New_York", Locale.GERMANY) {
                runner.run(scenario, Oref1ControllerAdapter())
            }
            val fromAucklandFr = inZone("Pacific/Auckland", Locale.FRENCH) {
                runner.run(scenario, Oref1ControllerAdapter())
            }
            assertThat(fromNewYorkDe.toJson()).isEqualTo(fromAucklandFr.toJson())
        }
    }

    @Test
    fun dstFallBackRepeatedHourResolvesBasalScheduleAndUtcOffsetCleanly() {
        // Europe/Prague fall-back on 2024-10-27: 00:30Z is 02:30 CEST (+02:00), 01:30Z is 02:30 CET (+01:00).
        val beforeFallbackMs = VirtualClock.parseIsoUtcMs("2024-10-27T00:30:00Z")
        val afterFallbackMs = VirtualClock.parseIsoUtcMs("2024-10-27T01:30:00Z")
        val clock = VirtualClock(beforeFallbackMs, "Europe/Prague")
        val profile = SimEffectiveProfile(
            ProfileConfig(
                basalSchedule = listOf(
                    ScheduleEntry(0, 0.8),
                    ScheduleEntry(7200, 1.2), // 02:00 local
                    ScheduleEntry(10800, 1.5) // 03:00 local
                ),
                isfMgdl = 50.0,
                carbRatio = 10.0,
                targetMinMgdl = 100.0,
                targetMaxMgdl = 100.0
            ),
            clock
        )

        assertThat(clock.utcOffsetMs(beforeFallbackMs)).isEqualTo(2 * 3600_000L)
        assertThat(clock.utcOffsetMs(afterFallbackMs)).isEqualTo(1 * 3600_000L)
        assertThat(profile.getBasal(beforeFallbackMs)).isEqualTo(1.2)
        assertThat(profile.getBasal(afterFallbackMs)).isEqualTo(1.2)
        assertThat(RunArtifact.fmt2(Double.NaN)).isEqualTo("NaN")
        assertThat(RunArtifact.fmt1(Double.POSITIVE_INFINITY)).isEqualTo("Inf")
        assertThat(RunArtifact.fmt1(Double.NEGATIVE_INFINITY)).isEqualTo("-Inf")
    }

    @Test
    fun golden_steadyMealSmbUtc() {
        val scenario = loadScenario("steady-meal-smb-utc.json")
        val artifact = SimRunner().run(scenario, Oref1ControllerAdapter())
        assertThat(artifact.safetyGates.passed).isTrue()
        SimGolden.assertMatches("steady-meal-smb-utc.txt", artifact.formatGoldenSummary())
    }

    @Test
    fun golden_dstPragueFaults() {
        val scenario = loadScenario("dst-prague-faults.json")
        val artifact = SimRunner().run(scenario, Oref1ControllerAdapter())
        assertThat(artifact.safetyGates.passed).isTrue()
        assertThat(artifact.firedFaults).isNotEmpty()
        // Confirm zero SMBs or TBRs are issued during the CGM GAP cycles (#12..#15).
        for (c in artifact.trace.filter { it.gapActive }) {
            assertThat(c.bolusOutcome).isNull()
            assertThat(c.tbrOutcome).isNull()
            assertThat(c.deliveredBolusUnits).isEqualTo(0.0)
        }
        SimGolden.assertMatches("dst-prague-faults.txt", artifact.formatGoldenSummary())
    }

    @Test
    fun golden_kathmanduAnnouncedSensitivity() {
        val scenario = loadScenario("kathmandu-announced-sensitivity.json")
        val artifact = SimRunner().run(scenario, Oref1ControllerAdapter())
        assertThat(artifact.safetyGates.passed).isTrue()
        SimGolden.assertMatches("kathmandu-announced-sensitivity.txt", artifact.formatGoldenSummary())
    }
}
