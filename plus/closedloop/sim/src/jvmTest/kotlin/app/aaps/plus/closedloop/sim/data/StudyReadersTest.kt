package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.plus.closedloop.sim.data.StudyFixtures.LoopPerson
import app.aaps.plus.closedloop.sim.data.StudyFixtures.azt1d
import app.aaps.plus.closedloop.sim.data.StudyFixtures.clock
import app.aaps.plus.closedloop.sim.data.StudyFixtures.glucose
import app.aaps.plus.closedloop.sim.data.StudyFixtures.metaboNet
import app.aaps.plus.closedloop.sim.data.StudyFixtures.writeLoop
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.Scripted
import app.aaps.plus.closedloop.sim.replay.HistoricalReplayer
import app.aaps.plus.closedloop.sim.replay.InsulinDelivery
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.File
import java.time.Instant
import java.util.Locale

class StudyReadersTest {

    @TempDir
    lateinit var directory: File

    private val day = 288
    private fun utc(text: String) = Instant.parse(text).toEpochMilli()
    private fun HistoricalDataset.count(kind: DataGapKind) = readerGaps.filter { it.kind == kind }.sumOf { it.count }

    private fun metaboNetDataset(csv: String) = MetaboNetReader.read(listOf(DelimitedTable.of(csv, ',')), "synthetic")

    private fun loopDataset(id: String = "7") = LocalCorpora.open(directory, CorpusFormat.JAEB_LOOP).load(id)

    @Test
    fun `AZT1D rows are Arizona time, mg per dL, U per hour and grams`() {
        val dataset = Azt1dReader.read(azt1d(day), "a")

        assertThat(dataset.zoneId).isEqualTo("America/Phoenix")
        assertThat(dataset.glucose.first().timestamp).isEqualTo(utc("2024-06-10T07:00:00Z"))
        assertThat(dataset.glucose.map { it.value }).isEqualTo((0 until day).map { glucose(it).toDouble() })
        assertThat(dataset.tempBasals.map { Triple(it.rate, it.isAbsolute, it.duration / 3_600_000.0) }).containsExactly(Triple(0.8, true, 12.0), Triple(1.2, true, 12.0)).inOrder()
        assertThat(dataset.boluses.map { it.amount }).containsExactly(3.0, 3.0, 3.0)
        assertThat(dataset.boluses.first().timestamp).isEqualTo(utc("2024-06-10T11:10:00Z"))
        assertThat(dataset.carbs.map { it.amount }).containsExactly(30.0, 30.0, 30.0)
        assertThat(InsulinDelivery(dataset).totals(dataset.windowStartMs, dataset.windowEndMs).totalUnits).isWithin(1e-6).of(12 * 0.8 + 12 * 1.2 + 9.0)
    }

    @Test
    fun `AZT1D quirks are dropped and counted, not guessed`() {
        val dataset = Azt1dReader.read(
            azt1d(
                24,
                "${clock(24)},sleep,Automatic Bolus/Correction,19.1,0.5,0.5,0,,150",
                // The same row twice, as in the published files.
                "${clock(24)},sleep,Automatic Bolus/Correction,19.1,0.5,0.5,0,,150",
                "${clock(25)},0,Extended 60.00%/3.27,,0,1.96,1.96,36,155",
                "${clock(26)},0,0,,0,0,0,0,160",
                "not a time,,,,,,,,100",
                "${clock(27)},,,,,,,,"
            ),
            "a"
        )
        assertThat(dataset.boluses.map { it.amount to it.type }).containsExactly(0.5 to BS.Type.SMB, 1.96 to BS.Type.NORMAL).inOrder()
        assertThat(dataset.carbs.map { it.amount }).containsExactly(36.0)
        assertThat(dataset.tempBasals.maxOf { it.rate }).isEqualTo(0.8)
        assertThat(dataset.glucose).hasSize(27)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(3)
        assertThat(dataset.count(DataGapKind.DUPLICATES_DROPPED)).isEqualTo(2)
        assertThat(dataset.readerGaps.map { it.detail }.filter { "Extended" in it || "sleep" in it }).hasSize(2)
    }

    @Test
    fun `AZT1D subject 14 has another column order and mixed glucose`() {
        val rows = (0 until 24).map { "${clock(it)},0.9,,,,,${glucose(it)},," }
        val dataset = Azt1dReader.read((listOf(StudyFixtures.AZT1D_SUBJECT_14_HEADER) + rows).joinToString("\n"), "a")
        assertThat(dataset.glucose.map { it.value }).isEqualTo((0 until 24).map { glucose(it).toDouble() })
        assertThat(dataset.tempBasals.single().rate).isEqualTo(0.9)
        assertThat(dataset.readerGaps.any { "fingerstick" in it.detail }).isTrue()
    }

