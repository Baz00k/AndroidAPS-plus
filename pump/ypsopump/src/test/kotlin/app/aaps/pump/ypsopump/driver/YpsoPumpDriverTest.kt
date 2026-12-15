package app.aaps.pump.ypsopump.driver

import app.aaps.pump.ypsopump.MemorySessionStore
import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.TestVault
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.YpsoSession
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.random.Random

class RecordingAlerts : YpsoAlerts {

    val raised = mutableListOf<String>()

    override fun keyRejected() {
        raised += "key rejected"
    }

    override fun bondLost() {
        raised += "bond lost"
    }

    override fun unsupported(reason: String) {
        raised += "unsupported"
    }

    override fun notReachedOnRemoval() {
        raised += "not reached"
    }
}

class YpsoPumpDriverTest {

    private class Phone(val test: TestScope, transport: (Rig) -> YpsoBleTransport = { it.emulator }) {

        val rig = Rig(test)
        val connects = mutableListOf<String>()
        val transport: YpsoBleTransport = object : YpsoBleTransport by transport(rig) {
            override suspend fun connect(address: String): GattConnect {
                connects += address
                return rig.emulator.connect(address)
            }
        }
        val store = MemorySessionStore()
        val vault = TestVault()
        val alerts = RecordingAlerts()
        var driver = newDriver()

        fun newDriver() = YpsoPumpDriver(
            transport, YpsoSession(store, vault), alerts, rig.logger, test,
            elapsed = { test.testScheduler.currentTime }, wallClock = { Rig.PHONE_START + test.testScheduler.currentTime }
        )

        /** Bonded, started for the pump, its key offered and verified through a link of its own. */
        suspend fun pair() {
            rig.bond()
            driver.start(rig.address)
            assertThat(driver.offerKey(rig.pump.key)).isEqualTo(KeyOffer.Pending)
            assertThat(connect()).isTrue()
            assertThat(driver.verifyKey()).isInstanceOf(KeyCheck.Verified::class.java)
        }

        fun connect(): Boolean {
            driver.connect()
            test.advanceUntilIdle()
            return driver.isConnected
        }

        /** A new process with the same storage. */
        fun restart() {
            driver.stop()
            driver = newDriver()
            driver.start(rig.address)
        }
    }

    @Test
    fun `a pump with no key is not configured, and one offered key makes it so for its check`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        assertThat(phone.driver.isConfigured).isFalse()

