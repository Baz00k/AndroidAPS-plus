package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.data.Block
import app.aaps.core.interfaces.aps.MealData
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.DAY
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.changed
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.decision
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.oneCycle
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.profileSwitch
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.reading
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.schedule
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.target
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.temp
import app.aaps.plus.closedloop.sim.replay.HistoricalReplayer
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

class NormalizedHistoryCodecTest {

    @TempDir
    lateinit var directory: File

    private val header = """{"schema":"aapsplus-history-v1","source":"OTHER","label":"p1","zoneId":"Europe/Prague","windowStartMs":$NOW,"windowEndMs":${NOW + DAY}}"""

    private fun written(dataset: HistoricalDataset) = StringBuilder().also { NormalizedHistoryCodec.write(dataset, it) }.toString()
    private fun read(vararg lines: String) = NormalizedHistoryCodec.read(lines.asSequence())

    @Test
    fun `a database history comes back whole, with the controller's own inputs`() {
        val file = File(directory, "androidaps.db")
        AapsDatabaseFixture(file).write()
        val original = AapsDatabaseReader.read(file, "UTC")
        val restored = NormalizedHistoryCodec.read(written(original).lineSequence())

        fun content(d: HistoricalDataset) = listOf(
            d.source, d.label, d.zoneId, d.windowStartMs, d.windowEndMs,
            d.glucose.map { listOf(it.timestamp, it.utcOffset, it.value, it.raw, it.noise, it.trendArrow, it.sourceSensor, it.isValid) },
            d.boluses.map { listOf(it.timestamp, it.utcOffset, it.amount, it.type, it.iCfg, it.isBasalInsulin, it.notes, it.isValid) },
            d.carbs.map { listOf(it.timestamp, it.amount, it.duration, it.notes, it.isValid) },
            d.tempBasals.map { listOf(it.timestamp, it.rate, it.isAbsolute, it.duration, it.type, it.isValid) },
            d.extendedBoluses.map { listOf(it.timestamp, it.amount, it.duration, it.isEmulatingTempBasal, it.isValid) },
            d.tempTargets.map { listOf(it.timestamp, it.lowTarget, it.highTarget, it.duration, it.reason, it.isValid) },
            d.therapyEvents.map { listOf(it.timestamp, it.type, it.duration, it.note, it.glucose, it.glucoseUnit, it.isValid) },
            d.effectiveProfiles.map { listOf(it.timestamp, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg, it.originalCustomizedName, it.originalPercentage) },
            d.profileSwitches.map { listOf(it.timestamp, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg, it.percentage, it.timeshift, it.duration) },
            d.decisions, d.readerGaps
        )
        assertThat(content(restored)).isEqualTo(content(original))
        assertThat(restored.decisions.first().oapsProfile).isNotNull()
        assertThat(DatasetAuditor.audit(restored)).isEqualTo(DatasetAuditor.audit(original))
        fun replay(d: HistoricalDataset) = HistoricalReplayer().replay(d, Oref1ControllerAdapter()).toJson()
        assertThat(replay(restored)).isEqualTo(replay(original))
    }

    @Test
    fun `profiles, percent rates, emulated basals and gaps come back too`() {
        val original = oneCycle(extended = listOf(EB(timestamp = NOW - MINUTE, duration = MINUTE, amount = 0.1, isEmulatingTempBasal = true))).changed(
            profileSwitches = listOf(profileSwitch(NOW - DAY, "P", minutes = 90).copy(percentage = 130, timeshift = 7_200_000L)),
            derivedProfiles = listOf(DatedProfile(NOW - DAY, schedule(Block(DAY, 0.7)).copy(percentage = 90, timeshiftHours = -3), NOW))
        )
        val text = written(original)
        val restored = NormalizedHistoryCodec.read(text.lineSequence())
        assertThat(restored.derivedProfiles).isEqualTo(original.derivedProfiles)
        assertThat(restored.staticProfiles).isEqualTo(original.staticProfiles)
        assertThat(written(restored)).isEqualTo(text)
    }

    @Test
    fun `identifiers of the person's systems are not written`() {
        val dataset = NightscoutExportReader.read(
            NightscoutExport(
                entries = listOf("""[{"_id":"secret-1","type":"sgv","sgv":120,"date":$NOW}]"""),
                treatments = listOf("""[{"identifier":"secret-2","eventType":"Meal Bolus","date":$NOW,"insulin":2,"pumpId":987654321,"pumpSerial":"secret-3"}]""")
            ),
            NightscoutReadOptions("UTC")
        )
        val text = written(dataset)
        assertThat(text).contains("\"units\":2.0")
        assertThat(text).doesNotContain("secret")
        assertThat(text).doesNotContain("987654321")
    }