    @Test
    fun `a file with other columns is refused by name`() {
        val renamed = azt1d(24).replaceFirst("CarbSize", "Carbs")
        assertThat(assertThrows<IllegalArgumentException> { Azt1dReader.read(renamed, "a") }).hasMessageThat().contains("CarbSize")
        assertThat(assertThrows<IllegalArgumentException> { metaboNetDataset(metaboNet(24).replaceFirst("bolus", "bolus_u")) }).hasMessageThat().contains("bolus")
    }

    @Test
    fun `a MetaboNet row holds the insulin of the five minutes before it`() {
        val dataset = metaboNetDataset(metaboNet(day))
        val basal = dataset.tempBasals.single()
        assertThat(basal.rate).isWithin(1e-9).of(1.2)
        assertThat(basal.timestamp).isEqualTo(utc("2024-06-09T23:55:00Z"))
        assertThat(basal.end).isEqualTo(utc("2024-06-10T23:55:00Z"))
        assertThat(dataset.boluses.first().timestamp).isEqualTo(utc("2024-06-10T04:05:00Z"))
        assertThat(dataset.carbs.first().timestamp).isEqualTo(utc("2024-06-10T04:05:00Z"))
        assertThat(dataset.count(DataGapKind.TIME_ZONE_ASSUMED)).isEqualTo(1)
    }

    @Test
    fun `MetaboNet subjects whose basal is not basal are refused`() {
        val injections = metaboNet(24).replace("AID,Tandem", "MDI,Multiple Daily Injections")
        assertThat(assertThrows<IllegalArgumentException> { metaboNetDataset(injections) }).hasMessageThat().contains("injections")
        val merged = metaboNet(24) { "" }
        assertThat(assertThrows<IllegalArgumentException> { metaboNetDataset(merged) }).hasMessageThat().contains("No basal insulin")
    }

    @Test
    fun `Loop participants are found across interleaved, split files, each in the roster's zone`() {
        writeLoop(directory, listOf(LoopPerson("7", "-5", 2 * day), LoopPerson("12", "5.5", day) { if (it < 10) "0.5" else "2.0" }), cgmOnly = "99")
        val corpus = LocalCorpora.open(directory, null)
        assertThat(corpus.subjectIds).containsExactly("7", "12").inOrder()

        val first = corpus.load("7")
        assertThat(first.zoneId).isEqualTo("-05:00")
        assertThat(first.glucose.map { it.timestamp }).isEqualTo((0 until 2 * day).map { utc("2024-06-10T00:00:00Z") + it * 300_000L })
        first.glucose.forEachIndexed { i, gv -> assertThat(gv.value).isWithin(1e-9).of(glucose(i).toDouble()) }
        assertThat(first.boluses).hasSize(6)
        assertThat(first.carbs).hasSize(6)
        assertThat(InsulinDelivery(first).totals(first.windowStartMs, first.windowEndMs).basalUnits).isWithin(1e-6).of(48 * 1.5)

        val second = corpus.load("12")
        assertThat(second.zoneId).isEqualTo("+05:30")
        assertThat(second.glucose).hasSize(day)
        assertThat(second.tempBasals.map { it.rate }.distinct()).containsExactly(0.5, 2.0).inOrder()
    }

    @Test
    fun `Loop calibrations, suspends, extended boluses, repeats and both meal tables`() {
        writeLoop(
            directory, listOf(LoopPerson("7", "0", day) { if (it == 20) "" else "1.5" }),
            extraBolus = listOf("900|9|7|${clock(60)}|dual/square|1.0||2.0||7200000|", "901|9|7|${clock(50)}|normal|3.0|||||", "902|9|7|${clock(80)}|square|||1.0||0|"),
            wizard = listOf("1|9|7|${clock(10)}|25", "2|9|7|${clock(50)}|30", "3|9|7|${clock(70)}|15")
        )
        val tables = File(directory, "Data Tables")
        File(tables, "LOOPDeviceBasal1.txt").run { writeText(readText().replace("${clock(20)}|temp|300000||", "${clock(20)}|suspend|300000||")) }
        File(tables, "LOOPDeviceCGM2.txt").appendText("999|9|7|${clock(287)}|Calibration|20.0|mmol/L\r\n998|9|7|${clock(286)}|CGM|9.0|mmol/L\r\n997|9|7|${clock(288)}|CGM|140|\r\n")

        val dataset = loopDataset()
        assertThat(dataset.glucose).hasSize(day)
        assertThat(dataset.glucose.maxOf { it.value }).isLessThan(160.0)
        assertThat(dataset.count(DataGapKind.UNIT_AMBIGUITY)).isEqualTo(1)
        assertThat(dataset.tempBasals.single { it.rate == 0.0 }.timestamp).isEqualTo(utc("2024-06-10T01:40:00Z"))
        assertThat(dataset.boluses.map { it.amount }).containsExactly(3.0, 1.0, 3.0, 3.0).inOrder()
        assertThat(dataset.extendedBoluses.map { it.amount to it.duration }).containsExactly(2.0 to 7_200_000L)
        // The calculator's entries stop counting where the food log begins.
        assertThat(dataset.carbs.map { it.amount }).containsExactly(25.0, 30.0, 30.0, 30.0).inOrder()
        assertThat(dataset.count(DataGapKind.DUPLICATES_DROPPED)).isEqualTo(2)
    }

