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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.mockito.kotlin.clearInvocations
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.ypsopump.FakeResult
import kotlinx.coroutines.CompletableDeferred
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

    /** The driver publishes from its own threads and the screen may be rebuilt on them, so a change is waited for. */
    private fun TestScope.await(what: String, shown: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!shown()) {
            check(System.nanoTime() < deadline) { "the screen never showed $what" }
            Thread.sleep(5)
            runCurrent()
        }
    }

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
        await("the firmware") { fixture.rh.gs(CoreUiR.string.firmware) in overview.labels() }

        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.SUPPORTED_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }

    @Test
    fun `a lost bond is a row named for the bond`() = runTest {
        val overview = overview()
        fixture.pairWithKey()
        fixture.plugin.disconnect("test")
        notBonded = true
        fixture.plugin.connect("test")
        await("the bond row") { fixture.rh.gs(R.string.ypsopump_bond) in overview.labels() }

        assertThat(overview.row(R.string.ypsopump_bond).value).isEqualTo(fixture.rh.gs(R.string.ypsopump_bond_lost_here))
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
        await("the firmware") { fixture.rh.gs(CoreUiR.string.firmware) in overview.labels() }

        assertThat(fixture.plugin.driver.reading.value).isNull()
        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.SUPPORTED_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }

    private fun YpsoOverviewViewModel.actions() = uiState.value.let { it.primaryActions + it.managementActions }.filter { it.visible }.map { it.label }

    @Test
    fun `while a removal runs the screen says so and offers no action`() = runTest {
        fixture.pairWithKey()
        val answer = CompletableDeferred<PumpEnactResult>()
        fixture.customCommand = { answer.await() }
        val overview = overview()
        assertThat(overview.actions()).isNotEmpty()

        val removal = fixture.plugin.removePump()
        runCurrent()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_unpairing))
        assertThat(overview.actions()).isEmpty()
        answer.complete(FakeResult().success(true))
        runBlocking { removal.join() }
        await("the removal's end") { overview.uiState.value.statusBanner?.text == fixture.rh.gs(R.string.ypsopump_no_pump) }
        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
        assertThat(overview.actions()).containsExactly(fixture.rh.gs(CoreUiR.string.pump_pair))
    }

    @Test
    fun `the status card ends with the battery when no temporary basal runs`() = runTest {
        val overview = overview()
        fixture.pairWithKey()
        runBlocking { fixture.plugin.getPumpStatus("test") }
        await("the battery") { fixture.rh.gs(CoreUiR.string.battery_label) in overview.labels() }

        assertThat(fixture.plugin.driver.reading.value!!.status.tempBasalMinutesRemaining.toInt()).isEqualTo(0)
        assertThat(overview.labels().last()).isEqualTo(fixture.rh.gs(CoreUiR.string.battery_label))
    }

    @Test
    fun `while YpsoPump is not the selected pump, a stored pump is shown with Unpair as its only action and the reason`() = runTest {
        fixture.pairWithKey()
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_not_selected_paired))
        assertThat(overview.labels()).containsExactly(fixture.rh.gs(CoreUiR.string.serial_number))
        assertThat(overview.actions()).containsExactly(fixture.rh.gs(CoreUiR.string.pump_unpair))
    }

    @Test
    fun `while YpsoPump is not the selected pump and none is stored, the screen gives the reason and no action`() = runTest {
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_not_selected))
        assertThat(overview.uiState.value.infoRows).isEmpty()
        assertThat(overview.actions()).isEmpty()
    }

    @Test
    fun `refreshing after YpsoPump stopped being the selected pump queues nothing`() = runTest {
        fixture.pairWithKey()
        val overview = overview()
        val refresh = overview.uiState.value.primaryActions.single { it.label == fixture.rh.gs(CoreUiR.string.refresh) }
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        clearInvocations(fixture.commandQueue)

        refresh.onClick()
        runCurrent()

        fixture.assertNothingQueued()
    }

    @Test
    fun `the unpair question names the key only when one is stored`() = runTest {
        val overview = overview()
        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        assertThat(overview.unpairQuestion()).isEqualTo(fixture.rh.gs(R.string.ypsopump_unpair_confirm_no_key))

        fixture.pairWithKey()
        assertThat(overview.unpairQuestion()).isEqualTo(fixture.rh.gs(R.string.ypsopump_unpair_confirm))
    }
}
