package app.aaps.pump.ypsopump.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.pump.ypsopump.MemorySessionStore
import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.TestVault
import app.aaps.pump.ypsopump.clock.FakePhoneTime
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.session.FileSessionStore
import app.aaps.pump.ypsopump.session.KeyVault
import app.aaps.pump.ypsopump.session.SessionStore
import app.aaps.pump.ypsopump.session.YpsoSession
import app.aaps.shared.tests.AAPSLoggerTest
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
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

    override fun unsupported() {
        raised += "unsupported"
    }

    override fun notReachedOnRemoval() {
        raised += "not reached"
    }

    override fun cartridgeEmpty() {
        raised += "cartridge empty"
    }

    override fun keyEndingSoon(createdAt: Long, endsAt: Long) {
        raised += "key ending soon $createdAt $endsAt"
    }

    override fun keyReminderDayCame() {
        raised += "key reminder day came"
    }

    override fun keyEndingSoonWithdrawn() {
        raised += "key ending soon withdrawn"
    }
}

/** The check the command queue would run for the key offered now. */
internal suspend fun YpsoPumpDriver.checkOfferedKey(): KeyCheck = verifyKey(offered ?: -1L)

class YpsoPumpDriverTest {

    private class Phone(
        val test: TestScope,
        val store: SessionStore = MemorySessionStore(),
        val logger: AAPSLogger = AAPSLoggerTest(),
        transport: (Rig) -> YpsoBleTransport = { it.emulator }
    ) {

        /** Runs once, at the next time the driver takes the wall clock. */
        var atClock: (() -> Unit)? = null

        /** Added to the phone's wall clock, which the pump's clock does not follow. */
        var phoneAhead = 0L

        val rig = Rig(test)
        val connects = mutableListOf<String>()
        private val inner = transport(rig)
        val transport: YpsoBleTransport = object : YpsoBleTransport by inner {
            override suspend fun connect(address: String): GattConnect {
                connects += address
                return inner.connect(address)
            }
        }
        val vault = TestVault()
        val alerts = RecordingAlerts()
        var driver = newDriver()

        fun newDriver() = YpsoPumpDriver(
            transport, YpsoSession(store, vault), alerts, logger, StandardTestDispatcher(test.testScheduler),
            FakePhoneTime(elapsed = { test.testScheduler.currentTime }, now = {
                atClock?.also { atClock = null }?.invoke()
                Rig.PHONE_START + test.testScheduler.currentTime + phoneAhead
            }, zone = { ZoneOffset.UTC })
        )

        /** Bonded, started for the pump, its key offered and verified through a link of its own. */
        suspend fun pair(createdAt: Long? = null) {
            rig.bond()
            driver.start(rig.address)
            assertThat(driver.offerKey(rig.pump.key, createdAt)).isEqualTo(KeyOffer.Pending)
            assertThat(connect()).isTrue()
            assertThat(driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)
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
        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)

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

        assertThat(phone.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotAccepted)
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat((phone.store as MemorySessionStore).session).isNull()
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
        assertThat(phone.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotAccepted)
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)