    /** What docs/closed-loop/replay.md tells the author of a converter. */
    @Test
    fun `a converter needs only the required fields, in any order`() {
        val insulin = """{"diaMs":21600000,"peakMs":4500000}"""
        val dataset = read(
            header,
            """{"type":"tempBasal","t":${NOW + 2 * MINUTE},"durationMs":1800000,"percent":50}""",
            """{"type":"bolus","t":${NOW + MINUTE},"units":0.4,"kind":"SMB","insulin":$insulin}""",
            "",
            """{"type":"glucose","t":${NOW + 5 * MINUTE},"mgdl":130}""",
            """{"type":"glucose","t":$NOW,"mgdl":120}""",
            """{"type":"profile","t":0,"schedule":{"units":"mmol","basal":[{"durationMs":86400000,"value":0.8}],"isf":[{"durationMs":86400000,"value":2.5}],
                "ic":[{"durationMs":86400000,"value":10}],"target":[{"durationMs":86400000,"low":5,"high":6}],"insulin":$insulin}}""".replace("\n", "")
        )
        assertThat(dataset.glucose.map { it.value }).containsExactly(120.0, 130.0).inOrder()
        assertThat(dataset.glucose.first().utcOffset).isEqualTo(7_200_000L)
        assertThat(dataset.boluses.single().type).isEqualTo(BS.Type.SMB)
        assertThat(dataset.boluses.single().iCfg.dia).isEqualTo(6.0)
        assertThat(dataset.tempBasals.single().isAbsolute).isFalse()
        assertThat(dataset.profiles.activeAt(NOW)!!.schedule.isfMgdl(0)).isWithin(1e-9).of(2.5 * 18.01559)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = ';', quoteCharacter = '`', value = [
            """{"type":"glucose","t":1718452800000,"mgdl":120,"vald":false};vald""",
            """{"type":"glucose","t":1718452800000};mgdl""",
            """{"type":"glucose","t":1718452800,"mgdl":120};epoch milliseconds""",
            """{"type":"insulin","t":1718452800000};insulin""",
            """{"type":"bolus","t":1718452800000,"units":1,"kind":"AUTO","insulin":{"diaMs":1,"peakMs":1}};SMB""",
            """{"type":"tempBasal","t":1718452800000,"durationMs":1000};either uph or percent""",
            """{"type":"tempBasal","t":1718452800000,"durationMs":0,"uph":1};duration""",
            """{"type":"decision","t":1718452800000,"origin":"APS_RESULT","uph":1};durationMinutes""",
            """{"type":"glucose","t":17184528;Line 2"""
        ]
    )
    fun `a line the schema does not allow is refused by number`(line: String, hint: String) {
        val error = assertThrows<HistoryFormatException> { read(header, line) }
        assertThat(error).hasMessageThat().startsWith("Line 2: ")
        assertThat(error).hasMessageThat().contains(hint)
    }

