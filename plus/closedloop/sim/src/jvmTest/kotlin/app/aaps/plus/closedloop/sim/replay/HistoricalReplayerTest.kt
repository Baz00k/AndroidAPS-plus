package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.plus.closedloop.sim.data.DataGapKind
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.NightscoutExport
import app.aaps.plus.closedloop.sim.data.NightscoutExportReader
import app.aaps.plus.closedloop.sim.data.NightscoutReadOptions
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.HOUR
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.Scripted
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.changed
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.decision
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.effectiveProfile
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.oneCycle
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.smb
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.temp
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class HistoricalReplayerTest {

    private fun read(export: NightscoutExport): HistoricalDataset = NightscoutExportReader.read(export, NightscoutReadOptions(zoneId = "UTC", label = "simulated"))

    private fun replayer(history: SimulatedHistory) = HistoricalReplayer(ReplayConfig(controller = history.scenario.controller, limits = history.scenario.profile))

    private class Spy(private val delegate: ControllerUnderTest, private val change: (CycleInput, ControllerDecision) -> ControllerDecision = { _, d -> d }) : ControllerUnderTest {

        val inputs = mutableListOf<CycleInput>()
        override val id = "spy"
        override fun decide(input: CycleInput): ControllerDecision {
            inputs += input
            return change(input, delegate.decide(input))
        }
    }

    @Test
    fun `the export gives back the inputs the controller was given`() {
        val history = classicHistory
        val spy = Spy(Oref1ControllerAdapter())
        replayer(history).replay(read(history.export()), spy)

        val truth = history.seen.associateBy { it.input.evaluationTimeMs }
        assertThat(spy.inputs.size).isGreaterThan(500)
        for (input in spy.inputs) {
            val expected = truth.getValue(input.evaluationTimeMs).input
            assertThat(input.glucoseStatus.glucose).isWithin(0.01).of(expected.glucoseStatus.glucose)
            assertThat(input.glucoseStatus.delta).isWithin(0.02).of(expected.glucoseStatus.delta)
            assertThat(input.glucoseStatus.longAvgDelta).isWithin(0.02).of(expected.glucoseStatus.longAvgDelta)
            assertThat(input.flatBGsDetected).isEqualTo(expected.flatBGsDetected)
            assertThat(input.iobArray).hasLength(48)
            for (tick in listOf(0, 12, 47)) {
                assertThat(input.iobArray[tick].iob).isWithin(0.005).of(expected.iobArray[tick].iob)
                assertThat(input.iobArray[tick].iobWithZeroTemp!!.iob).isWithin(0.005).of(expected.iobArray[tick].iobWithZeroTemp!!.iob)
            }
            assertThat(input.currentTemp).isEqualTo(expected.currentTemp)
            assertThat(input.scheduledBasalUph).isEqualTo(expected.scheduledBasalUph)
            assertThat(input.mealData.mealCOB).isEqualTo(expected.mealData.mealCOB)
        }
    }

    @Test
    fun `classic oref1 agrees with its own recorded decisions`() {
        val history = classicHistory
        val artifact = replayer(history).replay(read(history.export()), Oref1ControllerAdapter())

        assertThat(artifact.comparedWithDecisions).isEqualTo(artifact.divergenceHorizon.totalCycles)
        assertThat(artifact.agreementPct).isEqualTo(100.0)
        assertThat(artifact.divergenceHorizon.hasDiverged).isFalse()
        assertThat(artifact.cycles.count { it.replayed.smbUnits > 0.0 }).isGreaterThan(5)
        assertThat(artifact.banner).startsWith("NON-COUNTERFACTUAL")
    }

    @Test
    fun `dynamic ISF agrees with its own recorded decisions, from the sensitivity they report`() {
        val history = dynamicIsfHistory
        val artifact = replayer(history).replay(read(history.export()), Oref1ControllerAdapter())

        assertThat(artifact.controller.dynIsfMode).isTrue()
        assertThat(artifact.assumptions.none { "TDD" in it }).isTrue()
        // The reported sensitivity has one decimal, which moves a few commands by a rounding step.
        assertThat(artifact.agreementPct).isAtLeast(97.0)
        assertThat(artifact.agreementPct).isGreaterThan(HistoricalReplayer(ReplayConfig(history.scenario.controller.copy(dynIsfMode = false), history.scenario.profile))
            .replay(read(history.export()), Oref1ControllerAdapter()).agreementPct)
    }

    @Test
    fun `without a recorded sensitivity the daily dose is rebuilt from past insulin only`() {
        val dataset = read(dynamicIsfHistory.export(withDecisions = false))
        val spy = Spy(Oref1ControllerAdapter())
        replayer(dynamicIsfHistory).replay(dataset, spy)

        fun tddAfter(hours: Int) = spy.inputs.first { it.evaluationTimeMs == dynamicIsfHistory.startMs + hours * 3_600_000L }.controllerConfig.tdd
        // Before a whole day of insulin is known, the configured value stands in.
        assertThat(tddAfter(20)).isEqualTo(40.0)
        val insulin = InsulinDelivery(dataset)
        fun units(fromHour: Int, toHour: Int) = insulin.totals(dynamicIsfHistory.startMs + fromHour * 3_600_000L, dynamicIsfHistory.startMs + toHour * 3_600_000L).totalUnits
        val expected = 0.33 * 3 * (1.4 * units(44, 48) + 0.6 * units(40, 44)) + 0.34 * (units(0, 24) + units(24, 48)) / 2 + 0.33 * units(24, 48)
        assertThat(tddAfter(48)).isWithin(1e-6).of(expected)
    }

    @Test
    fun `the horizon is the first cycle whose command differs, and everything after it is diagnostic`() {
        val history = classicHistory
        val dataset = read(history.export())
        val agreeing = Spy(Oref1ControllerAdapter())
        val baseline = replayer(history).replay(dataset, agreeing)
        val target = baseline.cycles.first { it.index >= 100 && it.recorded.rateUph != null && it.recorded.durationMinutes!! > 0 && it.divergentFields.isEmpty() }
        val recorded = dataset.window(endMs = target.timeMs + 3_600_000L)

        val changed = replayer(history).replay(recorded, Spy(Oref1ControllerAdapter()) { input, d ->
            if (input.evaluationTimeMs == target.timeMs) d.copy(rateUph = d.rateUph!! + 1.0, durationMinutes = d.durationMinutes!! + 30, bolusUnits = (d.bolusUnits ?: 0.0) + 0.2) else d
        })

        val before = baseline.cycles.firstOrNull { it.divergentFields.isNotEmpty() }?.index ?: Int.MAX_VALUE
        assertThat(before).isGreaterThan(target.index)
        assertThat(changed.divergenceHorizon.firstDivergentCycleIndex).isEqualTo(target.index)
        assertThat(changed.divergenceHorizon.firstDivergentTimeMs).isEqualTo(target.timeMs)
        assertThat(changed.divergenceHorizon.field).isEqualTo("rate,duration,smb")
        assertThat(changed.firstDifference!!.rateUph).isWithin(0.051).of(1.0)
        assertThat(changed.firstDifference.durationMinutes).isEqualTo(30)
        assertThat(changed.firstDifference.smbUnits).isWithin(1e-6).of(0.2)
        assertThat(changed.banner).contains("DIAGNOSTIC ONLY")
        assertThat(changed.cycles.filter { it.diagnosticOnly }.map { it.index }).isEqualTo((target.index + 1..changed.cycles.last().index).toList())
    }

    private enum class Future {
        NOTHING_MORE, OTHER_VALUES, SUCCESSOR, CANCELLED_NOW, CANCELLED_LATER, EXTENDED, EMULATED_BASAL, EMULATED_BASAL_CUT, EMULATED_BASAL_EXTENDED, LATE_ORDER, OTHER_PROFILE
    }

    @ParameterizedTest
    @CsvSource("false,600", "true,600", "false,10", "true,10")
    fun `no cycle depends on anything recorded after it`(withDecisions: Boolean, runningForSeconds: Int) {
        val history = classicHistory
        val whole = read(history.export(withDecisions))
        val cut = whole.windowStartMs + 30 * 3_600_000L
        val started = cut - runningForSeconds * 1000L
        val running = temp(started, 1.7, 64)
        val emulated = EB(timestamp = cut - 8 * MINUTE, duration = 32 * MINUTE, amount = 0.5, isEmulatingTempBasal = true)
        val known = whole.window(startMs = cut - 2 * HOUR, endMs = cut + 2 * HOUR).let { d ->
            d.changed(tempBasals = d.tempBasals.filter { it.timestamp < started } + running, decisions = d.decisions.filter { it.timestampMs <= cut })
        }
        val knownEmulated = known.changed(tempBasals = known.tempBasals - running, extendedBoluses = listOf(emulated))

        fun changed(future: Future): Pair<HistoricalDataset, HistoricalDataset> {
            fun instead(tb: TB) = known.changed(tempBasals = known.tempBasals - running + tb)
            return when (future) {
                Future.NOTHING_MORE -> known to known.changed(
                    glucose = known.glucose.filter { it.timestamp <= cut }, boluses = known.boluses.filter { it.timestamp < cut }, carbs = known.carbs.filter { it.timestamp < cut }
                )
                Future.OTHER_VALUES -> known to known.changed(
                    glucose = known.glucose.map { if (it.timestamp > cut) it.copy(value = it.value + 80.0) else it },
                    boluses = known.boluses.filter { it.timestamp < cut } + smb(cut, 2.0) + smb(cut + MINUTE, 3.0),
                    carbs = known.carbs + CA(timestamp = cut, duration = 0L, amount = 70.0)
                )
                Future.SUCCESSOR -> known to known.changed(tempBasals = known.tempBasals + temp(cut, 4.0, 30))
                Future.CANCELLED_NOW -> known to instead(running.copy(duration = cut - started))
                Future.CANCELLED_LATER -> known to instead(running.copy(duration = cut - started + 2 * MINUTE))
                Future.EXTENDED -> known to instead(running.copy(duration = 200 * MINUTE))
                Future.EMULATED_BASAL -> known to known.changed(extendedBoluses = listOf(emulated.copy(timestamp = cut)))
                Future.EMULATED_BASAL_CUT -> knownEmulated to knownEmulated.changed(extendedBoluses = listOf(emulated.copy(duration = 16 * MINUTE, amount = 0.25)))
                Future.EMULATED_BASAL_EXTENDED -> knownEmulated to knownEmulated.changed(extendedBoluses = listOf(emulated.copy(duration = 128 * MINUTE, amount = 2.0)))
                Future.LATE_ORDER -> known.changed(decisions = known.decisions.filter { it.timestampMs < cut } + decision(cut)).let { d ->
                    d to d.changed(decisions = d.decisions + decision(cut + 5_000L, 1.7, 120))
                }
                Future.OTHER_PROFILE -> known to known.changed(effectiveProfiles = known.effectiveProfiles + effectiveProfile(cut + HOUR, 5.0))
            }
        }

        fun seen(dataset: HistoricalDataset): List<List<Any?>> {
            val spy = Spy(Oref1ControllerAdapter())
            val cycles = replayer(history).replay(dataset, spy).cycles
            return spy.inputs.zip(cycles).filter { (input, _) -> input.evaluationTimeMs <= cut }.map { (input, cycle) ->
                with(input) {
                    listOf(
                        evaluationTimeMs, glucoseStatus, flatBGsDetected, currentTemp, iobArray.toList(), mealData, autosensRatio, microBolusAllowed, scheduledBasalUph,
                        profileConfig, controllerConfig, (-300..240 step 30).map { effectiveProfile.getBasal(cut + it * MINUTE) }, cycle.replayed, cycle.reason
                    )
                }
            }
        }

        for (future in Future.entries) {
            val (before, after) = changed(future)
            val expected = seen(before)
            assertThat(expected).hasSize(25)
            assertWithMessage(future.name).that(seen(after)).isEqualTo(expected)
        }
    }

    @Test
    fun `later records do reach later cycles`() {
        val history = classicHistory
        val dataset = read(history.export(withDecisions = false))
        val cut = dataset.windowStartMs + 30 * 3_600_000L
        val altered = dataset.changed(boluses = dataset.boluses + smb(cut, 2.0))
        fun commands(of: HistoricalDataset) = replayer(history).replay(of, Oref1ControllerAdapter()).cycles.associate { it.timeMs to (it.replayed to it.iobUnits) }
        val a = commands(dataset)
        val b = commands(altered)
        assertThat(b.filterKeys { it <= cut }).isEqualTo(a.filterKeys { it <= cut })
        assertThat(b.getValue(cut + 5 * MINUTE)).isNotEqualTo(a.getValue(cut + 5 * MINUTE))
    }

    @Test
    fun `a temporary basal without a recorded order counts as a 30 min one, and as ending soon once past that`() {
        fun remaining(ageMinutes: Int, reachedMinutes: Int): Int {
            val spy = Scripted(ControllerDecision())
            val artifact = HistoricalReplayer().replay(oneCycle(tempBasals = listOf(temp(NOW - ageMinutes * MINUTE, 2.0, reachedMinutes))), spy)
            assertThat(artifact.assumptions.any { "planned for 30 min" in it }).isTrue()
            return spy.inputs.single().currentTemp.duration
        }
        assertThat(remaining(ageMinutes = 10, reachedMinutes = 12)).isEqualTo(20)
        assertThat(remaining(ageMinutes = 10, reachedMinutes = 120)).isEqualTo(20)
        assertThat(remaining(ageMinutes = 50, reachedMinutes = 51)).isEqualTo(1)
    }

    @Test
    fun `without recorded decisions the treatments are the reference`() {
        val history = classicHistory
        val artifact = replayer(history).replay(read(history.export(withDecisions = false)), Oref1ControllerAdapter())

        assertThat(artifact.comparedWithDecisions).isEqualTo(0)
        assertThat(artifact.comparedWithTreatments).isEqualTo(artifact.divergenceHorizon.totalCycles)
        assertThat(artifact.audit.gaps(DataGapKind.MISSING_RECORDED_DECISIONS)).isNotEmpty()
        assertThat(artifact.assumptions.any { "COB decays" in it }).isTrue()
        val smbCycle = artifact.cycles.first { it.recorded.smbUnits > 0.0 }
        assertThat(smbCycle.recorded.smbUnits).isEqualTo(history.seen.first { it.input.evaluationTimeMs == smbCycle.timeMs }.decision.bolusUnits)
    }

    @Test
    fun `cycles whose insulin on board is unknown are skipped`() {
        val history = classicHistory
        val artifact = replayer(history).replay(read(history.export()), Oref1ControllerAdapter())

        assertThat(artifact.cycles.first().timeMs).isEqualTo(history.startMs + 5 * 3_600_000L)
        assertThat(artifact.skippedCycles.values.sum()).isEqualTo(60)
    }

    @Test
    fun `without any profile nothing is replayed and nothing agrees`() {
        val history = classicHistory
        val export = history.export()
        val noProfile = export.copy(treatments = listOf(export.treatments.single().replace("\"eventType\":\"Note\"", "\"eventType\":\"Announcement\"")))
        val artifact = replayer(history).replay(read(noProfile), Oref1ControllerAdapter())

        assertThat(artifact.cycles).isEmpty()
        assertThat(artifact.agreementPct).isNull()
        assertThat(artifact.skippedCycles).containsKey("no profile")
        assertThat(artifact.banner).startsWith("NOTHING REPLAYED")
        assertThat(artifact.audit.gaps(DataGapKind.MISSING_EFFECTIVE_PROFILE).single().startMs).isEqualTo(artifact.audit.windowStartMs)
    }

    @ParameterizedTest
    @ValueSource(doubles = [Double.NaN, Double.POSITIVE_INFINITY, -1.0])
    fun `an unusable controller output counts as a divergence`(rate: Double) {
        val history = classicHistory
        val broken = Spy(Oref1ControllerAdapter()) { _, _ -> ControllerDecision(rateUph = rate, durationMinutes = 30) }
        val artifact = replayer(history).replay(read(history.export()), broken)

        assertThat(artifact.rejectedOutputs).isEqualTo(artifact.divergenceHorizon.totalCycles)
        assertThat(artifact.agreementPct).isEqualTo(0.0)
        assertThat(artifact.toJson()).contains("divergentFields")
    }

    /** Read-only, and slow to simulate. */
    private companion object {

        val classicHistory by lazy { simulate(dynIsf = false, days = 2) }
        val dynamicIsfHistory by lazy { simulate(dynIsf = true, days = 3) }

        fun simulate(dynIsf: Boolean, days: Int) =
            SimulatedHistory(SimulatedHistory.days(days, announcedDays = 1, controller = ControllerConfig(dynIsfMode = dynIsf, enableSmbAlways = true, tdd = 40.0)), Oref1ControllerAdapter())
    }
}
