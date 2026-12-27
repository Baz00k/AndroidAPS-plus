package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.EB
import app.aaps.core.data.model.data.Block
import app.aaps.plus.closedloop.sim.data.DataGapKind
import app.aaps.plus.closedloop.sim.data.DatedProfile
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.NightscoutExport
import app.aaps.plus.closedloop.sim.data.NightscoutExportReader
import app.aaps.plus.closedloop.sim.data.NightscoutReadOptions
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.DAY
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.HOUR
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.Scripted
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.changed
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.decision
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.effectiveProfile
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.oneCycle
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.profileSwitch
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.schedule
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.smb
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.target
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.temp
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class ReplayCycleTest {

    private val noChange = ControllerDecision()

    private fun cycle(dataset: HistoricalDataset, answer: ControllerDecision): ReplayCycle = HistoricalReplayer().replay(dataset, Scripted(answer)).cycles.single()

    private fun command(rate: Double, minutes: Int) = ControllerDecision(rateUph = rate, durationMinutes = minutes)

    @Test
    fun `an answer the controller calls invalid is a rejected divergence, not a no-change`() {
        val dataset = oneCycle(decisions = listOf(decision(NOW)))
        assertThat(cycle(dataset, noChange).divergentFields).isEmpty()

        val stale = HistoricalReplayer().replay(dataset, Scripted(ControllerDecision(valid = false, limitingFactor = "STALE_PROVIDER_CUTOFF")))
        assertThat(stale.cycles.single().divergentFields).containsExactly("STALE_PROVIDER_CUTOFF")
        assertThat(stale.rejectedOutputs).isEqualTo(1)
        assertThat(stale.agreementPct).isEqualTo(0.0)
        assertThat(cycle(dataset, ControllerDecision(valid = false)).divergentFields).containsExactly("invalidOutput")
    }

    @Test
    fun `extending a temporary basal that is about to end differs from leaving it alone`() {
        val started = NOW - 28 * MINUTE
        val dataset = oneCycle(tempBasals = listOf(temp(started, 2.0, 30)), decisions = listOf(decision(started, 2.0, 30), decision(NOW)))

        val extended = cycle(dataset, command(2.0, 30))
        assertThat(extended.divergentFields).containsExactly("duration")
        assertThat(extended.difference.durationMinutes).isEqualTo(28)
        assertThat(extended.recorded.remainingMinutes).isEqualTo(2)
        assertThat(cycle(dataset, noChange).divergentFields).isEmpty()
        assertThat(cycle(dataset, command(2.0, 5)).divergentFields).isEmpty()
    }

    @Test
    fun `ways of running the scheduled basal agree whatever their duration`() {
        val started = NOW - 10 * MINUTE
        val cancelled = oneCycle(tempBasals = listOf(temp(started, 2.0, 30)), decisions = listOf(decision(started, 2.0, 30), decision(NOW, 0.0, 0)))
        assertThat(cycle(cancelled, command(1.0, 30)).divergentFields).isEmpty()
        assertThat(cycle(cancelled, noChange).divergentFields).containsExactly("rate", "duration")

        val nothingRan = oneCycle(decisions = listOf(decision(NOW)))
        assertThat(cycle(nothingRan, command(1.0, 120)).divergentFields).isEmpty()
        assertThat(cycle(nothingRan, command(1.0, 0)).divergentFields).isEmpty()
    }

    @Test
    fun `a schedule step or an expiry before the next reading is no recorded command`() {
        val step = oneCycle(profile = schedule(Block(12 * HOUR + 3 * MINUTE, 1.0), Block(12 * HOUR - 3 * MINUTE, 2.0)))
        assertThat(cycle(step, noChange).divergentFields).isEmpty()

        val expiring = oneCycle(tempBasals = listOf(temp(NOW - 28 * MINUTE, 2.0, 30)))
        assertThat(cycle(expiring, noChange).divergentFields).isEmpty()
        assertThat(cycle(expiring, command(1.0, 0)).divergentFields).containsExactly("rate")
    }

    @Test
    fun `a cancellation or a start before the next reading is the recorded command`() {
        val cancelled = oneCycle(tempBasals = listOf(temp(NOW - 10 * MINUTE, 2.0, 12)))
        assertThat(cycle(cancelled, noChange).divergentFields).containsExactly("rate")
        assertThat(cycle(cancelled, command(1.0, 0)).divergentFields).isEmpty()

        val started = oneCycle(tempBasals = listOf(temp(NOW - 10 * MINUTE, 2.0, 11), temp(NOW + MINUTE, 3.5, 2)))
        assertThat(cycle(started, command(3.5, 30)).divergentFields).isEmpty()
        assertThat(cycle(started, noChange).difference.rateUph).isWithin(1e-9).of(-1.5)

        val emulated = oneCycle(extended = listOf(EB(timestamp = NOW + MINUTE, duration = 3 * MINUTE, amount = 0.1, isEmulatingTempBasal = true)))
        assertThat(cycle(emulated, command(3.0, 30)).divergentFields).isEmpty()
    }

    @Test
    fun `an enactment known only by its upload time does not see its own dose`() {
        fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()
        val dosed = NOW + 60_000L
        val dataset = NightscoutExportReader.read(
            NightscoutExport(
                entries = listOf((-96..0).joinToString(",", "[", "]") { """{"type":"sgv","sgv":120,"date":${NOW + it * 5 * MINUTE}}""" }),
                treatments = listOf(
                    """[{"eventType":"Temp Basal","date":$dosed,"durationInMilliseconds":1800000,"absolute":2.0,"type":"NORMAL"},
                    {"eventType":"Correction Bolus","date":$dosed,"insulin":0.3,"type":"SMB"}]"""
                ),
                deviceStatus = listOf("""[{"created_at":"${iso(dosed + 10_000L)}","openaps":{"enacted":{"rate":2.0,"duration":30,"units":0.3}}}]"""),
                profiles = listOf(
                    """[{"defaultProfile":"P","startDate":"2024-01-01T00:00:00Z","units":"mg/dl","store":{"P":{"dia":5,"basal":[{"timeAsSeconds":0,"value":1}],
                    "sens":[{"timeAsSeconds":0,"value":50}],"carbratio":[{"timeAsSeconds":0,"value":10}],"target_low":[{"timeAsSeconds":0,"value":100}],
                    "target_high":[{"timeAsSeconds":0,"value":100}]}}}]"""
                )
            ),
            NightscoutReadOptions(zoneId = "UTC", startMs = NOW)
        )
        val controller = Scripted(ControllerDecision(rateUph = 2.0, durationMinutes = 30, bolusUnits = 0.3))
        val artifact = HistoricalReplayer().replay(dataset, controller)

        with(controller.inputs.single()) {
            assertThat(evaluationTimeMs).isEqualTo(NOW)
            assertThat(currentTemp.duration).isEqualTo(0)
            assertThat(iobArray[0].iob).isEqualTo(0.0)
            assertThat(mealData.lastBolusTime).isEqualTo(0L)
        }
        assertThat(artifact.comparedWithDecisions).isEqualTo(1)
        assertThat(artifact.agreementPct).isEqualTo(100.0)
        assertThat(artifact.audit.gaps(DataGapKind.DECISION_TIME_IS_UPLOAD).single().count).isEqualTo(1)
    }

    @Test
    fun `a profile switch inside a minute counts from its second`() {
        val switched = NOW + 30_000L
        val dataset = oneCycle().changed(effectiveProfiles = listOf(effectiveProfile(NOW - DAY, 1.0), effectiveProfile(switched, 3.0)))
        val delivery = InsulinDelivery(dataset)
        assertThat(delivery.basalRateAt(NOW + 40_000L)).isEqualTo(3.0)
        assertThat(delivery.basalRateAt(NOW + 10_000L)).isEqualTo(1.0)
        assertThat(delivery.basalRateAt(NOW + 50_000L)).isEqualTo(3.0)

        val expiry = InsulinDelivery(
            oneCycle().changed(profileSwitches = listOf(profileSwitch(NOW - DAY, "long", basalUph = 1.0), profileSwitch(switched - HOUR, "timed", minutes = 60, basalUph = 3.0)))
        )
        assertThat(expiry.basalRateAt(NOW + 10_000L)).isEqualTo(3.0)
        assertThat(expiry.basalRateAt(NOW + 40_000L)).isEqualTo(1.0)
    }

    @Test
    fun `the digest covers every input of the replay`() {
        val base = oneCycle(boluses = listOf(smb(NOW - HOUR, 0.5)), decisions = listOf(decision(NOW)))
        fun digest(dataset: HistoricalDataset) = HistoricalReplayer().replay(dataset, Scripted(noChange)).inputDigest
        val faster = HandMadeHistory.INSULIN.copy(insulinPeakTime = 55 * MINUTE)
        val variants = listOf(
            base.changed(boluses = base.boluses.map { it.copy(iCfg = faster) }),
            base.changed(tempTargets = listOf(target(NOW - HOUR, 140.0, 120))),
            base.changed(profileSwitches = listOf(profileSwitch(NOW - DAY, "P"))),
            base.changed(profileSwitches = listOf(profileSwitch(NOW - DAY, "P").copy(percentage = 120))),
            base.changed(effectiveProfiles = listOf(effectiveProfile(NOW - DAY, 1.0))),
            base.changed(effectiveProfiles = listOf(effectiveProfile(NOW - DAY, 1.0).copy(iCfg = faster))),
            base.changed(staticProfiles = listOf(DatedProfile(0L, schedule(Block(DAY, 1.1))))),
            base.changed(decisions = base.decisions.map { it.copy(sensitivityRatio = 1.2) }),
            base.changed(decisions = base.decisions.map { it.copy(cobGrams = 12.0) }),
            base.changed(decisions = base.decisions.map { it.copy(timeIsUpload = true) })
        )
        assertThat(digest(base.changed())).isEqualTo(digest(base))
        assertThat((variants + base).map(::digest).toSet()).hasSize(variants.size + 1)
    }
}
