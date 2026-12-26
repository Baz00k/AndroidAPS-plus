package app.aaps.plus.closedloop.sim.replay

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

class RecordedApsFixturesReplayTest {

    @Test
    fun all85RecordedFixturesMatchInTreeKotlinOref1Algorithms() {
        val fixtures = RecordedFixtureReplay.loadAllFixtures()
        assertThat(fixtures).hasSize(85)

        val counts = fixtures.groupingBy { it.algorithm }.eachCount()
        assertThat(counts["OpenAPSSMBPlugin"]).isEqualTo(16)
        assertThat(counts["OpenAPSSMBDynamicISFPlugin"]).isEqualTo(44)
        assertThat(counts["OpenAPSAMAPlugin"]).isEqualTo(3)
        assertThat(counts["OpenAPSSMBAutoISFPlugin"]).isEqualTo(22)

        val failures = mutableListOf<String>()
        for (fixture in fixtures) {
            val outcome = RecordedFixtureReplay.replay(fixture)
            val diff = RecordedFixtureReplay.firstFieldDifference(outcome)
            if (diff != null) {
                failures += "${fixture.filename} (${fixture.algorithm}): field=${diff.first} expected=${diff.second} actual=${diff.third}"
            }
        }
        assertWithMessage("Fixture replay mismatches:\n${failures.joinToString("\n")}")
            .that(failures)
            .isEmpty()
    }

    @Test
    fun contiguous44CycleDynIsfRunReportsNoDivergenceAndDetectsPerturbation() {
        val dynIsfFixtures = RecordedFixtureReplay.loadAllFixtures()
            .filter { it.algorithm == "OpenAPSSMBDynamicISFPlugin" }
        assertThat(dynIsfFixtures).hasSize(44)

        val outcomes = dynIsfFixtures.map { RecordedFixtureReplay.replay(it) }
        val cleanHorizon = RecordedFixtureReplay.computeDivergenceHorizon(outcomes)
        assertThat(cleanHorizon.hasDiverged).isFalse()
        assertThat(cleanHorizon.totalCycles).isEqualTo(44)
        assertThat(cleanHorizon.matchingCycles).isEqualTo(44)

        val perturbed = outcomes.mapIndexed { idx, outcome ->
            if (idx == 10) {
                outcome.copy(actual = outcome.actual.copy(rate = (outcome.actual.rate ?: 0.0) + 0.5))
            } else {
                outcome
            }
        }
        val perturbedHorizon = RecordedFixtureReplay.computeDivergenceHorizon(perturbed)
        assertThat(perturbedHorizon.hasDiverged).isTrue()
        assertThat(perturbedHorizon.firstDivergentCycleIndex).isEqualTo(10)
        assertThat(perturbedHorizon.matchingCycles).isEqualTo(10)
        assertThat(perturbedHorizon.field).isEqualTo("rate")
    }
}
