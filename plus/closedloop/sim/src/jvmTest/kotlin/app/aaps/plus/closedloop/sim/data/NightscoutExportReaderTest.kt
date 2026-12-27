package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

class NightscoutExportReaderTest {

    private val t0 = Instant.parse("2024-06-15T08:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private fun read(
        treatments: String = "[]", entries: String = """[{"type":"sgv","sgv":120,"date":$t0}]""", status: String? = null, profile: String? = null,
        options: NightscoutReadOptions = NightscoutReadOptions(zoneId = "Europe/Prague")
    ) = NightscoutExportReader.read(NightscoutExport(listOf(entries), listOf(treatments), listOfNotNull(status), listOfNotNull(profile)), options)

    private fun HistoricalDataset.count(kind: DataGapKind) = readerGaps.filter { it.kind == kind }.sumOf { it.count }

    private val schedules = """"basal":[{"time":"00:00","value":"0.8"},{"time":"06:30","value":1.1}],"sens":[{"time":"00:00","value":2.5}],
        "carbratio":[{"time":"00:00","value":9}],"target_low":[{"time":"00:00","value":5}],"target_high":[{"time":"00:00","value":6},{"time":"22:00","value":7}]"""

    @Test
    fun `glucose is read from API v1 and v3 shapes, whatever the order`() {
        val dataset = read(
            entries = """{"status":200,"result":[
                {"type":"sgv","sgv":130,"date":${t0 + 5 * minute},"direction":"FortyFiveUp","noise":1,"filtered":131.5,"units":"mg/dl","isValid":true,"identifier":"b"},
                {"type":"sgv","sgv":"125","dateString":"2024-06-15T08:00:00.000Z","direction":null,"noise":null},
                {"sgv":99,"mills":${t0 + 10 * minute},"isValid":false},
                {"type":"sgv","sgv":111,"dateString":"2024-06-15T10:15:00"},
                {"type":"mbg","mbg":140,"date":$t0},
                {"type":"sgv","date":$t0},
                "not a document"]}"""
        )
        assertThat(dataset.glucose.map { it.timestamp - t0 }).containsExactly(0L, 5 * minute, 10 * minute, 15 * minute).inOrder()
        assertThat(dataset.glucose.map { it.value }).containsExactly(125.0, 130.0, 99.0, 111.0).inOrder()
        assertThat(dataset.glucose[1].trendArrow).isEqualTo(TrendArrow.FORTY_FIVE_UP)
        assertThat(dataset.glucose[1].raw).isEqualTo(131.5)
        assertThat(dataset.usableGlucose.map { it.value }).containsExactly(125.0, 130.0, 111.0).inOrder()
        assertThat(dataset.count(DataGapKind.TIME_ZONE_ASSUMED)).isEqualTo(1)
        assertThat(dataset.count(DataGapKind.UNSUPPORTED_RECORDS_IGNORED)).isEqualTo(1)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(2)
    }

    @Test
    fun `an export with one document per line is read`() {
        val dataset = read(entries = """{"_id":{"${'$'}oid":"a"},"type":"sgv","sgv":120,"date":{"${'$'}numberLong":"$t0"}}""" + "\n" + """{"type":"sgv","sgv":121,"date":${t0 + 5 * minute}}""")
        assertThat(dataset.glucose.map { it.value }).containsExactly(120.0, 121.0).inOrder()
    }

    @Test
    fun `mmol entries convert with the constant AAPS uses, and are never guessed`() {
        val named = read(entries = """[{"type":"sgv","sgv":5.5,"date":$t0,"units":"mmol"}]""")
        assertThat(named.glucose.single().value).isWithin(1e-9).of(5.5 * 18.01559)

        val unnamed = """[{"type":"sgv","sgv":5.5,"date":$t0}]"""
        val guessed = read(entries = unnamed)
        assertThat(guessed.usableGlucose).isEmpty()
        assertThat(guessed.count(DataGapKind.UNIT_AMBIGUITY)).isEqualTo(1)
        val told = read(entries = unnamed, options = NightscoutReadOptions("UTC", entryUnits = GlucoseUnit.MMOL))
        assertThat(told.usableGlucose.single().value).isWithin(1e-9).of(5.5 * 18.01559)
    }