    @Test
    fun `the estimated profile comes from the days before, and only after a day with enough basal`() {
        val dataset = Azt1dReader.read(azt1d(4 * day) { step -> if (step / day == 1 && step % day > 100) "" else if (step % day < 144) "0.8" else "1.2" }, "a")
        fun at(dayOfJune: Int, hour: Int) = utc(String.format(Locale.ROOT, "2024-06-%02dT%02d:30:00Z", dayOfJune, hour + 7))

        assertThat(dataset.profiles.activeAt(at(10, 5))).isNull()
        val second = dataset.profiles.activeAt(at(11, 5))!!
        assertThat(second.origin).isEqualTo(ProfileOrigin.DERIVED)
        assertThat(second.schedule.basalUph(5 * 3600)).isWithin(1e-9).of(0.8)
        assertThat(second.schedule.basalUph(15 * 3600)).isWithin(1e-9).of(1.2)
        // 24 U of basal and 9 U of boluses on the first day.
        assertThat(second.schedule.isfMgdl(0)).isEqualTo(55.0)
        assertThat(second.schedule.carbRatio(0)).isWithin(1e-9).of(15.2)
        // The second day lost its basal at 08:25, so nothing is known about the third day's insulin on board.
        assertThat(dataset.profiles.activeAt(at(12, 5))).isNull()
        assertThat(dataset.profiles.activeAt(at(13, 5))).isNotNull()

        val artifact = HistoricalReplayer().replay(dataset, Scripted(ControllerDecision()))
        assertThat(artifact.skippedCycles).containsEntry("no profile", 2 * day)
        assertThat(artifact.cycles).hasSize(2 * day)
        assertThat(artifact.audit.gaps(DataGapKind.DERIVED_PROFILE_FALLBACK)).hasSize(2)
    }

    enum class Study { AZT1D, METABONET, JAEB_LOOP }

    @ParameterizedTest
    @EnumSource(Study::class)
    fun `replaying a study sees nothing of the rows after a cycle`(study: Study) {
        val cut = 2 * day + 100
        // What starts at a reading's own moment answers it. MetaboNet writes that on the next row.
        fun read(name: String, basalAfter: String, steps: Int, meal: Int? = null): HistoricalDataset = when (study) {
            Study.AZT1D -> Azt1dReader.read(azt1d(steps, extraMeal = meal) { if (it > cut) basalAfter else "0.8" }, "a")
            Study.METABONET -> metaboNetDataset(metaboNet(steps, extraMeal = meal?.plus(1)) { if (it > cut) basalAfter else "0.1" })
            Study.JAEB_LOOP -> LocalCorpora.open(writeLoop(File(directory, name), listOf(LoopPerson("7", "0", steps, meal) { if (it >= cut) basalAfter else "1.5" })), null).load("7")
        }

        fun seen(dataset: HistoricalDataset): List<List<Any?>> {
            val until = dataset.glucose[cut].timestamp
            return HistoricalReplayer().replay(dataset, Oref1ControllerAdapter()).cycles.filter { it.timeMs <= until }.map { listOf(it.timeMs, it.iobUnits, it.cobGrams, it.deltaMgdl, it.replayed, it.reason) }
        }

        val whole = seen(read("whole", basalAfter = if (study == Study.METABONET) "0.1" else "0.8", steps = 3 * day))
        // From the start of the second day, the first with a profile, to the cut.
        assertThat(whole).hasSize(cut - day + 1)
        assertThat(seen(read("other", basalAfter = "0.4", steps = 3 * day, meal = cut))).isEqualTo(whole)
        // The window ends before the last reading, so one row stays after the cut.
        assertThat(seen(read("short", basalAfter = "0.4", steps = cut + 2, meal = cut))).isEqualTo(whole)
    }

