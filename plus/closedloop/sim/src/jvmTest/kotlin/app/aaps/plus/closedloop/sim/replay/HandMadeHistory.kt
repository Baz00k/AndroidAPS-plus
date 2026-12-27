package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.plus.closedloop.sim.data.DatasetSource
import app.aaps.plus.closedloop.sim.data.DatedProfile
import app.aaps.plus.closedloop.sim.data.DecisionOrigin
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.ProfileSchedule
import app.aaps.plus.closedloop.sim.data.RecordedDecision
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import java.time.Instant

/** Records for cases small enough to check by hand: a flat 1 U/h, and one cycle at [NOW] after 8 h of known history. */
internal object HandMadeHistory {

    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
    val NOW: Long = Instant.parse("2024-06-15T12:00:00Z").toEpochMilli()
    val INSULIN = ICfg("rapid", peak = 75, dia = 5.0, concentration = 1.0)

    fun schedule(vararg basal: Block) = ProfileSchedule(
        "hand-made", basal.toList(), listOf(Block(DAY, 50.0)), listOf(Block(DAY, 10.0)), listOf(TargetBlock(DAY, 100.0, 100.0)), GlucoseUnit.MGDL, INSULIN
    )

    fun reading(time: Long, value: Double = 120.0) =
        GV(timestamp = time, value = value, raw = null, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.DEXCOM_G6)

    fun smb(time: Long, units: Double) = BS(timestamp = time, amount = units, type = BS.Type.SMB, iCfg = INSULIN)
    fun temp(time: Long, rate: Double, minutes: Int) = TB(timestamp = time, type = TB.Type.NORMAL, isAbsolute = true, rate = rate, duration = minutes * MINUTE)
    fun target(time: Long, value: Double, minutes: Int) =
        TT(timestamp = time, reason = TT.Reason.CUSTOM, highTarget = value, lowTarget = value, duration = minutes * MINUTE)

    fun decision(time: Long, rate: Double? = null, minutes: Int? = null, smb: Double? = null) =
        RecordedDecision(time, DecisionOrigin.APS_RESULT, rateUph = rate, durationMinutes = minutes, smbUnits = smb, sensitivityRatio = 1.0, cobGrams = 0.0)

    fun effectiveProfile(time: Long, basalUph: Double) = EPS(
        timestamp = time, basalBlocks = listOf(Block(DAY, basalUph)), isfBlocks = listOf(Block(DAY, 50.0)), icBlocks = listOf(Block(DAY, 10.0)),
        targetBlocks = listOf(TargetBlock(DAY, 100.0, 100.0)), glucoseUnit = GlucoseUnit.MGDL, originalProfileName = "P", originalCustomizedName = "P",
        originalTimeshift = 0L, originalPercentage = 100, originalDuration = 0L, originalEnd = 0L, iCfg = INSULIN
    )

    fun profileSwitch(time: Long, name: String, minutes: Int = 0, basalUph: Double = 1.0) = PS(
        timestamp = time, basalBlocks = listOf(Block(DAY, basalUph)), isfBlocks = listOf(Block(DAY, 50.0)), icBlocks = listOf(Block(DAY, 10.0)),
        targetBlocks = listOf(TargetBlock(DAY, 100.0, 100.0)), glucoseUnit = GlucoseUnit.MGDL, profileName = name, timeshift = 0L, percentage = 100,
        duration = minutes * MINUTE, iCfg = INSULIN
    )

    /** Its window holds the reading at [NOW] and no other. */
    fun oneCycle(
        boluses: List<BS> = emptyList(), tempBasals: List<TB> = emptyList(), extended: List<EB> = emptyList(), decisions: List<RecordedDecision> = emptyList(),
        profile: ProfileSchedule = schedule(Block(DAY, 1.0))
    ) = HistoricalDataset(
        DatasetSource.SYNTHETIC, "hand-made", "UTC", NOW, NOW + 5 * MINUTE,
        glucose = (-96..1).map { reading(NOW + it * 5 * MINUTE) }, boluses = boluses, tempBasals = tempBasals, extendedBoluses = extended,
        decisions = decisions, staticProfiles = listOf(DatedProfile(0L, profile))
    )

    fun HistoricalDataset.changed(
        glucose: List<GV> = this.glucose, boluses: List<BS> = this.boluses, carbs: List<CA> = this.carbs, tempBasals: List<TB> = this.tempBasals,
        extendedBoluses: List<EB> = this.extendedBoluses, effectiveProfiles: List<EPS> = this.effectiveProfiles, profileSwitches: List<PS> = this.profileSwitches,
        tempTargets: List<TT> = this.tempTargets, decisions: List<RecordedDecision> = this.decisions, staticProfiles: List<DatedProfile> = this.staticProfiles,
        derivedProfiles: List<DatedProfile> = this.derivedProfiles
    ) = HistoricalDataset(
        source, label, zoneId, windowStartMs, windowEndMs, glucose, boluses, carbs, tempBasals, extendedBoluses, effectiveProfiles, profileSwitches, tempTargets,
        therapyEvents, decisions, staticProfiles, derivedProfiles, readerGaps
    )

    class Scripted(private val answer: ControllerDecision) : ControllerUnderTest {

        val inputs = mutableListOf<CycleInput>()
        override val id = "scripted"
        override fun decide(input: CycleInput): ControllerDecision = answer.also { inputs += input }
    }
}
