package app.aaps.plus.home.graph

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.RatioGraphData
import app.aaps.core.interfaces.overview.graph.RunningModeGraphData
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.DevSlopeGraphData
import app.aaps.core.interfaces.overview.graph.BgiGraphData
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.ActivityGraphData
import app.aaps.core.interfaces.overview.graph.CobGraphData
import app.aaps.core.interfaces.overview.graph.IobGraphData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.TargetLineData
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import app.aaps.core.interfaces.overview.graph.VarSensGraphData
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.plus.home.HomeBooleanKey
import app.aaps.plus.home.HomeStringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeGraphViewModelTest : TestBase() {

    @Mock lateinit var cache: OverviewDataCache
    @Mock lateinit var loop: Loop
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var profileFunction: ProfileFunction
    @Mock lateinit var profileUtil: ProfileUtil
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var dateUtil: DateUtil

    private val lanes = MutableStateFlow("[]")
    private val now = 1_800_000_000_000L
    private fun hours(hours: Int) = now + T.hours(hours.toLong()).msecs()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        whenever(dateUtil.now()).thenReturn(now)
        whenever(cache.bgReadingsFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(cache.bucketedDataFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(cache.predictionsFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(cache.basalGraphFlow).thenReturn(MutableStateFlow(BasalGraphData(emptyList(), emptyList(), 0.0)))
        whenever(cache.runningModeGraphFlow).thenReturn(MutableStateFlow(RunningModeGraphData(emptyList())))
        whenever(cache.treatmentGraphFlow).thenReturn(MutableStateFlow(TreatmentGraphData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())))
        whenever(cache.iobGraphFlow).thenReturn(MutableStateFlow(IobGraphData(emptyList(), emptyList())))
        whenever(cache.cobGraphFlow).thenReturn(MutableStateFlow(CobGraphData(emptyList(), emptyList())))
        whenever(cache.targetLineFlow).thenReturn(MutableStateFlow(TargetLineData(emptyList())))
        whenever(cache.tempTargetFlow).thenReturn(MutableStateFlow(null))
        whenever(cache.profileFlow).thenReturn(MutableStateFlow(null))
        whenever(preferences.get(any<UnitDoubleKey>())).thenReturn(100.0)
        whenever(preferences.observe(any<UnitDoubleKey>())).thenReturn(MutableStateFlow(100.0))
        whenever(preferences.observe(HomeStringKey.GraphLanes)).thenReturn(lanes)
        whenever(preferences.observe(HomeBooleanKey.OtherForecasts)).thenReturn(MutableStateFlow(false))
        whenever(profileUtil.convertToMgdlDetect(any())).thenAnswer { it.arguments[0] }
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun profile(low: Double, high: Double) = mock<EffectiveProfile> {
        on { getTargetLowMgdl(any()) } doReturn low
        on { getTargetHighMgdl(any()) } doReturn high
    }

    @Test
    fun `the target band shows the range that applied at each time, also under a temporary target and before a profile switch`() = runBlocking<Unit> {
        val before = profile(90.0, 130.0)
        val today = profile(100.0, 110.0)
        val switch = mock<EPS> { on { timestamp } doReturn hours(-10) }
        whenever(persistenceLayer.getEffectiveProfileSwitchesFromTimeToTime(any(), any(), any())).thenReturn(listOf(switch))
        whenever(profileFunction.getProfile(any())).doAnswer { if (it.arguments[0] as Long >= hours(-10)) today else before }
        whenever(persistenceLayer.getTemporaryTargetsActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryTargetDataFromTime(any(), any())).thenReturn(
            listOf(TT(id = 1, timestamp = hours(-1), duration = T.hours(2).msecs(), reason = TT.Reason.ACTIVITY, lowTarget = 140.0, highTarget = 150.0))
        )
        val viewModel = HomeGraphViewModel(cache, loop, persistenceLayer, profileFunction, profileUtil, preferences, dateUtil)

        val target = viewModel.data.first { it != null && it.target.isNotEmpty() }!!.target
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()

        assertThat(target).containsExactly(
            TargetSpan(hours(-24), hours(-10), 90.0, 130.0),
            TargetSpan(hours(-10), hours(-1), 100.0, 110.0),
            TargetSpan(hours(-1), hours(1), 140.0, 150.0),
            TargetSpan(hours(1), hours(5), 100.0, 110.0)
        ).inOrder()
    }

    private suspend fun lanesOf(json: String): List<Lane> {
        whenever(cache.bgReadingsFlow).thenReturn(MutableStateFlow(listOf(BgDataPoint(now, 100.0, BgRange.IN_RANGE, BgType.REGULAR))))
        lanes.value = json
        val viewModel = HomeGraphViewModel(cache, loop, persistenceLayer, profileFunction, profileUtil, preferences, dateUtil)
        val result = viewModel.data.first { it != null }!!.lanes
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        return result
    }

    @Test
    fun `values have the sign and unit a user reads`() = runBlocking<Unit> {
        whenever(cache.ratioGraphFlow).thenReturn(MutableStateFlow(RatioGraphData(listOf(GraphDataPoint(now, 8.0)))))
        whenever(cache.bgiGraphFlow).thenReturn(MutableStateFlow(BgiGraphData(listOf(GraphDataPoint(now, 4.0)), emptyList())))
        whenever(cache.activityGraphFlow).thenReturn(MutableStateFlow(ActivityGraphData(listOf(GraphDataPoint(now, 0.02)), emptyList())))
        val values = lanesOf("""["sensitivity","insulin_effect","activity"]""").map { it.at(now)!!.value }
        // A ratio of 1.08; insulin that works lowers glucose; 0.02 U a minute.
        assertThat(values).containsExactly(108.0, -4.0, 1.2).inOrder()
    }

    @Test
    fun `an error trend that could not be worked out is not known`() = runBlocking<Unit> {
        whenever(cache.devSlopeGraphFlow).thenReturn(MutableStateFlow(DevSlopeGraphData(dsMax = listOf(GraphDataPoint(now, 0.0)), dsMin = listOf(GraphDataPoint(now, 999.0)))))
        assertThat(lanesOf("""["deviation_slope"]""").single()).isEqualTo(Lane(LaneKind.DEVIATION_SLOPE, emptyList()))
    }

    @Test
    fun `a low ISF is not taken for mmol, and none is shown while the loop does not change it`() = runBlocking<Unit> {
        whenever(cache.varSensGraphFlow).thenReturn(MutableStateFlow(VarSensGraphData(emptyList())))
        whenever(persistenceLayer.getVariableSensitivities(any(), any()))
            .thenReturn(listOf(PersistenceLayer.VariableSensitivity(now - 300_000, 0.0), PersistenceLayer.VariableSensitivity(now, 30.0)))
        assertThat(lanesOf("""["isf"]""").single().runs).containsExactly(listOf(GraphPoint(now, 30.0)))
    }
}
