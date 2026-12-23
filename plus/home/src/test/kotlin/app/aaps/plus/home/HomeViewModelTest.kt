package app.aaps.plus.home

import app.aaps.core.data.iob.CobInfo
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.overview.graph.CobGraphData
import app.aaps.core.interfaces.overview.graph.IobGraphData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.RunningModeDisplayData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.shared.tests.TestBase
import app.aaps.ui.compose.navigation.ElementAvailability
import com.google.common.truth.Truth.assertThat
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeViewModelTest : TestBase() {

    @Mock lateinit var cache: OverviewDataCache
    @Mock lateinit var iobCobCalculator: IobCobCalculator
    @Mock lateinit var loop: Loop
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var activePlugin: ActivePlugin
    @Mock lateinit var elementAvailability: ElementAvailability
    @Mock lateinit var pump: PumpWithConcentration
    @Mock lateinit var dateUtil: DateUtil

    private val reservoir = MutableStateFlow<PumpInsulin?>(null)
    private val lastDataTime = MutableStateFlow(0L)
    private val dispatcher = UnconfinedTestDispatcher()
    private val carbEntries = MutableSharedFlow<List<CA>>()
    private val boluses = MutableSharedFlow<List<BS>>()
    private val temporaryBasals = MutableSharedFlow<List<TB>>()
    private val extendedBoluses = MutableSharedFlow<List<EB>>()
    private val decidedAt = 1_800_000_000_000L

    @BeforeEach
    fun setUp() = runTest {
        Dispatchers.setMain(dispatcher)
        whenever(cache.cobGraphFlow).thenReturn(MutableStateFlow(CobGraphData(emptyList(), emptyList())))
        whenever(cache.predictionsFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(cache.runningModeFlow).thenReturn(MutableStateFlow<RunningModeDisplayData?>(null))
        whenever(cache.iobGraphFlow).thenReturn(MutableStateFlow(IobGraphData(emptyList(), emptyList())))
        whenever(persistenceLayer.observeChanges(CA::class)).thenReturn(carbEntries)
        whenever(persistenceLayer.observeChanges(BS::class)).thenReturn(boluses)
        whenever(persistenceLayer.observeChanges(TB::class)).thenReturn(temporaryBasals)
        whenever(persistenceLayer.observeChanges(EB::class)).thenReturn(extendedBoluses)
        whenever(dateUtil.now()).thenReturn(decidedAt)
        whenever(iobCobCalculator.getCobInfo(any())).thenReturn(CobInfo(0, 8.0, 0.0))
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.isInitialized()).thenReturn(true)
        whenever(pump.reservoirLevel).thenReturn(reservoir)
        whenever(pump.lastDataTime).thenReturn(lastDataTime)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = HomeViewModel(cache, iobCobCalculator, loop, persistenceLayer, activePlugin, elementAvailability, dateUtil, rxBus)

    private fun loopRequires(grams: Int) {
        val result = mock<APSResult>()
        whenever(result.carbsReq).thenReturn(grams)
        whenever(loop.lastRun).thenReturn(Loop.LastRun().apply { constraintsProcessed = result; lastAPSRun = decidedAt })
    }

    private suspend fun lastCarbsAt(time: Long) {
        whenever(persistenceLayer.getNewestCarbs()).thenReturn(CA(timestamp = time, amount = 12.0, duration = 0))
    }

    private fun TestScope.carbsOf(viewModel: HomeViewModel): () -> Carbs {
        backgroundScope.launch { viewModel.carbs.collect {} }
        runCurrent()
        return { runCurrent(); viewModel.carbs.value }
    }

    @Test
    fun `carbs required show as soon as the loop has decided`() = runTest(dispatcher) {
        lastCarbsAt(decidedAt - 1)
        val carbs = carbsOf(viewModel())
        assertThat(carbs()).isEqualTo(Carbs(onBoard = 8.0, required = null))

        loopRequires(grams = 12)
        rxBus.send(EventLoopUpdateGui())

        assertThat(carbs()).isEqualTo(Carbs(onBoard = 8.0, required = 12))
    }

    @Test
    fun `carbs entered after the decision answer it`() = runTest(dispatcher) {
        loopRequires(grams = 12)
        val carbs = carbsOf(viewModel())
        assertThat(carbs().required).isEqualTo(12)

        lastCarbsAt(decidedAt + 1)
        carbEntries.emit(emptyList())

        assertThat(carbs().required).isNull()
    }

    @Test
    fun `carbs required are gone with the loop run that asked for them`() = runTest(dispatcher) {
        loopRequires(grams = 25)
        val carbs = carbsOf(viewModel())
        whenever(dateUtil.now()).thenReturn(decidedAt + T.mins(9).msecs())
        advanceTimeBy(T.secs(31).msecs())
        assertThat(carbs().required).isEqualTo(25)

        whenever(dateUtil.now()).thenReturn(decidedAt + T.mins(9).msecs() + 1)
        advanceTimeBy(T.secs(31).msecs())
        assertThat(carbs().required).isNull()
    }

    private suspend fun insulinOnBoard(bolus: Double, basal: Double) {
        whenever(iobCobCalculator.calculateIobFromBolus()).thenReturn(IobTotal(0).apply { iob = bolus })
        whenever(iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended()).thenReturn(IobTotal(0).apply { basaliob = basal })
    }

    @Test
    fun `insulin on board counts a new bolus, temporary basal and extended bolus without the graph's calculation`() = runBlocking<Unit> {
        insulinOnBoard(bolus = 1.0, basal = -0.2)
        val viewModel = viewModel()
        viewModel.insulin.first { it == InsulinParts(1.0, -0.2) }

        suspend fun <T> follows(bolus: Double, basal: Double, records: MutableSharedFlow<List<T>>) {
            insulinOnBoard(bolus, basal)
            records.subscriptionCount.first { it > 0 }
            records.emit(emptyList())
            withTimeout(5_000) { viewModel.insulin.first { it == InsulinParts(bolus, basal) } }
        }
        follows(6.0, -0.2, boluses)
        follows(6.0, 0.1, temporaryBasals)
        follows(6.5, 0.1, extendedBoluses)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `carbs on board that are not known are not zero`() = runTest(dispatcher) {
        whenever(iobCobCalculator.getCobInfo(any())).thenReturn(CobInfo(0, null, 0.0))
        assertThat(carbsOf(viewModel())().onBoard).isNull()
    }

    @Test
    fun `a reservoir is empty only when the pump said so since the app started`() {
        fun empty(units: Double?, readAt: Long, ready: Boolean = true): Boolean {
            reservoir.value = units?.let(::PumpInsulin)
            lastDataTime.value = readAt
            whenever(pump.isInitialized()).thenReturn(ready)
            return viewModel().pump.value.reservoirEmpty
        }
        val inThisRun = System.currentTimeMillis() + T.mins(1).msecs()
        val beforeTheAppStarted = System.currentTimeMillis() - T.days(1).msecs()
        assertThat(empty(0.0, inThisRun)).isTrue()
        assertThat(empty(null, inThisRun)).isFalse()
        assertThat(empty(12.0, inThisRun)).isFalse()
        assertThat(empty(0.0, beforeTheAppStarted)).isFalse()
        assertThat(empty(0.0, 0L)).isFalse()
        assertThat(empty(0.0, inThisRun, ready = false)).isFalse()
    }

    @Test
    fun `a pump that becomes ready is seen at once`() = runTest(dispatcher) {
        whenever(pump.isInitialized()).thenReturn(false)
        val viewModel = viewModel()
        backgroundScope.launch { viewModel.pump.collect {} }
        assertThat(viewModel.pump.value.initialized).isFalse()

        whenever(pump.isInitialized()).thenReturn(true)
        rxBus.send(EventInitializationChanged())
        runCurrent()

        assertThat(viewModel.pump.value.initialized).isTrue()
    }
}
