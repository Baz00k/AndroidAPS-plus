package app.aaps.plus.home

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The queue here does with the progress what upstream's does for an automatic bolus. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AutomaticBolusViewModelTest : TestBase() {

    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var concentrationHelper: ConcentrationHelper

    private val dispatcher = StandardTestDispatcher()
    private val delivering = MutableStateFlow(false)
    private val recordChanges = MutableSharedFlow<List<BS>>()
    private val now = 1_800_000_000_000L
    private lateinit var progress: BolusProgressData
    private lateinit var viewModel: AutomaticBolusViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        whenever(commandQueue.smbBeingDelivered).thenReturn(delivering)
        doAnswer { progress.clear() }.whenever(commandQueue).cancelAllBoluses(anyOrNull())
        whenever(persistenceLayer.observeChanges(BS::class)).thenReturn(recordChanges)
        whenever(concentrationHelper.concentration).thenReturn(1.0)
        whenever(concentrationHelper.bolusProgressString(any(), any<Boolean>())).thenReturn("")
        whenever(concentrationHelper.bolusProgressString(any(), any<Double>(), any())).thenReturn("")
        whenever(concentrationHelper.fromPump(any<PumpInsulin>(), any())).thenAnswer { (it.arguments[0] as PumpInsulin).cU }
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun test(before: suspend () -> Unit = {}, block: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        progress = BolusProgressData(concentrationHelper, backgroundScope)
        before()
        viewModel = AutomaticBolusViewModel(progress, commandQueue, persistenceLayer)
        runCurrent()
        block()
        viewModel.viewModelScope.cancel()
    }

    private fun TestScope.bolus(): AutomaticBolus? = runCurrent().let { viewModel.bolus.value }

    private suspend fun newestRecord(units: Double, id: Long = 8, timestamp: Long = now) =
        whenever(persistenceLayer.getNewestBolusOfType(BS.Type.SMB)).thenReturn(BS(id = id, timestamp = timestamp, amount = units, type = BS.Type.SMB, iCfg = ICfg("", 0, 0)))

    private fun TestScope.runningBolus() {
        progress.start(insulin = 0.4, isSMB = true)
        delivering.value = true
        progress.updateProgress(PumpInsulin(0.1))
        assertThat(bolus()).isEqualTo(AutomaticBolus.Running(0.4, given = 0.1, complete = false))
    }

    @Test
    fun `an automatic bolus waits, runs and ends with its record, and its end is not taken for a lost progress`() = test {
        progress.start(insulin = 0.4, isSMB = true)
        assertThat(bolus()).isEqualTo(AutomaticBolus.Waiting(0.4))
        delivering.value = true
        progress.updateProgress(PumpInsulin(0.1))
        assertThat(bolus()).isEqualTo(AutomaticBolus.Running(0.4, given = 0.1, complete = false))

        progress.clear()
        assertThat(bolus()).isInstanceOf(AutomaticBolus.Running::class.java)
        newestRecord(0.4)
        delivering.value = false
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = 0.4))
    }

    @Test
    fun `a stopped bolus is over only when the pump is done with it, and tells what AAPS recorded`() = test {
        runningBolus()
        viewModel.stop()
        assertThat(bolus()).isEqualTo(AutomaticBolus.StopSent(0.4))
        advanceTimeBy(60_000)
        assertThat(bolus()).isEqualTo(AutomaticBolus.StopSent(0.4, again = true))

        delivering.value = false
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = null))
        newestRecord(0.2)
        recordChanges.emit(emptyList())
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = 0.2))
    }

    @Test
    fun `a stop can be sent again while the pump works on the bolus, and each one shows that it was sent`() = test {
        runningBolus()
        viewModel.stop()
        runCurrent()
        advanceTimeBy(1_001)
        assertThat(bolus()).isEqualTo(AutomaticBolus.StopSent(0.4, again = true))

        viewModel.stop()
        assertThat(bolus()).isEqualTo(AutomaticBolus.StopSent(0.4))
        verify(commandQueue, times(2)).cancelAllBoluses(null)
        advanceTimeBy(1_001)
        assertThat(bolus()).isEqualTo(AutomaticBolus.StopSent(0.4, again = true))
    }

    @Test
    fun `an older automatic bolus is not taken for the record of one that never started`() = test {
        newestRecord(0.7, id = 7)
        recordChanges.emit(emptyList())
        progress.start(insulin = 0.4, isSMB = true)
        runCurrent()
        viewModel.stop()
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = null))
    }

    @Test
    fun `a record is found whatever the pump's clock says`() = test {
        newestRecord(0.7, id = 7, timestamp = now - 1_800_000)
        recordChanges.emit(emptyList())
        runningBolus()
        progress.clear()
        newestRecord(0.4, id = 8, timestamp = now - 1_500_000)
        delivering.value = false
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = 0.4))
    }

    @Test
    fun `an earlier bolus that is left when a newer record is deleted is not taken for this one`() = test {
        newestRecord(0.7, id = 7)
        recordChanges.emit(emptyList())
        runningBolus()
        progress.clear()
        newestRecord(0.5, id = 6)
        delivering.value = false
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = null))
    }

    @Test
    fun `a progress that is lost while the pump works on the bolus is not its end`() = test {
        runningBolus()
        progress.clear()
        runCurrent()
        advanceTimeBy(1_001)
        assertThat(bolus()).isEqualTo(AutomaticBolus.ProgressUnknown(0.4))
    }

    @Test
    fun `a stop does not reach into the next bolus`() = test {
        runningBolus()
        viewModel.stop()
        runCurrent()
        delivering.value = false
        runCurrent()

        runningBolus()
        progress.clear()
        runCurrent()
        advanceTimeBy(1_001)
        assertThat(bolus()).isEqualTo(AutomaticBolus.ProgressUnknown(0.4))
    }

    @Test
    fun `a bolus of the user and a priming are not automatic boluses`() = test {
        progress.start(insulin = 2.0, isSMB = false)
        assertThat(bolus()).isNull()
        progress.start(insulin = 10.0, isSMB = false, isPriming = true)
        progress.updateProgress(PumpInsulin(3.0))
        assertThat(bolus()).isNull()
    }

    @Test
    fun `a bolus whose start was not seen is given no record, because its own may be the newest from before`() = test(
        before = {
            newestRecord(0.7, id = 7)
            progress.start(insulin = 0.4, isSMB = true)
            delivering.value = true
        }
    ) {
        newestRecord(0.4, id = 8)
        progress.clear()
        delivering.value = false
        assertThat(bolus()).isEqualTo(AutomaticBolus.Ended(0.4, recorded = null))
    }
}
