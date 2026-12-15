package app.aaps.pump.ypsopump.compose

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class YpsoPairWizardViewModelTest {

    private var bondsAccepted = true
    private var bondRequests = 0
    private var scansStopped = 0

    /** The emulator, except that a bond is only asked for until [bondsAccepted], and scan stops are counted. */
    private val fixture = PluginFixture { emulator ->
        object : YpsoBleTransport by emulator {
            override val adapter: BleAdapter = object : BleAdapter by emulator.adapter {
                override fun createBond(address: String): Boolean {
                    bondRequests++
                    return bondsAccepted && emulator.adapter.createBond(address)
                }
            }
            override val scanner: BleScanner = object : BleScanner by emulator.scanner {
                override fun stopScan() {
                    scansStopped++
                }
            }
        }
    }
    private val emulator: YpsoEmulatorBleTransport get() = fixture.emulator

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        fixture.close()
    }

    private fun TestScope.wizard(): YpsoPairWizardViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return YpsoPairWizardViewModel(fixture.plugin, fixture.rh, fixture.commandQueue, fixture.transport).also { runCurrent() }
    }

    @Test
    fun `a pump the scan found before the wizard began is kept`() = runTest {
        val wizard = wizard()

        wizard.startScan()
        runCurrent()
        wizard.begin(YpsoWizardMode.PAIR)

        assertThat(wizard.uiState.value.devices.map { it.address }).containsExactly(fixture.pump.address)
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.SCAN)
        assertThat(wizard.uiState.value.mode).isEqualTo(YpsoWizardMode.PAIR)
    }

    @Test
    fun `a pump the scan finds after the wizard began is listed, and beginning again on recreation keeps it`() = runTest {
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)

        wizard.startScan()
        runCurrent()
        wizard.begin(YpsoWizardMode.PAIR)

        assertThat(wizard.uiState.value.devices.map { it.address }).containsExactly(fixture.pump.address)
    }

    @Test
    fun `no step is shown until the wizard began`() = runTest {
        val wizard = wizard()
        assertThat(wizard.uiState.value.mode).isNull()

        wizard.begin(YpsoWizardMode.IMPORT_KEY)

        assertThat(wizard.uiState.value.mode).isEqualTo(YpsoWizardMode.IMPORT_KEY)
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.KEY)
    }

    @Test
    fun `cancelling while the phone bonds stops the scan and pairs nothing, even when the bond completes later`() = runTest {
        bondsAccepted = false
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)
        wizard.startScan()
        runCurrent()
        wizard.selectDevice(wizard.uiState.value.devices.single())
        runCurrent()
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.BOND)
        val stopsBefore = scansStopped

        wizard.end()
        emulator.adapter.createBond(fixture.pump.address)
        advanceTimeBy(120_000)
        runCurrent()

        assertThat(scansStopped).isGreaterThan(stopsBefore)
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
    }

    @Test
    fun `entering the wizard again after a cancel starts clean`() = runTest {
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)
        wizard.startScan()
        runCurrent()

        wizard.end()
        wizard.begin(YpsoWizardMode.PAIR)

        assertThat(wizard.uiState.value.devices).isEmpty()
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.SCAN)
        assertThat(wizard.uiState.value.message).isNull()
    }

    @Test
    fun `bonding again is asked for once however often the screen begins it`() = runTest {
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        bondsAccepted = false
        val wizard = wizard()

        wizard.begin(YpsoWizardMode.BOND_AGAIN)
        runCurrent()
        wizard.begin(YpsoWizardMode.BOND_AGAIN)
        runCurrent()

        assertThat(bondRequests).isEqualTo(1)
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.BOND)
    }

    @Test
    fun `bonding again with no pump paired says so`() = runTest {
        val wizard = wizard()

        wizard.begin(YpsoWizardMode.BOND_AGAIN)
        runCurrent()

        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.DONE)
        assertThat(wizard.uiState.value.message).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
        assertThat(bondRequests).isEqualTo(0)
    }

    @Test
    fun `a pump found and bonded is paired and the wizard asks for its key`() = runTest {
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)
        wizard.startScan()
        runCurrent()

        wizard.selectDevice(wizard.uiState.value.devices.single())
        runCurrent()

        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.KEY)
        assertThat(fixture.plugin.driver.address).isEqualTo(fixture.pump.address)
    }

    @Test
    fun `beginning another mode while the phone bonds stops that bond's pairing`() = runTest {
        bondsAccepted = false
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)
        wizard.startScan()
        runCurrent()
        wizard.selectDevice(wizard.uiState.value.devices.single())
        runCurrent()
        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.BOND)

        wizard.begin(YpsoWizardMode.IMPORT_KEY)
        emulator.adapter.createBond(fixture.pump.address)
        advanceTimeBy(120_000)
        runCurrent()

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
    }

    @Test
    fun `pairing while YpsoPump is not the selected pump says so and pairs nothing`() = runTest {
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        val wizard = wizard()
        wizard.begin(YpsoWizardMode.PAIR)
        wizard.startScan()
        runCurrent()

        wizard.selectDevice(wizard.uiState.value.devices.single())
        runCurrent()

        assertThat(wizard.uiState.value.step).isEqualTo(YpsoPairStep.DONE)
        assertThat(wizard.uiState.value.message).isEqualTo(fixture.rh.gs(R.string.ypsopump_not_active_pump))
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
    }
}