        phone.driver.offerKey(phone.rig.pump.key)
        assertThat(phone.driver.isConfigured).isTrue()
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.verifyKey()).isInstanceOf(KeyCheck.Verified::class.java)

        assertThat(phone.driver.isConfigured).isTrue()
        assertThat(phone.driver.reading.value).isNotNull()
    }

    @Test
    fun `a key the pump does not answer under is not installed`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(Random(4).nextBytes(32))
        phone.connect()

        assertThat(phone.driver.verifyKey()).isEqualTo(KeyCheck.NotAccepted)
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.store.session).isNull()
    }

    @Test
    fun `code 140 stops every retry, raises one alert, and holds across a restart`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.rig.pump.expireKey()

        assertThat(phone.driver.readStatus()).isEqualTo(StatusRead.KeyRejected)
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.NotRead::class.java)

        assertThat(phone.alerts.raised).containsExactly("key rejected")
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)
        assertThat(phone.driver.isConfigured).isFalse()
        val attempts = phone.connects.size
        assertThat(phone.connect()).isFalse()
        assertThat(phone.connects).hasSize(attempts)

        phone.restart()
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.connect()).isFalse()
        assertThat(phone.connects).hasSize(attempts)
    }

    @Test
    fun `only a different key the pump answers under clears a rejected key`() = runTest {
        val phone = Phone(this)
        phone.pair()
        val old = phone.rig.pump.key
        val new = phone.rig.pump.exchangeKey(Random(8))
        assertThat(phone.driver.readStatus()).isEqualTo(StatusRead.KeyRejected)

        assertThat(phone.driver.offerKey(old)).isEqualTo(KeyOffer.RejectedKey)
        assertThat(phone.driver.isConfigured).isFalse()

        assertThat(phone.driver.offerKey(Random(2).nextBytes(32))).isEqualTo(KeyOffer.Pending)
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.verifyKey()).isEqualTo(KeyCheck.NotAccepted)
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)

        assertThat(phone.driver.offerKey(new)).isEqualTo(KeyOffer.Pending)
        phone.connect()
        assertThat(phone.driver.verifyKey()).isInstanceOf(KeyCheck.Verified::class.java)
        assertThat(phone.driver.problem.value).isNull()
        assertThat(phone.driver.isConfigured).isTrue()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `a lost bond is named once, and bonding again keeps the key`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.driver.disconnect()
        phone.rig.emulator.adapter.removeBond(phone.rig.address)

        assertThat(phone.connect()).isFalse()
        assertThat(phone.connect()).isFalse()

        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.BOND_LOST)
        assertThat(phone.alerts.raised).containsExactly("bond lost")
        phone.rig.bond()
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.problem.value).isNull()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `stop leaves nothing to trust, and start loads the pump from storage alone`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.driver.readStatus()

        phone.driver.stop()
        assertThat(phone.driver.reading.value).isNull()
        assertThat(phone.driver.isConnected).isFalse()
        assertThat(phone.driver.hasKey).isFalse()
        assertThat(phone.driver.address).isNull()

        phone.driver.start(phone.rig.address)
        assertThat(phone.driver.hasKey).isTrue()
        assertThat(phone.driver.reading.value).isNull()
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `a pump in Stop, or at an unknown level, is not delivering`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.driver.readStatus()
        assertThat(phone.driver.reading.value!!.delivering).isTrue()

        phone.rig.emulator.reboot()
        phone.connect()
        assertThat((phone.driver.readStatus() as StatusRead.Read).rebooted).isTrue()
        assertThat(phone.driver.reading.value!!.status.reservoir).isEqualTo(Reservoir.Unknown)
        assertThat(phone.driver.reading.value!!.delivering).isFalse()

        phone.rig.pump.changeCartridge(150.0)
        phone.driver.readStatus()
        assertThat(phone.driver.reading.value!!.status.reservoir).isInstanceOf(Reservoir.Level::class.java)
        assertThat(phone.driver.reading.value!!.delivering).isFalse()
    }

    @Test
    fun `a reading at an unknown level or at 0 U is not delivering even if the mode reads running`() {
        val running = app.aaps.pump.ypsopump.protocol.SystemStatus(app.aaps.pump.ypsopump.protocol.PumpMode.RUNNING, Reservoir.Unknown, 3, 100, 100, 0)
        assertThat(YpsoReading(running, 0).delivering).isFalse()
        assertThat(YpsoReading(running.copy(reservoir = Reservoir.Level(0)), 0).delivering).isFalse()
        assertThat(YpsoReading(running.copy(reservoir = Reservoir.Level(1)), 0).delivering).isTrue()
        assertThat(YpsoReading(running.copy(mode = app.aaps.pump.ypsopump.protocol.PumpMode.STOPPED), 0).delivering).isFalse()
    }

    @Test
    fun `forgetting the pump erases its storage`() = runTest {
        val phone = Phone(this)
        phone.pair()

        assertThat(phone.driver.forgetPump()).isTrue()

        assertThat(phone.store.session).isNull()
        assertThat(phone.driver.address).isNull()
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.rig.emulator.link.value).isNotInstanceOf(app.aaps.pump.ypsopump.protocol.ble.GattLink.Ready::class.java)
    }

    @Test
    fun `an unsupported pump is named`() = runTest {
        val phone = Phone(this) { rig ->
            object : YpsoBleTransport by rig.emulator {
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead =
                    if (characteristic == YpsoCharacteristic.SUPERVISOR_SOFTWARE_VERSION) GattRead.Value("V06.00.00".toByteArray() + 0)
                    else rig.emulator.read(characteristic)
            }
        }
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)

        assertThat(phone.connect()).isFalse()
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.UNSUPPORTED)
        assertThat(phone.alerts.raised).containsExactly("unsupported")
    }
}
