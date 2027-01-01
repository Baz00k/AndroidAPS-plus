package app.aaps.plus.closedloop

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import app.aaps.AapsInstrumentedTest
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.configuration.ExternalOptions
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.objects.aps.IsfForCarbs
import app.aaps.core.objects.extensions.singleBlock
import app.aaps.core.objects.extensions.singleTargetBlock
import app.aaps.database.DATABASE_VERSION
import app.aaps.database.di.DatabaseBindings
import app.aaps.database.di.DatabaseConfig
import app.aaps.database.persistence.converters.toDb
import app.aaps.database.transactions.CgmSourceTransaction
import app.aaps.database.transactions.InsertOrUpdateApsResultTransaction
import app.aaps.database.transactions.InsertOrUpdateBolusTransaction
import app.aaps.database.transactions.SyncNsTemporaryBasalTransaction
import app.aaps.di.EmulatedOptions
import app.aaps.di.newRxHelper
import app.aaps.di.testGraphs
import app.aaps.helpers.RxHelper
import app.aaps.implementation.profile.ProfileFunctionImpl
import app.aaps.plugins.aps.openAPSSMB.OpenAPSSMBPlugin
import app.aaps.plus.closedloop.rollback.HovorkaDatabaseRollback
import app.aaps.plus.closedloop.rollback.RollbackConstants
import app.aaps.plus.closedloop.shadow.HovorkaMpcShadowPlugin
import app.aaps.plus.closedloop.shadow.ShadowLogRecord
import app.aaps.plus.closedloop.shadow.ShadowLogStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.aaps.database.entities.APSResult as DbApsResult