    @Test
    fun `another schema, a schedule of less than a day and an empty file are refused`() {
        assertThat(assertThrows<HistoryFormatException> { read(header.replace("v1", "v2")) }).hasMessageThat().contains("aapsplus-history-v2")
        assertThat(assertThrows<HistoryFormatException> { read("""{"type":"glucose","t":$NOW,"mgdl":120}""") }).hasMessageThat().contains("found none")
        assertThrows<HistoryFormatException> { read() }
        val short = written(oneCycle()).replace("""{"durationMs":86400000,"value":1.0}""", """{"durationMs":3600000,"value":1.0}""")
        assertThat(assertThrows<HistoryFormatException> { NormalizedHistoryCodec.read(short.lineSequence()) }).hasMessageThat().contains("24 h")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"type":"glucose","t":1718452800000,"mgdl":#}""",
            """{"type":"glucose","t":1718452800000,"mgdl":120,"noise":#}""",
            """{"type":"bolus","t":1718452800000,"units":#,"insulin":{"diaMs":1,"peakMs":1}}""",
            """{"type":"bolus","t":1718452800000,"units":1,"insulin":{"diaMs":1,"peakMs":1,"concentration":#}}""",
            """{"type":"carbs","t":1718452800000,"grams":#}""",
            """{"type":"tempBasal","t":1718452800000,"durationMs":1000,"uph":#}""",
            """{"type":"extendedBolus","t":1718452800000,"durationMs":1000,"units":#}""",
            """{"type":"tempTarget","t":1718452800000,"durationMs":1000,"lowMgdl":100,"highMgdl":#}""",
            """{"type":"decision","t":1718452800000,"origin":"APS_RESULT","uph":#,"durationMinutes":30}""",
            """{"type":"decision","t":1718452800000,"origin":"APS_RESULT","mealData":{"carbs":#}}""",
            """{"type":"profile","t":0,"schedule":{"units":"mg/dl","basal":[{"durationMs":86400000,"value":#}],"isf":[{"durationMs":86400000,"value":50}],"ic":[{"durationMs":86400000,"value":10}],"target":[{"durationMs":86400000,"low":100,"high":100}],"insulin":{"diaMs":1,"peakMs":1}}}"""
        ]
    )
    fun `a number that is not finite is refused by line`(line: String) {
        read(header, line.replace("#", "100"))
        for (value in listOf("NaN", "\"NaN\"", "Infinity", "-Infinity", "1e999")) {
            assertThat(assertThrows<HistoryFormatException> { read(header, line.replace("#", value)) }).hasMessageThat().startsWith("Line 2: ")
        }
    }

    @ParameterizedTest
    @CsvSource("0,100", "-5,100", "120,100")
    fun `a target no pump would accept is refused`(low: String, high: String) {
        val line = """{"type":"tempTarget","t":$NOW,"durationMs":1000,"lowMgdl":$low,"highMgdl":$high}"""
        assertThat(assertThrows<HistoryFormatException> { read(header, line) }).hasMessageThat().contains("target")
    }

    @Test
    fun `what the format cannot hold is left out of a file and counted in it`() {
        val nan = Double.NaN
        val original = oneCycle(
            tempBasals = listOf(temp(NOW - 60 * MINUTE, Double.POSITIVE_INFINITY, 30), temp(NOW - 20 * MINUTE, 0.5, 30)),
            decisions = listOf(decision(NOW, rate = 0.5, minutes = 30).copy(mealData = MealData(carbs = 10.0, slopeFromMinDeviation = nan), eventualBgMgdl = nan))
        ).changed(
            glucose = listOf(reading(NOW - DAY).copy(noise = nan, raw = Double.NEGATIVE_INFINITY), reading(NOW - 60 * MINUTE, nan), reading(NOW)),
            tempTargets = listOf(target(NOW - 60 * MINUTE, nan, 30), target(NOW - 20 * MINUTE, 100.0, 60))
        )
        val text = written(original)
        assertThat(text).doesNotContain("NaN")
        assertThat(text).doesNotContain("Infinity")

        val restored = NormalizedHistoryCodec.read(text.lineSequence())
        assertThat(restored.glucose.map { it.timestamp }).containsExactly(NOW - DAY, NOW).inOrder()
        assertThat(restored.tempBasals.map { it.rate }).containsExactly(0.5)
        assertThat(restored.tempTargets.map { it.lowTarget }).containsExactly(100.0)
        assertThat(restored.decisions.single().rateUph).isEqualTo(0.5)
        assertThat(restored.decisions.single().mealData).isNull()
        assertThat(restored.readerGaps.filter { it.kind == DataGapKind.MALFORMED_ROWS_DROPPED }.sumOf { it.count }).isEqualTo(3)
        assertThat(restored.readerGaps.single { it.kind == DataGapKind.UNREADABLE_RECORDED_DECISIONS }.count).isEqualTo(1)
    }

    @Test
    fun `a target without an end comes back without one`() {
        val endless = TT(timestamp = NOW - MINUTE, reason = TT.Reason.ACTIVITY, highTarget = 140.0, lowTarget = 140.0, duration = Long.MAX_VALUE)
        val restored = NormalizedHistoryCodec.read(written(oneCycle().changed(tempTargets = listOf(endless))).lineSequence()).usableTempTargets.single()
        assertThat(restored.hasEnd).isFalse()
        assertThat(restored.duration).isEqualTo(Long.MAX_VALUE)
        assertThat(restored.reason).isEqualTo(TT.Reason.ACTIVITY)
    }

    @Test
    fun `an empty window, an open-ended estimate and steps that overflow are refused by line`() {
        val empty = header.replace("\"windowEndMs\":${NOW + DAY}", "\"windowEndMs\":$NOW")
        assertThat(assertThrows<HistoryFormatException> { read(empty) }).hasMessageThat().startsWith("Line 1: ")

        fun profile(t: Long, end: String, basal: String = """{"durationMs":86400000,"value":1}""") =
            """{"type":"profile","t":$t,"derived":true$end,"schedule":{"units":"mg/dl","basal":[$basal],"isf":[{"durationMs":86400000,"value":50}],"ic":[{"durationMs":86400000,"value":10}],"target":[{"durationMs":86400000,"low":100,"high":100}],"insulin":{"diaMs":1,"peakMs":1}}}"""
        assertThat(read(header, profile(NOW, ",\"endMs\":${NOW + 1}")).derivedProfiles).hasSize(1)
        // These three add up to 24 h once the sum has wrapped around.
        val wrapping = listOf(Long.MAX_VALUE, Long.MAX_VALUE, DAY + 2).joinToString(",") { """{"durationMs":$it,"value":1}""" }
        for (line in listOf(profile(NOW, ""), profile(NOW, ",\"endMs\":$NOW"), profile(NOW / 1000, ",\"endMs\":$NOW"), profile(NOW, ",\"endMs\":${NOW + 1}", wrapping))) {
            assertThat(assertThrows<HistoryFormatException> { read(header, line) }).hasMessageThat().startsWith("Line 2: ")
        }
    }
}
