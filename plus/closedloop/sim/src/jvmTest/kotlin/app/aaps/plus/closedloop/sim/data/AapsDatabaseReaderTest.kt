package app.aaps.plus.closedloop.sim.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.database.DATABASE_VERSION
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.entities.APSResult
import app.aaps.database.persistence.converters.toDb
import app.aaps.database.transactions.InsertOrUpdateApsResultTransaction
import app.aaps.database.transactions.InsertOrUpdateProfileSwitchTransaction
import app.aaps.database.transactions.SyncNsTemporaryBasalTransaction
import app.aaps.database.transactions.SyncNsTemporaryTargetTransaction
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.changed
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.profileSwitch
import app.aaps.plus.closedloop.sim.replay.HistoricalReplayer
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

class AapsDatabaseReaderTest {

    @TempDir
    lateinit var directory: File
    @TempDir
    lateinit var scratchParent: File
    private lateinit var file: File
    private lateinit var fixture: AapsDatabaseFixture

    @BeforeEach
    fun writeDatabase() {
        file = File(directory, "androidaps.db")
        fixture = AapsDatabaseFixture(file).also { it.write() }
    }

    private fun read(startMs: Long? = null, endMs: Long? = null) =
        AapsDatabaseReader.read(file, "UTC", startMs, endMs, scratchParent = scratchParent)

    private fun fingerprints() = directory.listFiles()!!.associate { it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }
    private fun scratchDirectories() = scratchParent.listFiles().orEmpty().toSet()

    @Test
    fun `every therapy table comes back, invalid and priming records included`() = with(fixture) {
        val dataset = read()

        assertThat(dataset.windowStartMs).isEqualTo(t0 - hour)
        assertThat(dataset.usableGlucose).hasSize(301)
        assertThat(dataset.glucose.filterNot { it.isValid }.map { it.value }).containsExactly(55.0)
        assertThat(dataset.glucose.map { it.value }).contains(13.0)
        assertThat(dataset.boluses.map { Triple(it.amount, it.type, it.isValid) }).containsExactly(
            Triple(3.0, BS.Type.NORMAL, true), Triple(4.0, BS.Type.NORMAL, true), Triple(0.4, BS.Type.SMB, true),
            Triple(0.7, BS.Type.PRIMING, true), Triple(8.0, BS.Type.NORMAL, false)
        ).inOrder()
        assertThat(dataset.boluses.first().iCfg.isEqual(insulin)).isTrue()
        assertThat(dataset.usableBoluses.sumOf { it.amount }).isWithin(1e-9).of(7.4)
        assertThat(dataset.usableCarbs.single().amount).isEqualTo(45.0)
        assertThat(dataset.tempBasals.map { Triple(it.isAbsolute, it.rate, it.isValid) }).containsExactly(Triple(true, 2.0, true), Triple(false, 40.0, true), Triple(true, 0.0, false)).inOrder()
        assertThat(dataset.extendedBoluses.map { it.amount to it.isEmulatingTempBasal }).containsExactly(1.2 to false, 0.5 to true).inOrder()
        assertThat(dataset.tempTargets.single().lowTarget).isEqualTo(140.0)
        assertThat(dataset.therapyEvents).hasSize(1)
        assertThat(dataset.profileSwitches).hasSize(1)

        val profile = dataset.profiles.activeAt(t0)!!
        assertThat(profile.origin).isEqualTo(ProfileOrigin.EFFECTIVE)
        assertThat(profile.schedule.isfMgdl(0)).isWithin(1e-9).of(2.5 * 18.01559)

        val audit = DatasetAuditor.audit(dataset)
        assertThat(audit.counts.invalidExcluded).isEqualTo(4)
        assertThat(audit.counts.primingExcluded).isEqualTo(1)
    }

    @Test
    fun `decisions come with the controller's own inputs, and uploaded statuses fill in the rest`() = with(fixture) {
        val decisions = read().decisions
        assertThat(decisions.map { it.origin }).containsExactly(DecisionOrigin.APS_RESULT, DecisionOrigin.NIGHTSCOUT_SUGGESTED).inOrder()
        with(decisions[0]) {
            assertThat(listOf(rateUph, smbUnits, sensitivityRatio, algorithm)).containsExactly(1.4, 0.4, 1.1, "SMB").inOrder()
            assertThat(mealData!!.mealCOB).isEqualTo(31.0)
            assertThat(oapsProfile).isEqualTo(fixture.oapsProfile)
        }
        assertThat(decisions[1].timestampMs).isEqualTo(t0 + 3 * hour)
    }