@RunWith(AndroidJUnit4::class)
class HovorkaMpcShadowAndRollbackTest : AapsInstrumentedTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val loop get() = testGraphs.loop
    private val profileFunction get() = testGraphs.profileFunction
    private val profileRepository get() = testGraphs.profileRepository
    private val dateUtil get() = testGraphs.dateUtil
    private val persistenceLayer get() = testGraphs.persistenceLayer
    private val pumpSync get() = testGraphs.pumpSync
    private val iobCobCalculator get() = testGraphs.iobCobCalculator
    private val objectivesPlugin get() = testGraphs.objectivesPlugin
    private val preferences get() = testGraphs.preferences
    private val activePlugin get() = testGraphs.activePlugin

    private lateinit var rxHelper: RxHelper
    private lateinit var openApsSmbPlugin: OpenAPSSMBPlugin
    private lateinit var hovorkaPlugin: HovorkaMpcPlugin
    private lateinit var shadowPlugin: HovorkaMpcShadowPlugin

    private val defaultShadowDir get() = ShadowLogStore.defaultDir(context.filesDir)
    private val rollbackTestDbName = "stage6-rollback-test.db"

    @Before
    fun setUpTest() {
        EmulatedOptions.enabled = setOf(ExternalOptions.ENGINEERING_MODE)
        rxHelper = newRxHelper()
        WorkManager.getInstance(context).cancelAllWork()
        iobCobCalculator.clearCache()
        runBlocking { persistenceLayer.clearDatabases() }
        (profileFunction as ProfileFunctionImpl).cache.clear()
        loop.lastRun = null

        runBlocking { objectivesPlugin.onStart() }
        objectivesPlugin.objectives.forEach {
            it.startedOn = 1L
            it.accomplishedOn = 1L
        }

        preferences.put(BooleanKey.GeneralSimpleMode, false)
        preferences.put(StringKey.GeneralUnits, "mg/dl")
        preferences.put(DoubleKey.ApsSmbMaxIob, 7.0)
        preferences.put(DoubleKey.ApsMaxBasal, 5.0)
        preferences.put(DoubleKey.ApsMaxCurrentBasalMultiplier, 5.0)
        preferences.put(DoubleKey.ApsMaxDailyMultiplier, 5.0)
        preferences.put(DoubleKey.SafetyMaxBolus, 5.0)
        preferences.put(BooleanKey.ApsUseSmb, true)
        preferences.put(IntKey.ApsMaxSmbFrequency, 3)
        preferences.put(ClosedLoopDoubleKey.BodyWeight, 70.0)
        preferences.put(ClosedLoopDoubleKey.TotalDailyDose, 0.0)
        preferences.put(ClosedLoopBooleanKey.UnannouncedMeals, false)
        preferences.put(ClosedLoopBooleanKey.Diagnostics, true)

        openApsSmbPlugin = activePlugin.getSpecificPluginsListByInterface(OpenAPSSMBPlugin::class).single() as OpenAPSSMBPlugin
        hovorkaPlugin = activePlugin.getSpecificPluginsListByInterface(HovorkaMpcPlugin::class).single() as HovorkaMpcPlugin
        shadowPlugin = activePlugin.getSpecificPluginsListByInterface(HovorkaMpcShadowPlugin::class).single() as HovorkaMpcShadowPlugin

        defaultShadowDir.deleteRecursively()
        deleteRollbackTestDb()

        configBuilder.performPluginSwitch(openApsSmbPlugin, true, PluginType.APS)
        assertThat(rxHelper.waitUntil("OpenAPSSMBPlugin active") {
            activePlugin.activeAPS === openApsSmbPlugin && openApsSmbPlugin.isEnabled()
        }).isTrue()

        shadowPlugin.beforeStepHook = null
        shadowPlugin.shadowTimeoutMs = HovorkaMpcShadowPlugin.DEFAULT_SHADOW_TIMEOUT_MS
        shadowPlugin.dbFileOverride = null
        shadowPlugin.exportDirOverride = null
        shadowPlugin.logStoreOverride = null

        seedAndActivateProfile()
        runBlocking { setRunningMode(RM.Mode.DISABLED_LOOP) }
        seedPriorHistoryAnchor()
        seedHyperglycaemicCgm()
        loop.lastRun = null
    }

    @After
    fun tearDown() {
        runBlocking { shadowPlugin.onStop() }
        shadowPlugin.beforeStepHook = null
        shadowPlugin.shadowTimeoutMs = HovorkaMpcShadowPlugin.DEFAULT_SHADOW_TIMEOUT_MS
        shadowPlugin.dbFileOverride = null
        shadowPlugin.exportDirOverride = null
        shadowPlugin.logStoreOverride = null
        configBuilder.performPluginSwitch(shadowPlugin, false, PluginType.GENERAL)
        defaultShadowDir.deleteRecursively()
        deleteRollbackTestDb()
        rxHelper.clear()
        loop.lastRun = null
        EmulatedOptions.enabled = emptySet()
        objectivesPlugin.objectives.forEach {
            it.startedOn = 0L
            it.accomplishedOn = 0L
        }
        (profileFunction as ProfileFunctionImpl).cache.clear()
        runBlocking { persistenceLayer.clearDatabases() }
    }

    @Test
    fun outOfBandShadow_logsPairedRecords_enforcesHardIsolation_andSurvivesTimeoutAndException() = runBlocking {
        configBuilder.performPluginSwitch(shadowPlugin, true, PluginType.GENERAL)
        assertThat(rxHelper.waitUntil("HovorkaMpcShadowPlugin enabled") {
            shadowPlugin.isEnabled() && shadowPlugin.uiState.value.isActive
        }).isTrue()
        assertThat(rxHelper.waitUntil("autosens data ready for OpenAPSSMB", maxSeconds = 45) {
            runBlocking { iobCobCalculator.getLastAutosensDataWithWaitForCalculationFinish("stage6-test") } != null
        }).isTrue()

        setRunningMode(RM.Mode.CLOSED_LOOP)
        val startMs = dateUtil.now()
        val initialCycles = shadowPlugin.uiState.value.cyclesLogged

        // 1. Live Oref1 cycle with normal shadow evaluation.
        loop.invoke("stage6-shadow-normal", allowNotification = false)
        val lastRun = checkNotNull(loop.lastRun) { "Live Oref1 produced no lastRun (openApsSmbPlugin.lastAPSResult=${openApsSmbPlugin.lastAPSResult})" }
        val liveRequest = checkNotNull(lastRun.request) { "Live Oref1 lastRun had no request" }
        assertThat(rxHelper.waitUntil("first shadow cycle logged", maxSeconds = 15) {
            shadowPlugin.uiState.value.cyclesLogged >= initialCycles + 1L
        }).isTrue()
        shadowPlugin.awaitLastCycle()

        assertThat(liveRequest.algorithm).isEqualTo(APSResult.Algorithm.SMB)
        assertThat(hovorkaPlugin.lastAPSResult).isNull()

        // Assert zero HOVORKA_MPC rows in Room apsResults, and live SMB row stored.
        val storedResults = persistenceLayer.getApsResults(startMs - 60_000L, dateUtil.now() + 60_000L)
        assertThat(storedResults.any { it.algorithm == APSResult.Algorithm.SMB }).isTrue()
        assertThat(storedResults.none { it.algorithm == APSResult.Algorithm.HOVORKA_MPC }).isTrue()

        // Assert zero extra pump commands enqueued by shadow: VirtualPump bolus count matches live SMB alone.
        val deliveredBolusesAfter1 = persistenceLayer.getBolusesFromTime(startMs - 5_000L, ascending = true)
            .filter { it.isValid && it.amount > 0.0 }
        val expectedLiveBoluses = if (lastRun.smbSetByPump?.enacted == true) 1 else 0
        assertThat(deliveredBolusesAfter1).hasSize(expectedLiveBoluses)

        // Assert IsfForCarbs remains untouched on profile ISF.
        val profile = checkNotNull(profileFunction.getProfile())
        val isfForCarbs = IsfForCarbs.load(persistenceLayer, startMs - 3_600_000L, dateUtil.now() + 60_000L)
        assertThat(isfForCarbs.isfMgdl(profile, dateUtil.now())).isWithin(1e-6).of(ISF_MGDL)

        // 2. Simulated shadow timeout must NOT block or degrade live Oref1.
        shadowPlugin.shadowTimeoutMs = 40L
        shadowPlugin.beforeStepHook = { delay(500L) }
        val beforeTimeoutCycles = shadowPlugin.uiState.value.cyclesLogged
        loop.invoke("stage6-shadow-timeout", allowNotification = false)
        assertThat(loop.lastRun?.request?.algorithm).isEqualTo(APSResult.Algorithm.SMB)
        assertThat(rxHelper.waitUntil("timeout shadow cycle logged", maxSeconds = 15) {
            shadowPlugin.uiState.value.cyclesLogged >= beforeTimeoutCycles + 1L
        }).isTrue()
        shadowPlugin.awaitLastCycle()
        assertThat(shadowPlugin.uiState.value.timeoutCount).isAtLeast(1L)
        assertThat(shadowPlugin.uiState.value.lastCycle?.shadowTimedOut).isTrue()

        // 3. Simulated shadow exception must NOT crash or affect live Oref1.
        shadowPlugin.shadowTimeoutMs = HovorkaMpcShadowPlugin.DEFAULT_SHADOW_TIMEOUT_MS
        shadowPlugin.beforeStepHook = { throw IllegalStateException("stage6-injected-fault") }
        val beforeErrorCycles = shadowPlugin.uiState.value.cyclesLogged
        loop.invoke("stage6-shadow-exception", allowNotification = false)
        assertThat(loop.lastRun?.request?.algorithm).isEqualTo(APSResult.Algorithm.SMB)
        assertThat(rxHelper.waitUntil("exception shadow cycle logged", maxSeconds = 15) {
            shadowPlugin.uiState.value.cyclesLogged >= beforeErrorCycles + 1L
        }).isTrue()
        shadowPlugin.awaitLastCycle()
        assertThat(shadowPlugin.uiState.value.errorCount).isAtLeast(1L)
        assertThat(shadowPlugin.uiState.value.lastCycle?.shadowError).isEqualTo("stage6-injected-fault")

        // Verify written daily NDJSON files conform strictly to aapsplus-shadow-v1.
        val shadowFiles = defaultShadowDir.listFiles()?.filter { it.isFile && it.name.startsWith("shadow-") && it.name.endsWith(".ndjson") }.orEmpty()
        assertThat(shadowFiles).isNotEmpty()
        val decoded = shadowFiles.flatMap { file ->
            file.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .map { line -> Json.decodeFromString(ShadowLogRecord.serializer(), line) }
        }
        assertThat(decoded.size).isAtLeast(3)
        decoded.forEach { record ->
            assertThat(record.schemaVersion).isEqualTo(ShadowLogRecord.SCHEMA)
            assertThat(record.live.algorithm).isEqualTo("SMB")
            assertThat(record.shadow.algorithm).isEqualTo("HOVORKA_MPC")
            assertThat((record.live.rateUph == null) == (record.live.durationMinutes == null)).isTrue()
            assertThat((record.shadow.rateUph == null) == (record.shadow.durationMinutes == null)).isTrue()
        }
        assertThat(decoded.any { it.shadow.valid && !it.shadow.timedOut && it.shadow.error == null }).isTrue()
        assertThat(decoded.any { it.shadow.timedOut && !it.shadow.valid }).isTrue()
        assertThat(decoded.any { it.shadow.error == "stage6-injected-fault" && !it.shadow.valid }).isTrue()

        // Confirm still zero HOVORKA_MPC rows in Room after all 3 cycles.
        val finalStored = persistenceLayer.getApsResults(startMs - 60_000L, dateUtil.now() + 60_000L)
        assertThat(finalStored.none { it.algorithm == APSResult.Algorithm.HOVORKA_MPC }).isTrue()
    }

    @Test
    fun realRoomSqliteDatabaseRollback_exportsAndPurgesHovorkaRows_preservingSmbAndTherapyData() = runBlocking {
        assertThat(DATABASE_VERSION).isEqualTo(36)
        val now = dateUtil.now()
        val exportDir = File(context.cacheDir, "stage6-rollback-exports").apply {
            deleteRecursively()
            mkdirs()
        }
        val dbFile = context.getDatabasePath(rollbackTestDbName)

        // Build a real file-backed Room database on Compat_API33 and keep it OPEN (WAL mode) during rollback!
        val repo = DatabaseBindings.appRepository(
            context = context,
            config = DatabaseConfig(inMemory = false, fileName = rollbackTestDbName)
        )
        fun dbAps(timestamp: Long, algorithm: DbApsResult.Algorithm, resultJson: String) = DbApsResult(
            timestamp = timestamp,
            utcOffset = 0L,
            algorithm = algorithm,
            glucoseStatusJson = null,
            currentTempJson = null,
            iobDataJson = null,
            profileJson = null,
            autosensDataJson = null,
            mealDataJson = null,
            resultJson = resultJson
        )
        try {
            repo.runTransactionSuspend(
                InsertOrUpdateApsResultTransaction(
                    dbAps(
                        timestamp = now - 15 * 60_000L,
                        algorithm = DbApsResult.Algorithm.SMB,
                        resultJson = """{"algorithm":"SMB","rate":1.2,"duration":30}"""
                    )
                )
            )
            // Insert a HOVORKA_MPC row and update it in place by ID so Room writes a real versioned referenceId FK chain.
            val sharedHovorkaTs = now - 10 * 60_000L
            repo.runTransactionSuspend(
                InsertOrUpdateApsResultTransaction(
                    dbAps(
                        timestamp = sharedHovorkaTs,
                        algorithm = DbApsResult.Algorithm.HOVORKA_MPC,
                        resultJson = """{"algorithm":"HOVORKA_MPC","rate":1.8,"duration":30}"""
                    )
                )
            )
            val insertedHovorka = repo.getApsResults(sharedHovorkaTs - 1_000L, sharedHovorkaTs + 1_000L)
                .single { it.algorithm == DbApsResult.Algorithm.HOVORKA_MPC }
            repo.runTransactionSuspend(
                InsertOrUpdateApsResultTransaction(
                    insertedHovorka.copy(
                        resultJson = """{"algorithm":"HOVORKA_MPC","rate":2.1,"duration":30,"units":0.25}"""
                    )
                )
            )
            repo.runTransactionSuspend(
                InsertOrUpdateBolusTransaction(
                    BS(
                        timestamp = now - 12 * 60_000L,
                        amount = 2.5,
                        type = BS.Type.NORMAL,
                        notes = "Stage 6 rollback test bolus",
                        iCfg = ICfg("Rapid", insulinEndTime = 5 * 3600 * 1000L, insulinPeakTime = 55 * 60 * 1000L)
                    ).toDb()
                )
            )
            repo.runTransactionSuspend(
                SyncNsTemporaryBasalTransaction(
                    listOf(
                        TB(
                            timestamp = now - 14 * 60_000L,
                            utcOffset = 0L,
                            type = TB.Type.NORMAL,
                            isAbsolute = true,
                            rate = 1.4,
                            duration = 30 * 60_000L
                        ).toDb()
                    ),
                    nsClientMode = false
                )
            )
            repo.runTransactionSuspend(
                CgmSourceTransaction(
                    listOf(
                        GV(
                            timestamp = now - 6 * 60_000L,
                            value = 152.0,
                            raw = 152.0,
                            noise = null,
                            trendArrow = TrendArrow.FLAT,
                            sourceSensor = SourceSensor.RANDOM
                        ).toDb()
                    ),
                    emptyList(),
                    null
                )
            )

            assertThat(dbFile.isFile).isTrue()

            // Verify PRAGMA user_version == 36 and stock AAPS enum set rejects pre-rollback DB while Room is still open.
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
                assertThat(sqlite.version).isEqualTo(36)
            }

            val rollback = HovorkaDatabaseRollback()
            val preInspection = rollback.inspect(dbFile)
            assertThat(preInspection.hovorkaRowCount).isEqualTo(2L)
            assertThat(preInspection.totalApsResultRows).isEqualTo(3L)
            assertThat(preInspection.distinctAlgorithms).containsExactly("SMB", "HOVORKA_MPC")
            assertThat(preInspection.stockCompatible).isFalse()
            assertThat(preInspection.distinctAlgorithms.all { it in RollbackConstants.STOCK_AAPS_ALGORITHMS }).isFalse()

            // Execute rollback via HovorkaMpcShadowPlugin while Room AppRepository remains OPEN in WAL mode.
            shadowPlugin.dbFileOverride = dbFile
            shadowPlugin.exportDirOverride = exportDir
            val report = shadowPlugin.purgeHovorkaDatabaseRows()

            assertThat(report.purgedRowCount).isEqualTo(2L)
            assertThat(report.remainingRowsCount).isEqualTo(1L)
            assertThat(report.remainingAlgorithms).containsExactly("SMB")
            assertThat(report.stockCompatible).isTrue()

            val backupFile = checkNotNull(report.exportedFile) { "Rollback produced no backup NDJSON file" }
            assertThat(backupFile.isFile).isTrue()
            val backupObjects = backupFile.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .map { Json.parseToJsonElement(it).jsonObject }
            assertThat(backupObjects).hasSize(2)
            backupObjects.forEach { obj ->
                assertThat(obj.getValue("algorithm").jsonPrimitive.content).isEqualTo("HOVORKA_MPC")
            }
            // Confirm a genuine versioned referenceId foreign-key chain existed and was exported & purged cleanly.
            assertThat(backupObjects.any { it["referenceId"] != null && it["referenceId"]!!.toString() != "null" }).isTrue()

            // Verify post-rollback inspection and stock enum decoding while Room is still open.
            val postInspection = rollback.inspect(dbFile)
            assertThat(postInspection.hovorkaRowCount).isEqualTo(0L)
            assertThat(postInspection.totalApsResultRows).isEqualTo(1L)
            assertThat(postInspection.distinctAlgorithms).containsExactly("SMB")
            assertThat(postInspection.stockCompatible).isTrue()
            assertThat(postInspection.distinctAlgorithms.all { it in RollbackConstants.STOCK_AAPS_ALGORITHMS }).isTrue()

            // Verify still-open Room AppRepository sees the purged apsResults and intact SMB + therapy rows.
            assertThat(repo.getApsResults(now - 3_600_000L, now + 60_000L).map { it.algorithm })
                .containsExactly(DbApsResult.Algorithm.SMB)
        } finally {
            repo.close()
        }

        // Re-open the rolled-back SQLite file with a fresh Room AppRepository and verify SMB + all therapy rows survive intact.
        val reopened = DatabaseBindings.appRepository(
            context = context,
            config = DatabaseConfig(inMemory = false, fileName = rollbackTestDbName)
        )
        try {
            val remainingAps = reopened.getApsResults(now - 3_600_000L, now + 60_000L)
            assertThat(remainingAps).hasSize(1)
            assertThat(remainingAps.single().algorithm).isEqualTo(DbApsResult.Algorithm.SMB)

            val boluses = reopened.getBolusesDataFromTime(now - 3_600_000L, ascending = true)
            assertThat(boluses).hasSize(1)
            assertThat(boluses.single().amount).isWithin(1e-6).of(2.5)

            val tempBasals = reopened.getTemporaryBasalsStartingFromTime(now - 3_600_000L, ascending = true)
            assertThat(tempBasals).hasSize(1)
            assertThat(tempBasals.single().rate).isWithin(1e-6).of(1.4)

            val glucoseValues = reopened.compatGetBgReadingsDataFromTime(now - 3_600_000L, ascending = true)
            assertThat(glucoseValues).hasSize(1)
            assertThat(glucoseValues.single().value).isWithin(1e-6).of(152.0)
        } finally {
            reopened.close()
            exportDir.deleteRecursively()
        }
    }

    private fun deleteRollbackTestDb() {
        val db = context.getDatabasePath(rollbackTestDbName)
        db.delete()
        File("${db.path}-wal").delete()
        File("${db.path}-shm").delete()
    }

    private fun seedAndActivateProfile() {
        runBlocking {
            val draft = profileRepository.newDraft().copy(
                mgdl = true,
                ic = singleBlock(10.0),
                isf = singleBlock(ISF_MGDL),
                basal = singleBlock(BASAL_RATE),
                target = singleTargetBlock(100.0, 110.0)
            )
            profileRepository.add(draft).getOrThrow()
            assertThat(rxHelper.waitUntil("profile store published") { profileRepository.profile.value != null }).isTrue()
            val store = checkNotNull(profileRepository.profile.value)
            val created = profileFunction.createProfileSwitch(
                profileStore = store,
                profileName = draft.name,
                durationInMinutes = 0,
                percentage = 100,
                timeShiftInHours = 0,
                timestamp = dateUtil.now() - 8 * 3_600_000L,
                action = Action.PROFILE_SWITCH,
                source = Sources.ProfileSwitchDialog,
                note = "Stage 6 shadow test",
                listValues = emptyList(),
                iCfg = ICfg("Rapid", insulinEndTime = 5 * 3600 * 1000L, insulinPeakTime = 55 * 60 * 1000L)
            )
            assertThat(created).isNotNull()
            assertThat(rxHelper.waitUntil("profile active") { runBlocking { profileFunction.getProfile() } != null }).isTrue()
            assertThat(rxHelper.waitUntil("virtual pump profile set") { runBlocking { pumpSync.expectedPumpState() }.profile != null }).isTrue()
            // Anchor an EffectiveProfileSwitch 8h in the past so Oref1 autosens has a valid profile across all seeded CGM buckets.
            val activeEps = checkNotNull(persistenceLayer.getEffectiveProfileSwitchActiveAt(dateUtil.now()))
            persistenceLayer.insertOrUpdateEffectiveProfileSwitch(
                activeEps.copy(id = 0L, timestamp = dateUtil.now() - 8 * 3_600_000L)
            )
            (profileFunction as ProfileFunctionImpl).cache.clear()
        }
    }

    private fun seedPriorHistoryAnchor() {
        runBlocking {
            val anchorTime = dateUtil.now() - 8 * 3_600_000L
            persistenceLayer.syncNsTemporaryBasals(
                listOf(
                    TB(
                        timestamp = anchorTime,
                        utcOffset = 0L,
                        type = TB.Type.NORMAL,
                        isAbsolute = true,
                        rate = BASAL_RATE,
                        duration = 5 * 60_000L
                    )
                ),
                doLog = false
            )
        }
    }

    private fun seedHyperglycaemicCgm() {
        runBlocking {
            val now = dateUtil.now()
            val newestTime = now - 3 * 60_000L
            val baselineReadings = (17 downTo 6).map { i ->
                GV(
                    timestamp = newestTime - i * 5 * 60_000L,
                    value = 150.0,
                    raw = 0.0,
                    noise = null,
                    trendArrow = TrendArrow.FLAT,
                    sourceSensor = SourceSensor.RANDOM
                )
            }
            val readings = baselineReadings + listOf(
                GV(timestamp = now - 28 * 60_000L, value = 165.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 23 * 60_000L, value = 175.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 18 * 60_000L, value = 188.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 13 * 60_000L, value = 200.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 8 * 60_000L, value = 212.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = newestTime, value = 225.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM)
            )
            loop.lastBgTriggeredRun = newestTime
            assertThat(persistenceLayer.insertCgmSourceData(Sources.Random, readings, emptyList(), null).inserted).hasSize(readings.size)
            assertThat(
                rxHelper.waitUntil("bucketed glucose available", maxSeconds = 45) {
                    openApsSmbPlugin.getGlucoseStatusData(allowOldData = false) != null
                }
            ).isTrue()
            loop.invoke("stage6-setup-drain", allowNotification = false)
            loop.lastBgTriggeredRun = maxOf(loop.lastBgTriggeredRun, dateUtil.now())
        }
    }

    private suspend fun setRunningMode(mode: RM.Mode) {
        persistenceLayer.insertOrUpdateRunningMode(
            runningMode = RM(timestamp = dateUtil.now(), mode = mode, autoForced = false, duration = 0),
            action = Action.CLOSED_LOOP_MODE,
            source = Sources.Aaps,
            listValues = emptyList()
        )
    }

    private companion object {

        const val BASAL_RATE = 1.0
        const val ISF_MGDL = 45.0
    }
}