    @Test
    fun `boluses keep their kind, validity and insulin, and a meal document gives both dose and carbs`() {
        val dataset = read(
            """[
            {"eventType":"Meal Bolus","created_at":"2024-06-15T10:00:00+02:00","insulin":4.5,"carbs":45,"duration":null},
            {"eventType":"Correction Bolus","date":${t0 + 1},"insulin":0.3,"type":"SMB","icfg":{"insulinLabel":"Fiasp","insulinEndTime":25200000,"insulinPeakTime":3300000,"concentration":1}},
            {"eventType":"Correction Bolus","date":${t0 + 2},"insulin":0.2,"isSMB":true},
            {"eventType":"SMB","date":${t0 + 3},"insulin":0.1},
            {"eventType":"Meal Bolus","date":${t0 + 4},"insulin":0.7,"type":"PRIMING"},
            {"eventType":"Meal Bolus","date":${t0 + 5},"insulin":8,"isValid":false},
            {"eventType":"Carb Correction","date":${t0 + 6},"carbs":30,"duration":120},
            {"eventType":"Carb Correction","date":${t0 + 7},"carbs":900}]"""
        )
        assertThat(dataset.boluses.map { it.timestamp - t0 }).containsExactly(0L, 1L, 2L, 3L, 4L, 5L).inOrder()
        assertThat(dataset.boluses.map { it.type }).containsExactly(BS.Type.NORMAL, BS.Type.SMB, BS.Type.SMB, BS.Type.SMB, BS.Type.PRIMING, BS.Type.NORMAL).inOrder()
        assertThat(dataset.usableBoluses.sumOf { it.amount }).isWithin(1e-9).of(5.1)
        assertThat(dataset.boluses[1].iCfg.peak).isEqualTo(55)
        assertThat(dataset.boluses[1].iCfg.dia).isEqualTo(7.0)
        assertThat(dataset.count(DataGapKind.INSULIN_CONFIG_ASSUMED)).isEqualTo(5)
        assertThat(dataset.carbs.map { it.amount to it.duration }).containsExactly(45.0 to 0L, 30.0 to 120 * minute).inOrder()
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(1)
    }

    @Test
    fun `temporary basals come as absolute, percent change, or a cancellation`() {
        val dataset = read(
            """[
            {"eventType":"Temp Basal","date":$t0,"duration":30,"absolute":1.5,"rate":1.5,"type":"NORMAL"},
            {"eventType":"Temp Basal","date":${t0 + 10 * minute},"duration":0},
            {"eventType":"Temp Basal","date":${t0 + 60 * minute},"durationInMilliseconds":1800000,"duration":30,"percent":-60,"rate":0.4},
            {"eventType":"Temp Basal","date":${t0 + 120 * minute},"duration":15,"percent":-100,"type":"PUMP_SUSPEND"},
            {"eventType":"Temp Basal","date":${t0 + 180 * minute},"duration":30,"rate":0.9},
            {"eventType":"Temp Basal","date":${t0 + 240 * minute},"duration":30}]"""
        )
        assertThat(dataset.tempBasals.map { Triple(it.isAbsolute, it.rate, it.duration / minute) }).containsExactly(
            Triple(true, 1.5, 10L), Triple(false, 40.0, 30L), Triple(false, 0.0, 15L), Triple(true, 0.9, 30L)
        ).inOrder()
        assertThat(dataset.tempBasals[2].type).isEqualTo(TB.Type.PUMP_SUSPEND)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(1)
    }

    @Test
    fun `extended boluses come from AAPS, from careportal, and from an emulated temporary basal`() {
        val dataset = read(
            """[
            {"eventType":"Combo Bolus","date":$t0,"enteredinsulin":1.2,"durationInMilliseconds":3600000,"isEmulatingTempBasal":false},
            {"eventType":"Combo Bolus","date":${t0 + 120 * minute},"enteredinsulin":"4","insulin":1,"splitNow":25,"splitExt":75,"duration":60},
            {"eventType":"Temp Basal","date":${t0 + 240 * minute},"duration":30,"absolute":2.1,
              "extendedEmulated":{"eventType":"Combo Bolus","enteredinsulin":0.5,"duration":30,"isEmulatingTempBasal":true}}]"""
        )
        assertThat(dataset.extendedBoluses.map { Triple(it.amount, it.duration / minute, it.isEmulatingTempBasal) })
            .containsExactly(Triple(1.2, 60L, false), Triple(3.0, 60L, false), Triple(0.5, 30L, true)).inOrder()
        assertThat(dataset.boluses.single().amount).isEqualTo(1.0)
        assertThat(dataset.tempBasals).isEmpty()
    }