    @Test
    fun `an extended bolus over midnight counts on each day for what ran on it`() {
        // 0.5 U/h from 22:00 on the second day, stopped at 04:00 or at 02:00.
        fun read(name: String, units: Double, hours: Int) = LocalCorpora.open(
            writeLoop(File(directory, name), listOf(LoopPerson("7", "0", 3 * day)), extraBolus = listOf("900|9|7|${clock(day + 264)}|square|||$units||${hours * 3_600_000}|")), null
        ).load("7")

        val long = read("long", 3.0, 6)
        val short = read("short", 2.0, 4)
        // Days of 45 U and 46 U: only the hour's 1 U before midnight belongs to the second.
        assertThat(long.profiles.activeAt(utc("2024-06-12T00:00:00Z"))!!.schedule.carbRatio(0)).isWithin(1e-9).of(11.0)
        assertThat(short.derivedProfiles).isEqualTo(long.derivedProfiles)

        fun untilTwo(dataset: HistoricalDataset) = HistoricalReplayer().replay(dataset, Oref1ControllerAdapter()).cycles.filter { it.timeMs <= utc("2024-06-12T02:00:00Z") }
            .map { listOf(it.timeMs, it.iobUnits, it.replayed, it.reason) }
        assertThat(untilTwo(short)).isEqualTo(untilTwo(long).also { assertThat(it).hasSize(day + 25) })
    }

    @Test
    fun `carbs no app accepts are dropped, not the person`() {
        val dataset = Azt1dReader.read(azt1d(24, "${clock(24)},,,,,,,401,120", "${clock(25)},,,,,,,400,120", "${clock(26)},,,,,,,-5,120"), "a")
        assertThat(dataset.carbs.map { it.amount }).containsExactly(400.0)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(2)
    }

    @Test
    fun `Loop basal of no or impossible length is dropped`() {
        writeLoop(directory, listOf(LoopPerson("7", "0", day)))
        fun row(step: Int, duration: String) = "9|9|7|${clock(step)}|scheduled|$duration|3.0||\r\n"
        File(directory, "Data Tables/LOOPDeviceBasal1.txt")
            .appendText(row(day, "0") + row(day + 1, "-300000") + row(day + 2, "86400001") + row(day + 3, "3e13") + row(day + 4, "1e300") + row(day + 5, "86400000"))
        val dataset = loopDataset()
        assertThat(dataset.tempBasals.filter { it.rate == 3.0 }.map { it.timestamp to it.duration }).containsExactly(utc("2024-06-11T00:25:00Z") to 86_400_000L)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(5)
        assertThat(dataset.derivedProfiles.size).isAtMost(2)
    }

    @Test
    fun `Loop extended boluses that are broken or repeated are counted`() {
        fun row(step: Int, units: String, duration: String) = "9|9|7|${clock(step)}|square|||$units||$duration|"
        writeLoop(
            directory, listOf(LoopPerson("7", "0", day)),
            extraBolus = listOf(row(60, "1.0", "3600000"), row(60, "2.0", "3600000"), row(60, "1.5", "3600000"), row(70, "1.0", "0"), row(71, "1.0", ""), row(72, "-1.0", "3600000"), row(73, "1.0", "1e300"), row(74, "0", "0"))
        )
        val dataset = loopDataset()
        assertThat(dataset.extendedBoluses.map { it.amount to it.duration }).containsExactly(2.0 to 3_600_000L)
        assertThat(dataset.count(DataGapKind.DUPLICATES_DROPPED)).isEqualTo(2)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(4)
    }

    @Test
    fun `Loop times may name their offset`() {
        writeLoop(directory, listOf(LoopPerson("7", "-5", day)))
        File(directory, "Data Tables/LOOPDeviceCGM2.txt").appendText(
            listOf("2024-06-11 00:00:00Z", "2024-06-11T00:05:00Z", "2024-06-11 02:10:00+02:00", "2024-06-10T19:15:00-05:00").joinToString("") { "9|9|7|$it|CGM|6.0|mmol/L\r\n" }
        )
        val dataset = loopDataset()
        assertThat(dataset.glucose.takeLast(4).map { it.timestamp }).isEqualTo((0..3).map { utc("2024-06-11T00:00:00Z") + it * 300_000L })
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(0)
    }
}
