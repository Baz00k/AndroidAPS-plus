package app.aaps.plus.closedloop

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.plus.closedloop.core.model.HovorkaPersonalization
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal class HovorkaMpcPluginTest : TestBaseWithProfile() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var bgQualityCheck: BgQualityCheck

    private lateinit var plugin: HovorkaMpcPlugin

    @BeforeEach
    fun prepare() {
        whenever(config.APS).thenReturn(true)
        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(5.0)
        whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(10.0)
        whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(10.0)
        whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(10.0)
        whenever(bgQualityCheck.state).thenReturn(BgQualityCheck.State.FIVE_MIN_DATA)
        plugin = HovorkaMpcPlugin(
            aapsLogger = aapsLogger,
            rh = baseText,
            preferences = preferences,
            notificationManager = notificationManager,
            config = config,
            hardLimits = hardLimits,
            glucoseStatusCalculator = glucoseStatusCalculatorSMB,
            constraintsChecker = constraintsChecker,
            profileFunction = profileFunction,
            activePlugin = activePlugin,
            iobCobCalculator = iobCobCalculator,
            dateUtil = dateUtil,
            processedTbrEbData = processedTbrEbData,
            persistenceLayer = persistenceLayer,
            bgQualityCheck = bgQualityCheck,
            rxBus = rxBus,
            apsResultProvider = apsResultProvider,
            ch = ch,
            historyReader = AapsHistoryReader(persistenceLayer)
        )
    }

    private fun build(dev: Boolean, engineering: Boolean) {
        whenever(config.isDev()).thenReturn(dev)
        whenever(config.isEngineeringMode()).thenReturn(engineering)
    }

    private suspend fun select() {
        build(dev = true, engineering = true)
        plugin.setPluginEnabled(PluginType.APS, true)?.join()
        assertThat(plugin.isEnabled()).isTrue()
    }

    @Test
    fun `only an engineering dev build can select it`() = runTest {
        select()
        assertThat(plugin.enforcedState()).isNull()
        listOf(false to false, true to false, false to true).forEach { (dev, engineering) ->
            build(dev, engineering)
            assertThat(plugin.enforcedState()).isEqualTo(EnforcedState.Disabled)
            assertThat(plugin.isEnabled()).isFalse()
        }
    }

    @Test
    fun `a build without an APS does not list it`() {
        build(dev = true, engineering = true)
        assertThat(plugin.showInList()).isTrue()
        whenever(config.APS).thenReturn(false)
        assertThat(plugin.showInList()).isFalse()
    }

    @Test
    fun `it never becomes the APS by default`() {
        assertThat(plugin.isDefault()).isFalse()
    }

    @Test
    fun `its settings are known to a settings export`() {
        val registered = argumentCaptor<List<NonPreferenceKey>> { verify(preferences).registerPreferences(capture()) }.firstValue
        assertThat(registered.map { it.key })
            .containsExactly("closedloop_body_weight", "closedloop_total_daily_dose", "closedloop_unannounced_meals", "closedloop_diagnostics")
        assertThat(registered.all { it.exportable }).isTrue()
    }

    /** A lower dose assumes a more sensitive person, so it is the cautious side. */
    @Test
    fun `a daily dose that is not set falls to the lowest the profile allows`() {
        fun bounded(tdd: Double) = HovorkaPersonalization.boundTdd(tdd, scheduledBasalUph = 1.0, carbRatioGPerU = 10.0, isfMgdlPerU = 45.0).first
        assertThat(bounded(ClosedLoopDoubleKey.TotalDailyDose.defaultValue)).isEqualTo(20.0)
    }

    @Test
    fun `an early return leaves no earlier result to enact again`() = runTest {
        select()
        whenever(profileFunction.getProfile()).thenReturn(null)
        listOf(false, true).forEach { fallback ->
            plugin.lastAPSResult = apsResultProvider().with(RT(algorithm = APSResult.Algorithm.HOVORKA_MPC, runningDynamicIsf = false, rate = 3.0, duration = 30, units = 1.0))
            plugin.invoke("test", fallback)
            assertThat(plugin.lastAPSResult).isNull()
        }
    }

    @Test
    fun `insulin on board is limited by the setting and by the hard limit`() = runTest {
        select()
        suspend fun allowed() = plugin.applyMaxIOBConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger)).value()
        assertThat(allowed()).isEqualTo(5.0)
        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(1000.0)
        assertThat(allowed()).isEqualTo(hardLimits.maxIobSMB())
        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(0.0)
        assertThat(allowed()).isEqualTo(0.0)
    }

    // The profile runs 1 U/h all day.
    @Test
    fun `the basal rate is limited by the lowest of the three settings`() = runTest {
        select()
        fun allowed() = plugin.applyBasalConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger), effectiveProfile).value()
        assertThat(allowed()).isEqualTo(10.0)
        whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(4.0)
        assertThat(allowed()).isEqualTo(4.0)
        whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(3.0)
        assertThat(allowed()).isEqualTo(3.0)
        whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(2.0)
        assertThat(allowed()).isEqualTo(2.0)
        whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(0.5)
        assertThat(allowed()).isEqualTo(1.0)
    }

    @Test
    fun `the shared SMB switch turns automatic boluses off`() = runTest {
        suspend fun allowed(before: Boolean) = plugin.isSMBModeEnabled(ConstraintObject(before, aapsLogger)).value()
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(true)
        assertThat(allowed(before = true)).isTrue()
        assertThat(allowed(before = false)).isFalse()
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(false)
        assertThat(allowed(before = true)).isFalse()
    }

    @Test
    fun `non-finite or invalid preferences fail closed in max iob and basal constraints`() = runTest {
        select()
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0)) {
            whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(bad)
            assertThat(plugin.applyMaxIOBConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger)).value()).isEqualTo(0.0)
        }
        whenever(preferences.get(DoubleKey.ApsSmbMaxIob)).thenReturn(5.0)

        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -2.0)) {
            whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(bad)
            assertThat(plugin.applyBasalConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger), effectiveProfile).value()).isEqualTo(0.0)
            whenever(preferences.get(DoubleKey.ApsMaxBasal)).thenReturn(10.0)

            whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(bad)
            assertThat(plugin.applyBasalConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger), effectiveProfile).value()).isEqualTo(0.0)
            whenever(preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)).thenReturn(10.0)

            whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(bad)
            assertThat(plugin.applyBasalConstraints(ConstraintObject(Double.MAX_VALUE, aapsLogger), effectiveProfile).value()).isEqualTo(0.0)
            whenever(preferences.get(DoubleKey.ApsMaxDailyMultiplier)).thenReturn(10.0)
        }
    }

    @Test
    fun `advanced settings expose max smb basal minutes`() {
        val advanced = plugin.getPreferenceScreenContent().items
            .filterIsInstance<app.aaps.core.ui.compose.preference.PreferenceSubScreenDef>()
            .single { it.key == "closedloop_advanced" }
        assertThat(advanced.items).contains(app.aaps.core.keys.IntKey.ApsMaxMinutesOfBasalToLimitSmb)
    }
}
