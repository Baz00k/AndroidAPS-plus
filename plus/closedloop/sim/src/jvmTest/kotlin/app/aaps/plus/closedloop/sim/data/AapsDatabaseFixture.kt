package app.aaps.plus.closedloop.sim.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.DS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.database.AppRepository
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.entities.APSResult
import app.aaps.database.persistence.converters.toDb
import app.aaps.database.transactions.CgmSourceTransaction
import app.aaps.database.transactions.InsertOrUpdateApsResultTransaction
import app.aaps.database.transactions.InsertOrUpdateBolusTransaction
import app.aaps.database.transactions.InsertOrUpdateCarbsTransaction
import app.aaps.database.transactions.InsertOrUpdateEffectiveProfileSwitchTransaction
import app.aaps.database.transactions.InsertOrUpdateProfileSwitchTransaction
import app.aaps.database.transactions.InsertOrUpdateTherapyEventTransaction
import app.aaps.database.transactions.SyncNsExtendedBolusTransaction
import app.aaps.database.transactions.SyncNsTemporaryBasalTransaction
import app.aaps.database.transactions.SyncNsTemporaryTargetTransaction
import app.aaps.database.transactions.Transaction
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.time.Instant

/** A database written by AAPS' own Room code, with one of everything the reader has to tell apart. */
internal class AapsDatabaseFixture(private val file: File) {

    val t0: Long = Instant.parse("2024-06-15T08:00:00Z").toEpochMilli()
    val minute = 60_000L
    val hour = 60 * minute
    val insulin = ICfg("Fiasp", peak = 55, dia = 6.0, concentration = 1.0)
    private val day = 24 * hour

    val oapsProfile = OapsProfile(
        dia = 6.0, min_5m_carbimpact = 0.0, max_iob = 9.5, max_daily_basal = 1.2, max_basal = 3.5, min_bg = 90.0, max_bg = 100.0, target_bg = 95.0, carb_ratio = 9.0,
        sens = 45.0, autosens_adjust_targets = false, max_daily_safety_multiplier = 3.0, current_basal_safety_multiplier = 4.0, high_temptarget_raises_sensitivity = false,
        low_temptarget_lowers_sensitivity = false, sensitivity_raises_target = false, resistance_lowers_target = false, adv_target_adjustments = false, exercise_mode = false,
        half_basal_exercise_target = 160, maxCOB = 120, skip_neutral_temps = false, remainingCarbsCap = 90, enableUAM = true, A52_risk_enable = false, SMBInterval = 4,
        enableSMB_with_COB = true, enableSMB_with_temptarget = false, allowSMB_with_high_temptarget = false, enableSMB_always = true, enableSMB_after_carbs = true,
        maxSMBBasalMinutes = 45, maxUAMSMBBasalMinutes = 40, bolus_increment = 0.1, carbsReqThreshold = 1, current_basal = 0.8, temptargetSet = false, autosens_max = 1.2,
        out_units = "mg/dL", lgsThreshold = null, variable_sens = 0.0, insulinDivisor = 65, TDD = 42.0
    )

    fun write() = withRepository { db ->
        val glucose = (-12..288).map { gv(t0 + it * 5 * minute, 100.0 + it % 40) } + gv(t0 + minute, 55.0, valid = false) + gv(t0 + 2 * minute, 13.0)
        db.runTransactionSuspend(CgmSourceTransaction(glucose.map { it.toDb() }, emptyList(), null))
        listOf(
            bolus(t0 - 2 * hour, 3.0, BS.Type.NORMAL), bolus(t0 + hour, 4.0, BS.Type.NORMAL), bolus(t0 + 2 * hour, 0.4, BS.Type.SMB),
            bolus(t0 + 3 * hour, 0.7, BS.Type.PRIMING), bolus(t0 + 4 * hour, 8.0, BS.Type.NORMAL, valid = false)
        ).forEach { db.runTransactionSuspend(InsertOrUpdateBolusTransaction(it.toDb())) }
        listOf(CA(timestamp = t0 + hour, duration = 0L, amount = 45.0), CA(timestamp = t0 + 5 * hour, duration = 2 * hour, amount = 20.0, isValid = false))
            .forEach { db.runTransactionSuspend(InsertOrUpdateCarbsTransaction(it.toDb())) }
        val tempBasals = listOf(
            TB(timestamp = t0 + 6 * hour, type = TB.Type.NORMAL, isAbsolute = true, rate = 2.0, duration = 30 * minute),
            TB(timestamp = t0 + 7 * hour, type = TB.Type.NORMAL, isAbsolute = false, rate = 40.0, duration = 30 * minute),
            TB(timestamp = t0 + 8 * hour, type = TB.Type.EMULATED_PUMP_SUSPEND, isAbsolute = true, rate = 0.0, duration = 30 * minute, isValid = false)
        )
        db.runTransactionSuspend(SyncNsTemporaryBasalTransaction(tempBasals.map { it.toDb() }, false))
        val extended = listOf(
            EB(timestamp = t0 + 10 * hour, duration = hour, amount = 1.2),
            EB(timestamp = t0 + 12 * hour, duration = 30 * minute, amount = 0.5, isEmulatingTempBasal = true)
        )
        db.runTransactionSuspend(SyncNsExtendedBolusTransaction(extended.map { it.toDb() }, false))
        // Set a month ago and still running.
        db.runTransactionSuspend(InsertOrUpdateEffectiveProfileSwitchTransaction(effectiveProfile(t0 - 30 * day).toDb()))
        db.runTransactionSuspend(InsertOrUpdateProfileSwitchTransaction(profileSwitch(t0 - 30 * day).toDb()))
        db.runTransactionSuspend(
            SyncNsTemporaryTargetTransaction(listOf(TT(timestamp = t0 + 9 * hour, reason = TT.Reason.ACTIVITY, highTarget = 140.0, lowTarget = 140.0, duration = hour).toDb()))
        )
        db.runTransactionSuspend(InsertOrUpdateTherapyEventTransaction(TE(timestamp = t0 + 11 * hour, type = TE.Type.CANNULA_CHANGE, glucoseUnit = GlucoseUnit.MGDL).toDb()))
        db.runTransactionSuspend(InsertOrUpdateApsResultTransaction(apsResult(t0 + 2 * hour + 10_000L)))
        val suggestion = """{"timestamp":"${Instant.ofEpochMilli(t0 + 2 * hour + 10_000L)}","rate":1.4,"duration":30}"""
        db.insert(DS(timestamp = t0 + 2 * hour + 12_000L, suggested = suggestion, uploaderBattery = 80, isCharging = false).toDb())
        db.insert(
            DS(timestamp = t0 + 3 * hour, suggested = """{"timestamp":"${Instant.ofEpochMilli(t0 + 3 * hour)}","rate":0,"duration":60}""", uploaderBattery = 80, isCharging = false).toDb()
                .also { it.interfaceIDs.nightscoutId = "already-uploaded" }
        )
    }

