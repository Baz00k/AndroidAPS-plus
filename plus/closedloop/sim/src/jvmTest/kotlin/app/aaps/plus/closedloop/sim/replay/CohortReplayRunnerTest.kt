package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.data.Block
import app.aaps.plus.closedloop.sim.data.DataGapKind
import app.aaps.plus.closedloop.sim.data.DatasetCorpus
import app.aaps.plus.closedloop.sim.data.DatasetSource
import app.aaps.plus.closedloop.sim.data.DatedProfile
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.DAY
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.HOUR
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.Scripted
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.reading
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.schedule
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.temp
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.ceil

class CohortReplayRunnerTest {

    private val start = NOW - 12 * HOUR

    /** [lowShare] of the readings are 60, the rest 120. Carbs are entered on the first day only. */
    private fun person(days: Int, lowShare: Double, withProfile: Boolean = true): HistoricalDataset {
        val low = ceil(288 * lowShare).toInt()
        return HistoricalDataset(
            DatasetSource.SYNTHETIC, "p", "UTC", start, start + days * DAY,
            glucose = (0 until days * 288).map { reading(start + it * 5 * MINUTE, if (it % 288 < low) 60.0 else 120.0) },
            carbs = listOf(CA(timestamp = start + 8 * HOUR, duration = 0L, amount = 40.0)),
            tempBasals = listOf(temp(start, 2.0, 12 * 60)),
            staticProfiles = if (withProfile) listOf(DatedProfile(0L, schedule(Block(DAY, 1.0)))) else emptyList()
        )
    }

    private class Corpus(private val people: Map<String, () -> HistoricalDataset>) : DatasetCorpus {

        val log = mutableListOf<String>()
        override val label = "invented"
        override val subjectIds = people.keys.toList()
        override fun load(subjectId: String): HistoricalDataset {
            log += "load $subjectId"
            return people.getValue(subjectId)()
        }
    }

    @Test
    fun `aggregates are medians and quartiles over subjects, whatever their length`() {
        val corpus = Corpus(mapOf("a" to { person(14, 0.0) }, "b" to { person(2, 0.25) }, "c" to { person(2, 0.5) }, "d" to { person(2, 0.75) }, "e" to { person(2, 1.0) }))
        val baseline = CohortReplayRunner().run(corpus).also { assertThat(it.replay).isNull() }.baseline

        assertThat(baseline.subjectsRead).isEqualTo(5)
        assertThat(baseline.attdSufficient).isEqualTo(1)
        assertThat(baseline.all.tirPct).isEqualTo(Distribution(5, median = 50.0, q1 = 25.0, q3 = 75.0, min = 0.0, max = 100.0))
        assertThat(baseline.all.tbr70Pct!!.median).isEqualTo(50.0)
        assertThat(baseline.sufficientOnly.tirPct).isEqualTo(Distribution(1, 100.0, 100.0, 100.0, 100.0, 100.0))
        assertThat(baseline.announcedCarbs.subjects).isEqualTo(5)
        assertThat(baseline.subjects.first().zeroCarbDays).isEqualTo(13.0)
        // 24 U in the first 12 h, 1 U/h from the profile after that.
        assertThat(baseline.subjects[1].insulinUnitsPerDay).isWithin(0.01).of((24 + 36) / 2.0)
        assertThat(baseline.gaps.single { it.kind == DataGapKind.CGM_INSUFFICIENT_FOR_ATTD }).isEqualTo(GapFrequency(DataGapKind.CGM_INSUFFICIENT_FOR_ATTD, 4, 4))
        assertThat(baseline.gaps.single { it.kind == DataGapKind.ZERO_CARB_WINDOW }).isEqualTo(GapFrequency(DataGapKind.ZERO_CARB_WINDOW, 5, 17))
    }

    @Test
    fun `quartiles interpolate between subjects`() {
        assertThat(Distribution.of(listOf(4.0, 1.0, 2.0, 3.0))).isEqualTo(Distribution(4, 2.5, 1.75, 3.25, 1.0, 4.0))
        assertThat(Distribution.of(emptyList())).isNull()
    }

