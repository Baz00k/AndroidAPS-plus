package app.aaps.plus.closedloop

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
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
import app.aaps.core.objects.aps.IsfForCarbs
import app.aaps.core.objects.extensions.singleBlock
import app.aaps.core.objects.extensions.singleTargetBlock
import app.aaps.di.EmulatedOptions
import app.aaps.di.newRxHelper
import app.aaps.di.testGraphs
import app.aaps.helpers.RxHelper
import app.aaps.implementation.profile.ProfileFunctionImpl
import app.aaps.AapsInstrumentedTest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HovorkaMpcVirtualPumpTest : AapsInstrumentedTest() {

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
    private lateinit var hovorkaPlugin: HovorkaMpcPlugin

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
        preferences.put(app.aaps.core.keys.StringKey.GeneralUnits, "mg/dl")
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

        hovorkaPlugin = activePlugin.getSpecificPluginsListByInterface(HovorkaMpcPlugin::class).single() as HovorkaMpcPlugin
        configBuilder.performPluginSwitch(hovorkaPlugin, true, PluginType.APS)
        assertThat(rxHelper.waitUntil("HovorkaMpcPlugin active") {
            activePlugin.activeAPS === hovorkaPlugin && hovorkaPlugin.isEnabled()
        }).isTrue()

        seedAndActivateProfile()
        runBlocking { setRunningMode(RM.Mode.DISABLED_LOOP) }
        seedPriorHistoryAnchor()
        seedHyperglycaemicCgm()
        loop.lastRun = null
    }

    @After
    fun tearDown() {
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
    fun closedLoop_enactsTbrAndSmb_storesHovorkaMpc_andLeavesIsfForCarbsOnProfile() = runBlocking {
        setRunningMode(RM.Mode.CLOSED_LOOP)
        val startMs = dateUtil.now()

        loop.invoke("stage5-virtual-happy", allowNotification = false)

        val lastRun = checkNotNull(loop.lastRun) { "LoopPlugin produced no lastRun" }
        val request = checkNotNull(lastRun.request) { "LoopPlugin lastRun had no request" }
        assertThat(request.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(request.variableSens).isNull()
        assertThat(request.isTempBasalRequested).isTrue()
        assertThat(request.rate).isGreaterThan(BASAL_RATE)
        assertThat(request.smb).isGreaterThan(0.0)

        val tbrResult = checkNotNull(lastRun.tbrSetByPump) { "No TBR enact result" }
        assertThat(tbrResult.enacted || tbrResult.success).isTrue()
        val smbResult = checkNotNull(lastRun.smbSetByPump) { "No SMB enact result" }
        assertThat(smbResult.enacted).isTrue()

        val storedResult = persistenceLayer.getApsResultCloseTo(dateUtil.now())
        assertThat(storedResult).isNotNull()
        assertThat(storedResult!!.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(storedResult.variableSens).isNull()

        val activeTb = persistenceLayer.getTemporaryBasalActiveAt(dateUtil.now())
        assertThat(activeTb).isNotNull()
        val smbBoluses = persistenceLayer.getBolusesFromTime(startMs - 5_000L, ascending = true)
            .filter { it.isValid && it.amount > 0.0 }
        assertThat(smbBoluses).hasSize(1)

        val profile = checkNotNull(profileFunction.getProfile())
        val isfForCarbs = IsfForCarbs.load(persistenceLayer, startMs - 3_600_000L, dateUtil.now() + 60_000L)
        assertThat(isfForCarbs.averageMgdl(dateUtil.now())).isNull()
        assertThat(isfForCarbs.isfMgdl(profile, dateUtil.now())).isWithin(1e-6).of(ISF_MGDL)
    }

    @Test
    fun lgsMode_capsTbrAtBasal_andSuppressesSmb() = runBlocking {
        setRunningMode(RM.Mode.CLOSED_LOOP_LGS)
        val startMs = dateUtil.now()

        loop.invoke("stage5-virtual-lgs", allowNotification = false)

        val lastRun = checkNotNull(loop.lastRun) { "LoopPlugin produced no lastRun in LGS" }
        val request = checkNotNull(lastRun.request)
        assertThat(request.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(request.smb).isEqualTo(0.0)
        assertThat(lastRun.smbSetByPump).isNull()
        assertThat(request.rate).isAtMost(BASAL_RATE + 1e-6)
        val deliveredBoluses = persistenceLayer.getBolusesFromTime(startMs - 5_000L, ascending = true)
            .filter { it.isValid && it.amount > 0.0 }
        assertThat(deliveredBoluses).isEmpty()
    }

    @Test
    fun smbDisabled_suppressesSmb_whileEnactingElevatedTbr() = runBlocking {
        setRunningMode(RM.Mode.CLOSED_LOOP)
        preferences.put(BooleanKey.ApsUseSmb, false)
        val startMs = dateUtil.now()

        loop.invoke("stage5-virtual-no-smb", allowNotification = false)

        val lastRun = checkNotNull(loop.lastRun) { "LoopPlugin produced no lastRun with SMB off" }
        val request = checkNotNull(lastRun.request)
        assertThat(request.algorithm).isEqualTo(APSResult.Algorithm.HOVORKA_MPC)
        assertThat(request.smb).isEqualTo(0.0)
        assertThat(lastRun.smbSetByPump).isNull()
        assertThat(request.rate).isGreaterThan(BASAL_RATE)
        assertThat(lastRun.tbrSetByPump?.enacted).isTrue()
        val deliveredBoluses = persistenceLayer.getBolusesFromTime(startMs - 5_000L, ascending = true)
            .filter { it.isValid && it.amount > 0.0 }
        assertThat(deliveredBoluses).isEmpty()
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
                timestamp = dateUtil.now() - 10 * 60_000L,
                action = Action.PROFILE_SWITCH,
                source = Sources.ProfileSwitchDialog,
                note = "Stage 5 VirtualPump test",
                listValues = emptyList(),
                iCfg = ICfg("Rapid", insulinEndTime = 5 * 3600 * 1000L, insulinPeakTime = 55 * 60 * 1000L)
            )
            assertThat(created).isNotNull()
            assertThat(rxHelper.waitUntil("profile active") { runBlocking { profileFunction.getProfile() } != null }).isTrue()
            assertThat(rxHelper.waitUntil("virtual pump profile set") { runBlocking { pumpSync.expectedPumpState() }.profile != null }).isTrue()
        }
    }

    /** Neutral historical TBR 8 hours ago establishes prior history coverage past cold-start with zero IOB. */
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
            val readings = listOf(
                GV(timestamp = now - 28 * 60_000L, value = 165.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 23 * 60_000L, value = 175.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 18 * 60_000L, value = 188.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 13 * 60_000L, value = 200.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = now - 8 * 60_000L, value = 212.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM),
                GV(timestamp = newestTime, value = 225.0, raw = 0.0, noise = null, trendArrow = TrendArrow.SINGLE_UP, sourceSensor = SourceSensor.RANDOM)
            )
            // Mark seeded readings as already seen by PostCalculationRunner before bucketing completes.
            loop.lastBgTriggeredRun = newestTime
            assertThat(persistenceLayer.insertCgmSourceData(Sources.Random, readings, emptyList(), null).inserted).hasSize(readings.size)
            assertThat(
                rxHelper.waitUntil("bucketed glucose available", maxSeconds = 45) {
                    hovorkaPlugin.getGlucoseStatusData(allowOldData = false) != null
                }
            ).isTrue()
            // Drain any in-flight LoopPlugin invocation under DISABLED_LOOP before tests switch to CLOSED_LOOP.
            loop.invoke("stage5-setup-drain", allowNotification = false)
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
