package app.aaps.plus.home.graph

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.CobGraphData
import app.aaps.core.interfaces.overview.graph.IobGraphData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.TargetLineData
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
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
        whenever(cache.treatmentGraphFlow).thenReturn(MutableStateFlow(TreatmentGraphData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())))
        whenever(cache.iobGraphFlow).thenReturn(MutableStateFlow(IobGraphData(emptyList(), emptyList())))
        whenever(cache.cobGraphFlow).thenReturn(MutableStateFlow(CobGraphData(emptyList(), emptyList())))
        whenever(cache.targetLineFlow).thenReturn(MutableStateFlow(TargetLineData(emptyList())))
        whenever(cache.tempTargetFlow).thenReturn(MutableStateFlow(null))
        whenever(cache.profileFlow).thenReturn(MutableStateFlow(null))
        whenever(preferences.get(any<UnitDoubleKey>())).thenReturn(100.0)
        whenever(preferences.observe(any<UnitDoubleKey>())).thenReturn(MutableStateFlow(100.0))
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
}