    @Test
    fun `subjects are read one after another, and one that fails is listed`() {
        val corpus = Corpus(mapOf("a" to { person(1, 0.0) }, "broken" to { throw IllegalArgumentException("No glucose readings") }, "c" to { person(1, 0.0) }))
        val baseline = CohortReplayRunner().run(corpus) { id, _ -> corpus.log += "done $id" }.baseline
        assertThat(corpus.log).containsExactly("load a", "done a", "load broken", "load c", "done c").inOrder()
        assertThat(baseline.unreadable).containsExactly(SubjectFailure("broken", "No glucose readings"))
        assertThat(baseline.subjectsRead).isEqualTo(2)

        corpus.log.clear()
        assertThat(CohortReplayRunner().run(corpus, listOf("c")).baseline.subjects.map { it.subjectId }).containsExactly("c")
        assertThat(corpus.log).containsExactly("load c")
    }

    @Test
    fun `an export that fails ends the sweep instead of passing for an unreadable subject`() {
        assertThrows<IllegalStateException> { CohortReplayRunner().run(Corpus(mapOf("a" to { person(1, 0.0) }))) { _, _ -> error("disk full") } }
    }

    @Test
    fun `replay adds up cycles, faults and horizons, with a new controller for everyone`() {
        val controllers = mutableListOf<ControllerUnderTest>()
        // The first subject's leaves the basal alone, the second's is invalid, the third's throws, the fourth has no profile.
        val answers = listOf(ControllerDecision(), ControllerDecision(valid = false, limitingFactor = "STALE"), null, ControllerDecision())
        val controller = CohortController {
            val answer = answers[controllers.size]
            val instance = if (answer != null) Scripted(answer) else object : ControllerUnderTest {
                override val id = "scripted"
                override fun decide(input: CycleInput): ControllerDecision = error("boom")
            }
            instance.also { controllers += it }
        }
        val corpus = Corpus(mapOf("quiet" to { person(1, 0.0) }, "invalid" to { person(1, 0.0) }, "throws" to { person(1, 0.0) }, "noProfile" to { person(1, 0.0, withProfile = false) }))
        val replay = CohortReplayRunner(controller = controller).run(corpus).replay!!

        assertThat(controllers.distinct()).hasSize(4)
        // 5 h of insulin action are skipped at the start of each day.
        val cycles = 288 - 60
        assertThat(replay.cycles).isEqualTo(2L * cycles)
        assertThat(replay.subjectsReplayed).isEqualTo(2)
        assertThat(replay.subjectsWithControllerErrors).isEqualTo(1)
        assertThat(replay.subjectsWithoutCycles).isEqualTo(1)
        assertThat(replay.subjectsWithRejectedOutputs).isEqualTo(1)
        assertThat(replay.rejectedOutputs).isEqualTo(cycles.toLong())
        assertThat(replay.divergentFields).containsExactly("STALE", cycles.toLong())
        assertThat(replay.subjectsNeverDiverged).isEqualTo(1)
        assertThat(replay.agreementPct).isEqualTo(Distribution(2, 50.0, 25.0, 75.0, 0.0, 100.0))
        assertThat(replay.firstDivergentCycle).isEqualTo(Distribution(1, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertThat(replay.skippedCycles).containsEntry("no profile", 288L)
        assertThat(replay.subjects.single { it.subjectId == "throws" }.error).isEqualTo("boom")

        val markdown = CohortMarkdown.replay(replay)
        assertThat(markdown).contains("NON-COUNTERFACTUAL")
        assertThat(markdown).contains("| STALE | $cycles |")
        assertThat(replay.toJson()).contains("NON-COUNTERFACTUAL")
    }

    @Test
    fun `text with line breaks stays in its table row`() {
        val corpus = Corpus(mapOf("a" to { person(1, 0.0) }, "b\r\nc\nd|e" to { throw IllegalArgumentException("broken") }))
        assertThat(CohortMarkdown.baseline(CohortReplayRunner().run(corpus).baseline)).contains("| b c d\\|e | broken |\n")
    }
}