    @Test
    fun `temporary targets convert with 18-01559 and end when cancelled`() {
        val dataset = read(
            """[
            {"eventType":"Temporary Target","date":$t0,"duration":60,"targetBottom":8,"targetTop":8,"units":"mmol","reason":"Activity"},
            {"eventType":"Temporary Target","date":${t0 + 20 * minute},"duration":0},
            {"eventType":"Temporary Target","date":${t0 + 90 * minute},"duration":30,"targetBottom":4.5,"targetTop":5},
            {"eventType":"Temporary Target","date":${t0 + 180 * minute},"duration":30,"targetBottom":80,"targetTop":90}]"""
        )
        assertThat(dataset.tempTargets.map { it.duration / minute }).containsExactly(20L, 30L, 30L).inOrder()
        assertThat(dataset.tempTargets[0].lowTarget).isWithin(1e-9).of(8 * 18.01559)
        assertThat(dataset.tempTargets[1].highTarget).isWithin(1e-9).of(5 * 18.01559)
        assertThat(dataset.tempTargets[2].highTarget).isEqualTo(90.0)
        assertThat(dataset.count(DataGapKind.UNIT_AMBIGUITY)).isEqualTo(1)
    }

    @Test
    fun `effective profiles win over requested ones, and those over the profile document`() {
        val document = "{\\\"units\\\":\\\"mmol\\\",${schedules.replace("\n", "").replace("\"", "\\\"")}}"
        val dataset = read(
            """[
            {"eventType":"Profile Switch","date":${t0 + 60 * minute},"profile":"Work","percentage":150,"timeshift":2,"duration":60},
            {"eventType":"Profile Switch","date":${t0 + 70 * minute},"profile":"Unknown"},
            {"eventType":"Note","date":${t0 + 180 * minute},"originalProfileName":"Work","profileJson":"$document"},
            {"eventType":"Note","date":${t0 + 190 * minute},"notes":"plain note"}]""",
            profile = """[{"defaultProfile":"Default","startDate":"2024-01-01T00:00:00Z","units":"mmol","store":{"Default":{"dia":6,$schedules},"Work":{"dia":7,$schedules},"Broken":{"basal":[]}}}]"""
        )
        val profiles = dataset.profiles
        val before = profiles.activeAt(t0)!!
        assertThat(before.origin).isEqualTo(ProfileOrigin.STATIC)
        assertThat(before.schedule.iCfg.dia).isEqualTo(6.0)
        assertThat(before.schedule.isfMgdl(0)).isWithin(1e-9).of(2.5 * 18.01559)
        assertThat(before.schedule.targetHighMgdl(23 * 3600)).isWithin(1e-9).of(7 * 18.01559)
        // 10:00 in Prague.
        assertThat(profiles.basalUphAt(t0)).isEqualTo(1.1)

        val switched = profiles.activeAt(t0 + 61 * minute)!!
        assertThat(switched.origin).isEqualTo(ProfileOrigin.REQUESTED)
        // At 08:00 the schedule shifted by 2 h is still on its 00:00-06:30 step.
        assertThat(switched.schedule.basalUph(8 * 3600)).isWithin(1e-9).of(0.8 * 1.5)
        assertThat(switched.schedule.isfMgdl(0)).isWithin(1e-9).of(2.5 * 18.01559 / 1.5)
        assertThat(profiles.activeAt(t0 + 121 * minute)!!.origin).isEqualTo(ProfileOrigin.STATIC)
        assertThat(profiles.activeAt(t0 + 181 * minute)!!.origin).isEqualTo(ProfileOrigin.EFFECTIVE)
        assertThat(dataset.count(DataGapKind.UNREADABLE_PROFILE)).isEqualTo(2)
        assertThat(dataset.therapyEvents.single().type).isEqualTo(TE.Type.NOTE)
    }

    @Test
    fun `a profile without a unit is refused`() {
        val dataset = read(profile = """[{"defaultProfile":"A","startDate":"2024-01-01T00:00:00Z","store":{"A":{$schedules}}}]""")
        assertThat(dataset.staticProfiles).isEmpty()
        assertThat(dataset.count(DataGapKind.UNREADABLE_PROFILE)).isEqualTo(1)
        assertThat(DatasetAuditor.audit(dataset).gaps(DataGapKind.MISSING_EFFECTIVE_PROFILE)).hasSize(1)
    }

    @Test
    fun `duplicates count once, and the last edit wins`() {
        val dataset = read(
            """[
            {"identifier":"x","eventType":"Meal Bolus","date":$t0,"insulin":4,"srvModified":2,"isValid":false},
            {"identifier":"x","eventType":"Meal Bolus","date":$t0,"insulin":4,"srvModified":1},
            {"_id":"y1","eventType":"Meal Bolus","date":${t0 + minute},"insulin":2},
            {"_id":"y2","eventType":"Meal Bolus","date":${t0 + minute},"insulin":2}]"""
        )
        assertThat(dataset.boluses.map { it.amount to it.isValid }).containsExactly(4.0 to false, 2.0 to true).inOrder()
        assertThat(dataset.count(DataGapKind.DUPLICATES_DROPPED)).isEqualTo(2)
    }

    @Test
    fun `an epoch in seconds is dropped instead of landing in 1970`() {
        val dataset = read("""[{"eventType":"Meal Bolus","date":${t0 / 1000},"insulin":4}]""")
        assertThat(dataset.boluses).isEmpty()
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(1)
    }

    @Test
    fun `a time that is no finite, plausible number is dropped`() {
        val dataset = read(
            entries = """[{"type":"sgv","sgv":120,"date":"$t0"},{"type":"sgv","sgv":121,"date":"Infinity"},{"type":"sgv","sgv":122,"date":"NaN"},
                {"type":"sgv","sgv":123,"date":1e300},{"type":"sgv","sgv":124,"date":${t0}000}]"""
        )
        assertThat(dataset.glucose.map { it.value }).containsExactly(120.0)
        assertThat(dataset.count(DataGapKind.MALFORMED_ROWS_DROPPED)).isEqualTo(4)
    }

    @Test
    fun `a byte order mark before blank lines does not hide the documents`() {
        val dataset = read(entries = "\uFEFF\n  {\"type\":\"sgv\",\"sgv\":120,\"date\":$t0}\n{\"type\":\"sgv\",\"sgv\":121,\"date\":${t0 + 5 * minute}}")
        assertThat(dataset.glucose.map { it.value }).containsExactly(120.0, 121.0).inOrder()
    }

    @Test
    fun `a deleted cancellation ends nothing`() {
        fun lasting(valid: Boolean) = read(
            """[{"eventType":"Temp Basal","date":$t0,"duration":30,"absolute":1.5},{"eventType":"Temp Basal End","date":${t0 + 10 * minute},"isValid":$valid},
            {"eventType":"Temporary Target","date":$t0,"duration":60,"targetBottom":140,"targetTop":140,"units":"mg/dl"},
            {"eventType":"Temporary Target Cancel","date":${t0 + 20 * minute},"isValid":$valid}]"""
        ).let { listOf(it.usableTempBasals.single().duration, it.usableTempTargets.single().duration) }
        assertThat(lasting(valid = true)).containsExactly(10 * minute, 20 * minute).inOrder()
        assertThat(lasting(valid = false)).containsExactly(30 * minute, 60 * minute).inOrder()
    }

    @Test
    fun `device statuses give one decision per cycle`() {
        val dataset = read(
            status = """[
            {"created_at":"2024-06-15T08:00:10Z","openaps":{
              "suggested":{"timestamp":"2024-06-15T08:00:05.000Z","rate":1.2,"duration":30,"units":0.3,"eventualBG":150,"IOB":1.1,"COB":20,"sensitivityRatio":0.9,"variable_sens":45,"reason":"because"},
              "enacted":{"timestamp":"2024-06-15T08:00:05.000Z","rate":1.2,"duration":30},"iob":{"iob":1.1}}},
            {"created_at":"2024-06-15T08:00:40Z","openaps":{"suggested":{"timestamp":"2024-06-15T08:00:05.000Z","rate":1.2,"duration":30}}},
            {"created_at":"2024-06-15T08:05:00Z","openaps":{"enacted":{"rate":0,"duration":0}}},
            {"created_at":"2024-06-15T08:10:00Z","openaps":{"suggested":{"timestamp":"2024-06-15T08:10:00.000Z","reason":"no change"}}},
            {"created_at":"2024-06-15T08:11:00Z","pump":{"reservoir":100}}]"""
        )
        assertThat(dataset.decisions.map { it.origin })
            .containsExactly(DecisionOrigin.NIGHTSCOUT_SUGGESTED, DecisionOrigin.NIGHTSCOUT_ENACTED, DecisionOrigin.NIGHTSCOUT_SUGGESTED).inOrder()
        with(dataset.decisions[0]) {
            assertThat(listOf(rateUph, smbUnits, cobGrams, sensitivityRatio, variableSensMgdl, iobUnits)).containsExactly(1.2, 0.3, 20.0, 0.9, 45.0, 1.1).inOrder()
            assertThat(timestampMs).isEqualTo(t0 + 5_000L)
        }
        assertThat(dataset.decisions[1].durationMinutes).isEqualTo(0)
        assertThat(dataset.decisions[2].rateUph).isNull()
        assertThat(dataset.decisions.map { it.timeIsUpload }).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun `an export without glucose needs a range`() {
        assertThrows<IllegalArgumentException> { read(entries = "[]") }
        val dataset = read(entries = "[]", options = NightscoutReadOptions("UTC", startMs = t0, endMs = t0 + minute))
        assertThat(DatasetAuditor.audit(dataset).cgm.activePct).isEqualTo(0.0)
    }
}
