package app.aaps.plus.home.graph

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.CAL
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.overview.graph.ActivityGraphData
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.BgiGraphData
import app.aaps.core.interfaces.overview.graph.CobGraphData
import app.aaps.core.interfaces.overview.graph.DevSlopeGraphData
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.IobGraphData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.RatioGraphData
import app.aaps.core.interfaces.overview.graph.RunningModeGraphData
import app.aaps.core.interfaces.overview.graph.TargetLineData
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import app.aaps.core.interfaces.overview.graph.VarSensGraphData
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.plus.home.HomeBooleanKey
import app.aaps.plus.home.HomeStringKey
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeGraphViewModelTest : TestBaseWithProfile() {

    @Mock lateinit var cache: OverviewDataCache
    @Mock lateinit var loop: Loop
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var ads: AutosensDataStore

    private val lanes = MutableStateFlow("[]")
    private fun hours(hours: Int) = now + T.hours(hours.toLong()).msecs()

    @BeforeEach
    fun setUp() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        now = 1_800_000_000_000L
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
        whenever(iobCobCalculator.ads).thenReturn(ads)
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTherapyEventDataFromToTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(emptyList())
        marks(low = 72.0, high = 180.0)
        whenever(preferences.observe(HomeStringKey.GraphLanes)).thenReturn(lanes)
        whenever(preferences.observe(HomeBooleanKey.OtherForecasts)).thenReturn(MutableStateFlow(false))
    }

    private fun marks(low: Double, high: Double) {
        whenever(preferences.getRaw(UnitDoubleKey.OverviewLowMark)).thenReturn(low)
        whenever(preferences.getRaw(UnitDoubleKey.OverviewHighMark)).thenReturn(high)
    }

    private fun units(units: GlucoseUnit) = whenever(preferences.get(StringKey.GeneralUnits)).thenReturn(units.asText)

    /** As upstream keeps it, in mg/dL. */
    private suspend fun reading(mgdl: Double, bucket: Double = mgdl) {
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any()))
            .thenReturn(listOf(GV(timestamp = now, raw = null, value = mgdl, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.UNKNOWN)))
        whenever(ads.getBucketedDataTableCopy()).thenReturn(mutableListOf(InMemoryGlucoseValue(timestamp = now, value = mgdl, smoothed = bucket)))
    }

    /** As upstream's flows hold it, in the unit the user had when they were filled. */
    private fun cached(value: Double) {
        val points = listOf(BgDataPoint(now, value, BgRange.IN_RANGE, BgType.REGULAR))
        whenever(cache.bgReadingsFlow).thenReturn(MutableStateFlow(points))
        whenever(cache.bucketedDataFlow).thenReturn(MutableStateFlow(points))
    }

    private fun viewModel() = HomeGraphViewModel(cache, loop, persistenceLayer, iobCobCalculator, profileFunction, profileUtil, preferences, dateUtil)

    private suspend fun data(): GraphData {
        val viewModel = viewModel()
        val data = viewModel.data.first { it != null }!!
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        return data
    }

    @Test
    fun `a severe low in mg per dL is not taken for mmol`() = runBlocking<Unit> {
        reading(mgdl = 31.0, bucket = 30.0)
        cached(30.0)
        assertThat(data().lastReading).isEqualTo(GraphPoint(now, 30.0))
        whenever(ads.getBucketedDataTableCopy()).thenReturn(null)
        assertThat(data().lastReading).isEqualTo(GraphPoint(now, 31.0))
    }

    @Test
    fun `a changed unit does not change what was read, before upstream has filled its flows again`() = runBlocking<Unit> {
        reading(mgdl = 124.0)
        units(GlucoseUnit.MGDL)
        cached(6.9)
        assertThat(data().lastReading!!.value).isEqualTo(124.0)
        units(GlucoseUnit.MMOL)
        cached(124.0)
        assertThat(data().lastReading!!.value).isEqualTo(124.0)
    }

    @Test
    fun `the marks mean the same whatever unit they were typed in and is shown now`() = runBlocking<Unit> {
        for (unit in GlucoseUnit.entries) {
            units(unit)
            marks(low = 30.0, high = 180.0)
            data().let { assertThat(listOf(it.lowMark, it.highMark)).containsExactly(30.0, 180.0).inOrder() }
            marks(low = 4.0, high = 10.0)
            data().let { assertThat(it.lowMark).isWithin(0.1).of(72.1); assertThat(it.highMark).isWithin(0.1).of(180.2) }
        }
    }

    @Test
    fun `finger sticks and calibrations are read in the unit they were entered in, other events are not drawn`() = runBlocking<Unit> {
        fun event(type: TE.Type, glucose: Double?, unit: GlucoseUnit) = TE(timestamp = now, type = type, glucose = glucose, glucoseUnit = unit)
        whenever(persistenceLayer.getTherapyEventDataFromToTime(any(), any())).thenReturn(
            listOf(
                event(TE.Type.FINGER_STICK_BG_VALUE, 28.0, GlucoseUnit.MGDL), event(TE.Type.NS_MBG, 10.0, GlucoseUnit.MMOL),
                event(TE.Type.NS_MBG, null, GlucoseUnit.MGDL), event(TE.Type.EXERCISE, 90.0, GlucoseUnit.MGDL)
            )
        )
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(listOf(CAL(timestamp = now, fingerstickMgdl = 33.0, sensorMgdlAtPairing = 40.0)))
        val drawn = data().bloodGlucose
        assertThat(drawn.map { it.mgdl.roundToInt() to it.calibration }).containsExactly(28 to false, 180 to false, 33 to true).inOrder()
    }

    @Test
    fun `changes that come while it reads are read once after it, with the newest`() = runBlocking<Unit> {
        val insulin = MutableStateFlow(IobGraphData(emptyList(), emptyList()))
        whenever(cache.iobGraphFlow).thenReturn(insulin)
        val reads = AtomicInteger()
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).doAnswer {
            // All sources say something when home comes back. The newest value comes during the first read.
            if (reads.incrementAndGet() == 1) insulin.value = IobGraphData(listOf(GraphDataPoint(now, 2.0)), emptyList())
            Thread.sleep(50)
            emptyList<GV>()
        }
        val viewModel = viewModel()
        withTimeout(5_000) { viewModel.data.first { it?.insulinOnBoard?.lastOrNull()?.value == 2.0 } }
        val watching = launch { viewModel.data.collect {} }
        delay(500)
        watching.cancelAndJoin()
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()

        assertThat(reads.get()).isAtMost(4)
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
        val viewModel = viewModel()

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
        reading(mgdl = 100.0)
        lanes.value = json
        return data().lanes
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