    fun add(vararg transactions: Transaction<*>) = withRepository { db -> transactions.forEach { db.runTransactionSuspend(it) } }

    /**
     * Closing the repository leaves Room's connections open, and they go on touching the `-shm` file. So Room gets a
     * copy to work on, and nothing but the code under test ever has [file] open.
     */
    private fun withRepository(block: suspend (AppRepository) -> Unit) {
        val work = Files.createTempDirectory("aaps-fixture-").toFile()
        val copy = File(work, file.name)
        fun wal(database: File) = File(database.path + "-wal")
        try {
            if (file.exists()) file.copyTo(copy)
            if (wal(file).exists()) wal(file).copyTo(wal(copy))
            runBlocking { JvmAppDatabaseBuilder().provideAppRepository(copy.path).use { block(it) } }
            copy.copyTo(file, overwrite = true)
            wal(copy).copyTo(wal(file), overwrite = true)
        } finally {
            work.deleteRecursively()
        }
    }

    fun setUserVersion(version: Int) = sql("PRAGMA user_version = $version")

    fun sql(statement: String) = BundledSQLiteDriver().open(file.path).let { connection ->
        connection.execSQL(statement)
        connection.close()
    }

    fun apsResult(time: Long, minutes: Int = 30) = APSResult(
        timestamp = time, algorithm = APSResult.Algorithm.SMB, glucoseStatusJson = null, currentTempJson = null, iobDataJson = null,
        profileJson = Json.encodeToString(OapsProfile.serializer(), oapsProfile),
        mealDataJson = Json.encodeToString(MealData.serializer(), MealData(carbs = 45.0, mealCOB = 31.0)), autosensDataJson = null,
        resultJson = """{"algorithm":"SMB","runningDynamicIsf":false,"rate":1.4,"duration":$minutes,"units":0.4,"eventualBG":160.0,"COB":31.0,"IOB":2.2,"sensitivityRatio":1.1,"reason":"stored"}"""
    )

    private fun gv(time: Long, value: Double, valid: Boolean = true) =
        GV(timestamp = time, value = value, isValid = valid, raw = null, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.DEXCOM_G6)

    private fun bolus(time: Long, units: Double, type: BS.Type, valid: Boolean = true) = BS(timestamp = time, amount = units, type = type, isValid = valid, iCfg = insulin)

    private fun effectiveProfile(time: Long) = EPS(
        timestamp = time, basalBlocks = listOf(Block(day, 0.8)), isfBlocks = listOf(Block(day, 2.5)), icBlocks = listOf(Block(day, 9.0)), targetBlocks = listOf(TargetBlock(day, 5.0, 5.5)),
        glucoseUnit = GlucoseUnit.MMOL, originalProfileName = "P", originalCustomizedName = "P", originalTimeshift = 0L, originalPercentage = 100, originalDuration = 0L, originalEnd = 0L, iCfg = insulin
    )

    private fun profileSwitch(time: Long) = PS(
        timestamp = time, basalBlocks = listOf(Block(day, 0.8)), isfBlocks = listOf(Block(day, 2.5)), icBlocks = listOf(Block(day, 9.0)), targetBlocks = listOf(TargetBlock(day, 5.0, 5.5)),
        glucoseUnit = GlucoseUnit.MMOL, profileName = "P", timeshift = 0L, percentage = 100, duration = 0L, iCfg = insulin
    )
}