    @Test
    fun `the replay uses the recorded limits and inputs`() = with(fixture) {
        val inputs = mutableListOf<CycleInput>()
        val oref = Oref1ControllerAdapter()
        val spy = object : ControllerUnderTest {
            override val id = "spy"
            override fun decide(input: CycleInput): ControllerDecision = oref.decide(input).also { inputs += input }
        }
        val artifact = HistoricalReplayer().replay(read(startMs = t0 + 5 * hour), spy)
        assertThat(artifact.divergenceHorizon.totalCycles).isGreaterThan(200)

        val withTarget = inputs.first { it.evaluationTimeMs == t0 + 9 * hour + 5 * minute }
        assertThat(withTarget.profileConfig.targetMinMgdl).isEqualTo(140.0)
        val percent = inputs.first { it.evaluationTimeMs == t0 + 7 * hour + 5 * minute }.currentTemp
        assertThat(percent.rate).isWithin(1e-9).of(0.32)
        assertThat(percent.duration).isEqualTo(25)
        val emulated = inputs.first { it.evaluationTimeMs == t0 + 12 * hour + 5 * minute }.currentTemp
        assertThat(emulated.rate).isWithin(1e-9).of(1.8)

        inputs.clear()
        HistoricalReplayer().replay(read(), spy)
        // The history starts at t0 - 2 h and this insulin acts for 6 h.
        assertThat(inputs.first().evaluationTimeMs).isEqualTo(t0 + 4 * hour)
    }

    @Test
    fun `a time range keeps the lookback but not what follows`() = with(fixture) {
        val dataset = read(startMs = t0 + hour + 30 * minute, endMs = t0 + 3 * hour)
        assertThat(dataset.inWindow(dataset.usableBoluses).map { it.amount }).containsExactly(0.4)
        assertThat(dataset.boluses.map { it.amount }).containsExactly(3.0, 4.0, 0.4).inOrder()
        assertThat(dataset.glucose.last().timestamp).isLessThan(t0 + 3 * hour)
        assertThat(dataset.tempBasals).isEmpty()
        assertThat(dataset.decisions).hasSize(1)
        assertThat(dataset.effectiveProfiles).hasSize(1)
    }

    @Test
    fun `the source is untouched and the scratch copy is gone`() {
        val before = fingerprints()
        read()
        assertThat(fingerprints()).isEqualTo(before)
        assertThat(scratchDirectories()).isEmpty()
    }

    @Test
    fun `an older or newer schema is named instead of migrated or wiped`() {
        for ((version, hint) in listOf(DATABASE_VERSION - 1 to "no migrations", DATABASE_VERSION + 1 to "newer AAPS build")) {
            fixture.setUserVersion(version)
            val before = fingerprints()
            val error = assertThrows<AapsDatabaseReadException> { read() }
            assertThat(error).hasMessageThat().contains("schema version $version")
            assertThat(error).hasMessageThat().contains("needs version $DATABASE_VERSION")
            assertThat(error).hasMessageThat().contains(hint)
            assertThat(fingerprints()).isEqualTo(before)
        }
    }

    @Test
    fun `a stored Hovorka MPC result reads back from the database`() = with(fixture) {
        val stored = apsResult(t0 + 20 * hour).also { it.algorithm = APSResult.Algorithm.HOVORKA_MPC }
        add(InsertOrUpdateApsResultTransaction(stored))
        val dataset = read()
        assertThat(dataset.readerGaps).isEmpty()
        with(dataset.decisions.single { it.timestampMs == t0 + 20 * hour }) {
            assertThat(listOf(algorithm, rateUph, durationMinutes, smbUnits, eventualBgMgdl)).containsExactly("HOVORKA_MPC", 1.4, 30, 0.4, 160.0).inOrder()
        }
    }

    @Test
    fun `an algorithm from another build costs the decisions, not the history`() {
        fixture.sql("UPDATE apsResults SET algorithm = 'HOVORKA'")
        val dataset = read()
        assertThat(dataset.readerGaps.map { it.kind }).contains(DataGapKind.UNREADABLE_RECORDED_DECISIONS)
        assertThat(dataset.usableGlucose).hasSize(301)
        assertThat(dataset.decisions.map { it.origin }.toSet()).containsExactly(DecisionOrigin.NIGHTSCOUT_SUGGESTED)
    }

    @Test
    fun `an unknown algorithm outside the requested time costs nothing`() = with(fixture) {
        add(InsertOrUpdateApsResultTransaction(apsResult(t0 + 20 * hour)))
        sql("UPDATE apsResults SET algorithm = 'HOVORKA' WHERE timestamp = ${t0 + 20 * hour}")
        val dataset = read(endMs = t0 + 19 * hour)
        assertThat(dataset.readerGaps).isEmpty()
        assertThat(dataset.decisions.map { it.origin }).contains(DecisionOrigin.APS_RESULT)
        assertThat(read().readerGaps.map { it.kind }).contains(DataGapKind.UNREADABLE_RECORDED_DECISIONS)
    }

