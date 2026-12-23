package app.aaps.plus.home

import app.aaps.core.data.iob.CobInfo
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.overview.graph.CobGraphData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.RunningModeDisplayData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.shared.tests.TestBase
import app.aaps.ui.compose.navigation.ElementAvailability
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

    private val dispatcher = UnconfinedTestDispatcher()
    private val carbEntries = MutableSharedFlow<List<CA>>()
    private val decidedAt = 1_800_000_000_000L

    @BeforeEach
    fun setUp() = runTest {
        Dispatchers.setMain(dispatcher)
        whenever(cache.cobGraphFlow).thenReturn(MutableStateFlow(CobGraphData(emptyList(), emptyList())))
        whenever(cache.predictionsFlow).thenReturn(MutableStateFlow(emptyList()))
        whenever(cache.runningModeFlow).thenReturn(MutableStateFlow<RunningModeDisplayData?>(null))
        whenever(persistenceLayer.observeChanges(CA::class)).thenReturn(carbEntries)
        whenever(iobCobCalculator.getCobInfo(any())).thenReturn(CobInfo(0, 8.0, 0.0))
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.isInitialized()).thenReturn(true)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = HomeViewModel(cache, iobCobCalculator, loop, persistenceLayer, activePlugin, elementAvailability, rxBus)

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
    fun `carbs on board that are not known are not zero`() = runTest(dispatcher) {
        whenever(iobCobCalculator.getCobInfo(any())).thenReturn(CobInfo(0, null, 0.0))
        assertThat(carbsOf(viewModel())().onBoard).isNull()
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
