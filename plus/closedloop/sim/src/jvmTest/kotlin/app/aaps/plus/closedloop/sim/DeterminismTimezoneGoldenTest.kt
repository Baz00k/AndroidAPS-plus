package app.aaps.plus.closedloop.sim

import app.aaps.plus.closedloop.sim.fakes.SimGolden
import app.aaps.plus.closedloop.sim.fakes.inZone
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ScenarioJson
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale

class DeterminismTimezoneGoldenTest {

    private fun loadScenario(name: String) =
        ScenarioJson.decode(File("src/jvmTest/res/scenarios/$name").readText())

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

        // Changing mealJitter shifts announced meal timing without altering pre-meal sensor noise.
        assertThat(aBase.trace.map { it.cob }).isNotEqualTo(aMeal.trace.map { it.cob })
        assertThat(aBase.trace.take(4).map { it.sensorMgdl }).isEqualTo(aMeal.trace.take(4).map { it.sensorMgdl })

        // Changing sensorNoise alters sensor readings without altering meal timing (COB).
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