    @Test
    fun `a temporary target set long ago still runs`(): Unit = with(fixture) {
        val endless = TT(timestamp = t0 - 20 * 24 * hour, reason = TT.Reason.CUSTOM, highTarget = 150.0, lowTarget = 150.0, duration = Long.MAX_VALUE)
        add(SyncNsTemporaryTargetTransaction(listOf(endless.toDb())))
        fun activeAt(time: Long) = read().usableTempTargets.filter { it.timestamp <= time && it.end > time }.map { it.lowTarget }
        assertThat(activeAt(t0)).containsExactly(150.0)
        // The fixture's own target replaced it.
        assertThat(activeAt(t0 + 9 * hour + 5 * minute)).containsExactly(140.0)
    }

    @Test
    fun `a range that starts after an order still finds it`() = with(fixture) {
        val ordered = t0 + 14 * hour
        add(
            InsertOrUpdateApsResultTransaction(apsResult(ordered, minutes = 120)),
            SyncNsTemporaryBasalTransaction(listOf(TB(timestamp = ordered + 5_000L, type = TB.Type.NORMAL, isAbsolute = true, rate = 1.4, duration = 45 * minute).toDb()), false)
        )
        val inputs = mutableListOf<CycleInput>()
        val spy = object : ControllerUnderTest {
            override val id = "spy"
            override fun decide(input: CycleInput): ControllerDecision = ControllerDecision().also { inputs += input }
        }
        HistoricalReplayer().replay(read(startMs = ordered + 10 * minute, endMs = ordered + 20 * minute), spy)
        assertThat(inputs.map { it.currentTemp.duration }).containsExactly(110, 105).inOrder()
    }

    @Test
    fun `the requested profile is the one AAPS would name, also when timed switches overlap`(): Unit = with(fixture) {
        val switches = listOf(profileSwitch(t0 - 2 * hour, "base"), profileSwitch(t0, "long", minutes = 300), profileSwitch(t0 + hour, "short", minutes = 60))
        add(*switches.map { InsertOrUpdateProfileSwitchTransaction(it.toDb()) }.toTypedArray())
        val timeline = read().let { it.changed(effectiveProfiles = emptyList()) }.profiles
        val times = (-3 * 60..7 * 60 step 30).map { t0 + it * minute }
        val asked = runBlocking { JvmAppDatabaseBuilder().provideAppRepository(file.path).use { db -> times.map { db.getProfileSwitchActiveAt(it)!!.profileName } } }
        assertThat(times.map { timeline.activeAt(it)!!.schedule.name }).isEqualTo(asked)
        assertThat(asked.distinct()).containsExactly("P", "base", "long", "short")
    }

    @Test
    fun `rows still in the write-ahead log are read, and neither file changes`() {
        val connection = BundledSQLiteDriver().open(file.path)
        try {
            connection.prepare("PRAGMA journal_mode = WAL").use { it.step() }
            connection.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { it.step() }
            val copied = connection.prepare("SELECT name FROM pragma_table_info('glucoseValues') WHERE name NOT IN ('id', 'timestamp', 'value')").use { statement ->
                buildList { while (statement.step()) add(statement.getText(0)) }.joinToString()
            }
            val time = fixture.t0 + 25 * fixture.hour
            connection.execSQL("INSERT INTO glucoseValues (timestamp, value, $copied) SELECT $time, 222.0, $copied FROM glucoseValues WHERE timestamp = ${fixture.t0}")
            assertThat(File(file.path + "-wal").length()).isGreaterThan(0L)

            val before = fingerprints()
            assertThat(before.keys).contains("androidaps.db-wal")
            assertThat(read().usableGlucose.last().let { it.timestamp to it.value }).isEqualTo(time to 222.0)
            assertThat(fingerprints()).isEqualTo(before)
        } finally {
            connection.close()
        }
    }

    @Test
    fun `a damaged copy is named as such, and leaves no scratch copy`() {
        val whole = file.readBytes()
        val headerOnly = File(directory, "header.db").apply { writeBytes(whole.copyOf(16)) }
        val damaged = File(directory, "damaged.db").apply { writeBytes(whole.copyOf(4096) + ByteArray(whole.size - 4096) { 0x5A }) }
        for (broken in listOf(headerOnly, damaged)) {
            assertThat(assertThrows<AapsDatabaseReadException> { AapsDatabaseReader.read(broken, "UTC", scratchParent = scratchParent) }).hasMessageThat().contains(broken.name)
        }
        assertThat(scratchDirectories()).isEmpty()
    }

    @Test
    fun `a file that is no database is refused`() {
        val other = File(directory, "export.zip").apply { writeText("PK not a database") }
        assertThat(assertThrows<AapsDatabaseReadException> { AapsDatabaseReader.read(other, "UTC") }).hasMessageThat().contains("Not a SQLite database")
        assertThrows<AapsDatabaseReadException> { AapsDatabaseReader.read(File(directory, "missing.db"), "UTC") }
    }
}
