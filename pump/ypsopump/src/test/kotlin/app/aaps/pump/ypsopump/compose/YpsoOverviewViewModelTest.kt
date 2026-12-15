package app.aaps.pump.ypsopump.compose

import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import com.google.common.truth.Truth.assertThat
import app.aaps.pump.ypsopump.link.YpsoLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import kotlin.reflect.KClass
import app.aaps.core.ui.R as CoreUiR

@OptIn(ExperimentalCoroutinesApi::class)
class YpsoOverviewViewModelTest {

    private var notBonded = false
    private val fixture = PluginFixture { emulator ->
        object : YpsoBleTransport by emulator {
            override suspend fun connect(address: String): GattConnect = if (notBonded) GattConnect.NotBonded else emulator.connect(address)
        }
    }
    private val rxBus: RxBus = mock { on { toFlow(any<KClass<Event>>()) } doReturn emptyFlow() }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        fixture.close()
    }

    private fun TestScope.overview(): YpsoOverviewViewModel {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        return YpsoOverviewViewModel(fixture.plugin, fixture.rh, fixture.commandQueue, mock<DateUtil> { on { timeString(any<Long>()) } doReturn "06:00" }, rxBus).also { model ->
            backgroundScope.launchCollecting(model)
        }
    }

    private fun CoroutineScope.launchCollecting(model: YpsoOverviewViewModel) = launch(start = CoroutineStart.UNDISPATCHED) { model.uiState.collect {} }

    private fun YpsoOverviewViewModel.labels() = uiState.value.infoRows.map { (it as PumpInfoRow).label }

    private fun YpsoOverviewViewModel.row(label: Int) = uiState.value.infoRows.map { it as PumpInfoRow }.single { it.label == fixture.rh.gs(label) }

    @Test
    fun `the screen with no pump says that none is paired`() = runTest {
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
        assertThat(overview.uiState.value.infoRows).isEmpty()
    }

    @Test
    fun `the screen follows pairing and unpairing at once`() = runTest {
        val overview = overview()

        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        runCurrent()
        assertThat(overview.labels()).contains(fixture.rh.gs(CoreUiR.string.serial_number))
        assertThat(overview.uiState.value.statusBanner?.text).isNotEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))

        fixture.plugin.driver.forgetPump()
        runCurrent()
        assertThat(overview.uiState.value.infoRows).isEmpty()
        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
    }

    @Test
    fun `the firmware of the last connection is shown`() = runTest {
        val overview = overview()
        fixture.pairWithKey()
        runCurrent()

        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.SUPPORTED_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }

    @Test
    fun `a lost bond is a row named for the bond`() = runTest {
        val overview = overview()
        fixture.pairWithKey()
        fixture.plugin.disconnect("test")
        notBonded = true
        fixture.plugin.connect("test")
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (fixture.plugin.driver.problem.value == null) delay(10) }
        }
        runCurrent()

        assertThat(overview.row(R.string.ypsopump_bond).value).isEqualTo(fixture.rh.gs(R.string.ypsopump_bond_lost))
        assertThat(overview.labels()).doesNotContain(fixture.rh.gs(R.string.ypsopump_bond_again))
    }

    @Test
    fun `the firmware is shown as soon as a connection reads it, before any status`() = runTest {
        val overview = overview()
        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        fixture.plugin.offerKey(fixture.pump.key)
        runCurrent()
        assertThat(overview.labels()).doesNotContain(fixture.rh.gs(CoreUiR.string.firmware))

        runBlocking { fixture.connect() }
        runCurrent()

        assertThat(fixture.plugin.driver.reading.value).isNull()
        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.SUPPORTED_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }
}