        assertThat(phone.driver.offerKey(new)).isEqualTo(KeyOffer.Pending)
        phone.connect()
        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)
        assertThat(phone.driver.problem.value).isNull()
        assertThat(phone.driver.isConfigured).isTrue()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `the reminder comes at the first check once the key is 25 days old, not at 24, and not again at the next check`() = runTest {
        val phone = Phone(this)
        val made = Rig.PHONE_START - 24 * DAY
        phone.pair(createdAt = made)
        phone.driver.remindOfKeyAge()
        assertThat(phone.alerts.raised).isEmpty()

        phone.phoneAhead = DAY
        phone.driver.remindOfKeyAge()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised).containsExactly("key ending soon $made ${made + 28 * DAY}")
    }

    @Test
    fun `the reminder is due from 25 days after the key was made to the millisecond`() {
        val made = Rig.PHONE_START
        assertThat(YpsoKeyAge.reminderAt(made, null, ZoneOffset.UTC)).isEqualTo(made + 25 * DAY)
        assertThat(YpsoKeyAge.reminderAt(null, null, ZoneOffset.UTC)).isNull()
        assertThat(YpsoKeyAge.endsAt(made)).isEqualTo(made + 28 * DAY)
    }

    @Test
    fun `a day the user set is due at nine by the phone's clock, whatever the key's date, also on the day the clocks change`() {
        val warsaw = ZoneId.of("Europe/Warsaw")
        for (day in listOf(LocalDate.of(2026, 12, 24), LocalDate.of(2027, 3, 28))) {
            val nine = ZonedDateTime.of(day.year, day.monthValue, day.dayOfMonth, 9, 0, 0, 0, warsaw).toInstant().toEpochMilli()
            assertThat(YpsoKeyAge.reminderAt(null, day, warsaw)).isEqualTo(nine)
            assertThat(YpsoKeyAge.reminderAt(Rig.PHONE_START, day, warsaw)).isEqualTo(nine)
        }
    }

    /** From [Rig.PHONE_START], 06:00 on [TODAY], to nine [days] later. */
    private fun untilNine(days: Int) = days * DAY + 3 * 60 * 60_000L

    @Test
    fun `a day set for a key with no date brings the reminder once from nine that day, in its own words`() = runTest {
        val phone = Phone(this)
        phone.pair()
        assertThat(phone.driver.setKeyReminderDay(TODAY.plusDays(2))).isTrue()

        phone.phoneAhead = untilNine(2) - 1 - testScheduler.currentTime
        phone.driver.remindOfKeyAge()
        assertThat(phone.alerts.raised).isEmpty()

        phone.phoneAhead++
        phone.driver.remindOfKeyAge()
        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised).containsExactly("key reminder day came")
    }

    @Test
    fun `a set day goes before the automatic one, and names the key's dates only while its 28 days last`() = runTest {
        val phone = Phone(this)
        val made = Rig.PHONE_START - 24 * DAY
        phone.pair(createdAt = made)
        phone.driver.setKeyReminderDay(TODAY.plusDays(3))
        phone.phoneAhead = 2 * DAY
        phone.driver.remindOfKeyAge()
        assertThat(phone.alerts.raised).isEmpty()

        phone.phoneAhead = untilNine(3)
        phone.driver.remindOfKeyAge()
        phone.driver.setKeyReminderDay(TODAY.plusDays(5))
        phone.phoneAhead = untilNine(5)
        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised).containsExactly("key ending soon $made ${made + 28 * DAY}", "key ending soon withdrawn", "key reminder day came").inOrder()
    }

    @Test
    fun `setting a later day takes back the reminder that is showing, and going back to automatic brings it again`() = runTest {
        val phone = Phone(this)
        val made = Rig.PHONE_START - 26 * DAY
        phone.pair(createdAt = made)
        phone.driver.remindOfKeyAge()

        phone.driver.setKeyReminderDay(TODAY.plusDays(1))
        phone.driver.remindOfKeyAge()
        assertThat(phone.alerts.raised).containsExactly("key ending soon $made ${made + 28 * DAY}", "key ending soon withdrawn").inOrder()

        phone.driver.setKeyReminderDay(null)
        phone.driver.remindOfKeyAge()
        assertThat(phone.alerts.raised).hasSize(3)
        assertThat(phone.alerts.raised.last()).isEqualTo("key ending soon $made ${made + 28 * DAY}")
    }

    @Test
    fun `a day that could not be stored changes nothing, and none is set without a usable key`() = runTest {
        val phone = Phone(this)
        phone.pair(createdAt = Rig.PHONE_START - 26 * DAY)
        phone.driver.remindOfKeyAge()
        (phone.store as MemorySessionStore).failNext = true

        assertThat(phone.driver.setKeyReminderDay(TODAY.plusDays(1))).isFalse()
        assertThat(phone.driver.keyReminderDay).isNull()
        assertThat(phone.alerts.raised).hasSize(1)

        phone.rig.pump.expireKey()
        assertThat(phone.driver.readStatus()).isEqualTo(StatusRead.KeyRejected)
        assertThat(phone.driver.setKeyReminderDay(TODAY.plusDays(1))).isFalse()
    }

    @Test
    fun `a key with no date brings no reminder`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.phoneAhead = 60 * DAY

        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised).isEmpty()
    }

    @Test
    fun `the reminder is withdrawn when a new key is verified, and a new key with no date brings none`() = runTest {
        val phone = Phone(this)
        phone.pair(createdAt = Rig.PHONE_START - 26 * DAY)
        phone.driver.remindOfKeyAge()
        val new = phone.rig.pump.exchangeKey(Random(8))

        assertThat(phone.driver.offerKey(new)).isEqualTo(KeyOffer.Pending)
        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)
        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised.drop(1)).containsExactly("key ending soon withdrawn")
    }

    @Test
    fun `the reminder is withdrawn when the pump rejects the key`() = runTest {
        val phone = Phone(this)
        phone.pair(createdAt = Rig.PHONE_START - 26 * DAY)
        phone.driver.remindOfKeyAge()
        phone.rig.pump.expireKey()

        assertThat(phone.driver.readStatus()).isEqualTo(StatusRead.KeyRejected)
        phone.driver.remindOfKeyAge()

        assertThat(phone.alerts.raised.drop(1)).containsExactly("key rejected", "key ending soon withdrawn").inOrder()
    }

    @Test
    fun `the reminder is withdrawn when the pump is removed`() = runTest {
        val phone = Phone(this)
        phone.pair(createdAt = Rig.PHONE_START - 26 * DAY)
        phone.driver.remindOfKeyAge()

        phone.driver.forgetPump()

        assertThat(phone.alerts.raised.drop(1)).containsExactly("key ending soon withdrawn")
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
    fun `a read at 0 U after one above sounds the cartridge alarm, and the next read at 0 U does not`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.driver.readStatus()
        assertThat(phone.alerts.raised).isEmpty()

        assertThat(phone.rig.emulator.raise(EmulatedAlarm.EMPTY_RESERVOIR)).isTrue()
        phone.driver.readStatus()
        assertThat(phone.driver.reading.value!!.status.reservoir).isEqualTo(Reservoir.Level(0))
        assertThat(phone.alerts.raised).containsExactly("cartridge empty")

        phone.driver.readStatus()
        assertThat(phone.alerts.raised).containsExactly("cartridge empty")
    }

    @Test
    fun `a pump paired at 0 U sounds the cartridge alarm at its key check, and its next read does not`() = runTest {
        val phone = Phone(this)
        assertThat(phone.rig.emulator.raise(EmulatedAlarm.EMPTY_RESERVOIR)).isTrue()
        phone.pair()
        assertThat(phone.alerts.raised).containsExactly("cartridge empty")

        phone.driver.readStatus()
        assertThat(phone.alerts.raised).containsExactly("cartridge empty")
    }

    @Test
    fun `a level the pump does not know sounds no cartridge alarm`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.rig.emulator.reboot()
        phone.connect()
        phone.driver.readStatus()
        assertThat(phone.driver.reading.value!!.status.reservoir).isEqualTo(Reservoir.Unknown)
        assertThat(phone.alerts.raised).isEmpty()
    }

    @Test
    fun `forgetting the pump erases its storage`() = runTest {
        val phone = Phone(this)
        phone.pair()

        assertThat(phone.driver.forgetPump()).isTrue()

        assertThat((phone.store as MemorySessionStore).session).isNull()
        assertThat(phone.driver.address).isNull()
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.rig.emulator.link.value).isNotInstanceOf(app.aaps.pump.ypsopump.protocol.ble.GattLink.Ready::class.java)
    }

    @Test
    fun `an unsupported pump is named`() = runTest {
        val phone = Phone(this) { rig ->
            object : YpsoBleTransport by rig.emulator {
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead =
                    if (characteristic == YpsoCharacteristic.SUPERVISOR_SOFTWARE_VERSION) GattRead.Value("V05.00.51".toByteArray() + 0)
                    else rig.emulator.read(characteristic)
            }
        }
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)

        assertThat(phone.connect()).isFalse()
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.UNSUPPORTED)
        assertThat(phone.connect()).isFalse()
        assertThat(phone.connect()).isFalse()

        assertThat(phone.connects).hasSize(3)
        assertThat(phone.alerts.raised).containsExactly("unsupported")
    }

    @Test
    fun `a key offered before a stop is neither checked nor counted after the next start`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        assertThat(phone.driver.offerKey(phone.rig.pump.key)).isEqualTo(KeyOffer.Pending)

        phone.driver.stop()
        phone.driver.start(phone.rig.address)

        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.connect()).isFalse()
        assertThat(phone.connects).isEmpty()
        assertThat(phone.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotChecked("no key offered"))
    }

    @Test
    fun `the installed key offered again is already installed and leaves nothing to check`() = runTest {
        val phone = Phone(this)
        phone.pair()
        val commits = (phone.store as MemorySessionStore).commits

        assertThat(phone.driver.offerKey(phone.rig.pump.key)).isEqualTo(KeyOffer.AlreadyInstalled)

        assertThat(phone.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotChecked("no key offered"))
        assertThat((phone.store as MemorySessionStore).commits).isEqualTo(commits)
    }

    @Test
    fun `a pump that refuses the access password with 140 drops the offered key and is not tried again`() = runTest {
        val phone = Phone(this) { rig ->
            object : YpsoBleTransport by rig.emulator {
                override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite =
                    if (characteristic == YpsoCharacteristic.ACCESS_PASSWORD) GattWrite.Status(140) else rig.emulator.write(characteristic, value)
            }
        }
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)

        repeat(3) { assertThat(phone.connect()).isFalse() }

        assertThat(phone.connects).hasSize(1)
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotChecked("no key offered"))
        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)
        assertThat(phone.alerts.raised).containsExactly("key rejected")
    }

    @Test
    fun `a connection attempt that ends after a stop and a new start leaves the new start alone`() = runTest {
        lateinit var phone: Phone
        var restarted = false
        val logger = object : AAPSLogger by AAPSLoggerTest() {
            override fun warn(tag: LTag, message: String) {
                if (restarted) return
                restarted = true
                phone.driver.stop()
                phone.driver.start(phone.rig.address)
            }
        }
        phone = Phone(this, logger = logger)
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)

        assertThat(phone.connect()).isFalse()

        assertThat(restarted).isTrue()
        assertThat(phone.driver.problem.value).isNull()
        assertThat(phone.alerts.raised).isEmpty()
    }

    @Test
    fun `stop cancels a connection attempt in progress`() = runTest {
        var cancelled = false
        val phone = Phone(this) { rig ->
            object : YpsoBleTransport by rig.emulator {
                override suspend fun connect(address: String): GattConnect = try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)
        phone.driver.connect()
        testScheduler.runCurrent()
        assertThat(phone.driver.isConnecting).isTrue()

        phone.driver.stop()
        testScheduler.runCurrent()

        assertThat(cancelled).isTrue()
        assertThat(phone.driver.isConnecting).isFalse()
    }

    @Test
    fun `a damaged session file starts as no key, and the key can be imported again without removing the pump`(@TempDir dir: File) = runTest {
        val file = File(dir, "session")
        val phone = Phone(this, FileSessionStore({ file }) { true })
        phone.pair()
        phone.driver.stop()
        file.writeText(file.readText().replace(Regex("sealed_key=.*"), "sealed_key=not*base64!"))

        phone.restart()

        assertThat(phone.driver.address).isEqualTo(phone.rig.address)
        assertThat(phone.driver.hasKey).isFalse()
        assertThat(phone.driver.isConfigured).isFalse()
        assertThat(phone.driver.offerKey(phone.rig.pump.key)).isEqualTo(KeyOffer.Pending)
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)
        phone.restart()
        assertThat(phone.driver.hasKey).isTrue()
        assertThat(phone.connect()).isTrue()
        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `a status read that ends after the pump was forgotten is not kept`() = runTest {
        val phone = Phone(this)
        phone.pair()
        phone.atClock = { phone.driver.forgetPump() }

        assertThat(phone.driver.readStatus()).isInstanceOf(StatusRead.Read::class.java)

        assertThat(phone.driver.reading.value).isNull()
    }

    @Test
    fun `a key check that ends after the pump was forgotten leaves nothing stored`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        val store = phone.store as MemorySessionStore
        var forgotten = false
        phone.driver = YpsoPumpDriver(
            phone.transport, YpsoSession(store, object : KeyVault by phone.vault {
                override fun seal(key: ByteArray): ByteArray? {
                    if (!forgotten) {
                        forgotten = true
                        phone.driver.forgetPump()
                    }
                    return phone.vault.seal(key)
                }
            }), phone.alerts, phone.logger, StandardTestDispatcher(testScheduler), FakePhoneTime(now = { 0L }, elapsed = { testScheduler.currentTime })
        )
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)
        phone.connect()

        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.NotChecked::class.java)

        assertThat(forgotten).isTrue()
        assertThat(store.session).isNull()
        assertThat(phone.driver.reading.value).isNull()
    }

    @Test
    fun `a key check that ends after a stop leaves no key in memory, and the verified key stored`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        val store = phone.store as MemorySessionStore
        var stopped = false
        phone.driver = YpsoPumpDriver(
            phone.transport, YpsoSession(store, object : KeyVault by phone.vault {
                override fun seal(key: ByteArray): ByteArray? {
                    if (!stopped) {
                        stopped = true
                        phone.driver.stop()
                    }
                    return phone.vault.seal(key)
                }
            }), phone.alerts, phone.logger, StandardTestDispatcher(testScheduler), FakePhoneTime(now = { 0L }, elapsed = { testScheduler.currentTime })
        )
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)
        phone.connect()

        phone.driver.checkOfferedKey()

        assertThat(stopped).isTrue()
        assertThat(phone.driver.address).isNull()
        assertThat(phone.driver.hasKey).isFalse()
        assertThat(phone.driver.reading.value).isNull()
        assertThat(store.session?.address).isEqualTo(phone.rig.address)
    }

    @Test
    fun `the copy of a key under check is zeroed when the check throws`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        var sealed: ByteArray? = null
        phone.driver = YpsoPumpDriver(
            phone.transport, YpsoSession(phone.store, object : KeyVault by phone.vault {
                override fun seal(key: ByteArray): ByteArray? {
                    sealed = key
                    throw IllegalStateException("keystore unavailable")
                }
            }), phone.alerts, phone.logger, StandardTestDispatcher(testScheduler), FakePhoneTime(now = { 0L }, elapsed = { testScheduler.currentTime })
        )
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)
        phone.connect()

        assertThat(runCatching { phone.driver.checkOfferedKey() }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)

        assertThat(sealed!!.all { it == 0.toByte() }).isTrue()
    }

    @Test
    fun `a key check runs for the key it was asked for and no other`() = runTest {
        val phone = Phone(this)
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(Random(4).nextBytes(32))
        val first = phone.driver.offered!!
        phone.driver.offerKey(phone.rig.pump.key)
        phone.connect()

        assertThat(phone.driver.verifyKey(first)).isInstanceOf(KeyCheck.NotChecked::class.java)
        phone.driver.dropOfferedKey(first)

        assertThat(phone.driver.isConfigured).isTrue()
        assertThat(phone.driver.hasKey).isFalse()
        assertThat((phone.store as MemorySessionStore).session).isNull()
    }

    @Test
    fun `a new key verified across a stop and a start clears the rejection that start loaded`() = runTest {
        val phone = Phone(this)
        phone.pair()
        val new = phone.rig.pump.exchangeKey(Random(8))
        assertThat(phone.driver.readStatus()).isEqualTo(StatusRead.KeyRejected)
        val store = phone.store as MemorySessionStore
        var restarted = false
        phone.driver.stop()
        phone.driver = YpsoPumpDriver(
            phone.transport, YpsoSession(store, object : KeyVault by phone.vault {
                override fun seal(key: ByteArray): ByteArray? {
                    if (!restarted && key.contentEquals(new)) {
                        restarted = true
                        phone.driver.stop()
                        phone.driver.start(phone.rig.address)
                        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)
                    }
                    return phone.vault.seal(key)
                }
            }), phone.alerts, phone.logger, StandardTestDispatcher(testScheduler), FakePhoneTime(now = { 0L }, elapsed = { testScheduler.currentTime })
        )
        phone.driver.start(phone.rig.address)
        assertThat(phone.driver.offerKey(new)).isEqualTo(KeyOffer.Pending)
        phone.connect()

        assertThat(phone.driver.checkOfferedKey()).isInstanceOf(KeyCheck.Verified::class.java)

        assertThat(restarted).isTrue()
        assertThat(phone.driver.hasKey).isTrue()
        assertThat(phone.driver.problem.value).isNull()
    }

    @Test
    fun `a connection refused with 140 keeps a key offered after the attempt began`() = runTest {
        lateinit var phone: Phone
        val other = Random(9).nextBytes(32)
        phone = Phone(this) { rig ->
            object : YpsoBleTransport by rig.emulator {
                override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite {
                    if (characteristic != YpsoCharacteristic.ACCESS_PASSWORD) return rig.emulator.write(characteristic, value)
                    assertThat(phone.driver.offerKey(other)).isEqualTo(KeyOffer.Pending)
                    return GattWrite.Status(140)
                }
            }
        }
        phone.rig.bond()
        phone.driver.start(phone.rig.address)
        phone.driver.offerKey(phone.rig.pump.key)

        assertThat(phone.connect()).isFalse()

        assertThat(phone.driver.problem.value).isEqualTo(YpsoProblem.KEY_REJECTED)
        assertThat(phone.driver.offered).isNotNull()
        assertThat(phone.driver.isConfigured).isTrue()
    }

    private companion object {

        const val DAY = 24 * 60 * 60_000L
        val TODAY: LocalDate = LocalDate.of(2026, 12, 15)
    }
}
