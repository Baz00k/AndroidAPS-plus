package app.aaps.pump.ypsopump.link

import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.random.Random

class YpsoLinkTest {

    @Test
    fun `pairing bonds, connects and installs the key only after the pump answered under it`() = runTest {
        val rig = Rig(this)
        assertThat(rig.open()).isEqualTo(LinkOpen.NotBonded)
        rig.bond()
        assertThat(rig.open()).isEqualTo(LinkOpen.Ready(YpsoLink.SUPPORTED_FIRMWARE))
        assertThat(rig.store.session).isNull()

        val check = rig.link.checkKey(rig.address, rig.pump.key)

        assertThat(check).isInstanceOf(KeyCheck.Verified::class.java)
        assertThat(rig.session.isKey(rig.pump.key)).isTrue()
        assertThat(rig.store.session!!.address).isEqualTo(rig.address)
        assertThat(rig.store.session!!.sealedKey).isNotEqualTo(rig.pump.key)
        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `a wrong key is not installed`() = runTest {
        val rig = Rig(this)
        rig.bond()
        rig.open()

        assertThat(rig.link.checkKey(rig.address, Random(3).nextBytes(32))).isEqualTo(KeyCheck.NotAccepted)

        assertThat(rig.store.session).isNull()
        assertThat(rig.session.hasKey).isFalse()
    }

    @Test
    fun `the status read reports mode, reservoir, battery and the running temporary basal`() = runTest {
        val rig = Rig(this)
        rig.pair()

        val running = rig.link.readStatus() as StatusRead.Read
        assertThat(running.status.mode).isEqualTo(PumpMode.RUNNING)
        assertThat((running.status.reservoir as Reservoir.Level).centiUnits).isIn(15_900L..16_000L)
        assertThat(running.status.batteryBars).isEqualTo(3)
        assertThat(running.status.tempBasalPercent).isEqualTo(100)
        assertThat(running.status.tempBasalMinutesRemaining).isEqualTo(0)

        val tempBasal = (YpsoCommands.startTempBasal(150, 60) as YpsoEncoding.Ok).value
        val reboot = rig.store.session!!.rebootCounter
        assertThat(rig.otherHolderWrites(YpsoCharacteristic.TEMP_BASAL_START_STOP, tempBasal, 1L shl 40, reboot)).isEqualTo(MessageWrite.Accepted)
        testScheduler.advanceTimeBy(2_000)
        rig.open()
        val temp = rig.link.readStatus() as StatusRead.Read
        assertThat(temp.status.tempBasalPercent).isEqualTo(150)
        assertThat(temp.status.tempBasalMinutesRemaining).isEqualTo(59)

        rig.pump.suspendOnPump(true)
        val stopped = rig.link.readStatus() as StatusRead.Read
        assertThat(stopped.status.mode).isEqualTo(PumpMode.STOPPED)
        assertThat(stopped.status.basalCentiUnitsPerHour).isEqualTo(0)
    }

    @Test
    fun `code 140 rejects the key, closes the link and is stored`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.pump.expireKey()

        assertThat(rig.link.readStatus()).isEqualTo(StatusRead.KeyRejected)

        assertThat(rig.link.isReady).isFalse()
        assertThat(rig.store.session!!.keyRejected).isTrue()
        rig.restart()
        assertThat(rig.session.keyRejected).isTrue()
    }

    @Test
    fun `a key exchange by another app rejects the key`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.pump.exchangeKey(Random(5))

        assertThat(rig.link.readStatus()).isEqualTo(StatusRead.KeyRejected)
        assertThat(rig.store.session!!.keyRejected).isTrue()
    }

    @Test
    fun `a reboot is adopted from the first response and the level reads unknown`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val before = rig.store.session!!.rebootCounter

        rig.emulator.reboot()
        assertThat(rig.link.isReady).isFalse()
        rig.open()
        val first = rig.link.readStatus() as StatusRead.Read

        assertThat(first.rebooted).isTrue()
        assertThat(first.status.reservoir).isEqualTo(Reservoir.Unknown)
        assertThat(first.status.mode).isEqualTo(PumpMode.STOPPED)
        assertThat(rig.store.session!!.rebootCounter).isEqualTo(before + 1)
        assertThat(rig.store.session!!.readFloor).isEqualTo(1)
        assertThat((rig.link.readStatus() as StatusRead.Read).rebooted).isFalse()
    }

    @Test
    fun `a link lost in the middle of a read reads nothing, and the next link reads again`() = runTest {
        var breakAt = -1
        var frames = 0
        lateinit var rig: Rig
        rig = Rig(this, wrap = { inner ->
            object : YpsoBleTransport by inner {
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead {
                    if (characteristic == YpsoCharacteristic.EXTENDED_READ && ++frames == breakAt) inner.breakLink()
                    return inner.read(characteristic)
                }
            }
        })
        rig.pair()
        frames = 0
        breakAt = 2

        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.NotRead::class.java)
        assertThat(rig.link.isReady).isFalse()

        breakAt = -1
        assertThat(rig.open()).isInstanceOf(LinkOpen.Ready::class.java)
        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.Read::class.java)
    }

    @Test
    fun `a pump out of range fails the read within the timeout`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.emulator.setOutOfRange(true)
        val started = testScheduler.currentTime

        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.NotRead::class.java)

        assertThat(testScheduler.currentTime - started).isAtMost(YpsoLink.OPERATION_TIMEOUT_MILLIS)
        assertThat(rig.link.isReady).isFalse()
        assertThat(rig.open()).isInstanceOf(LinkOpen.Failed::class.java)
    }

    @Test
    fun `every operation ends within its timeout even when the transport never answers`() = runTest {
        var hang = false
        val rig = Rig(this, wrap = { inner ->
            object : YpsoBleTransport by inner {
                override suspend fun connect(address: String): GattConnect = if (hang) awaitCancellation() else inner.connect(address)
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead =
                    if (hang && characteristic == YpsoCharacteristic.SYSTEM_STATUS) awaitCancellation() else inner.read(characteristic)
            }
        })
        rig.pair()
        hang = true
        var started = testScheduler.currentTime

        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.NotRead::class.java)
        assertThat(testScheduler.currentTime - started).isEqualTo(YpsoLink.OPERATION_TIMEOUT_MILLIS)
        assertThat(rig.link.isReady).isFalse()

        started = testScheduler.currentTime
        assertThat(rig.open()).isEqualTo(LinkOpen.Failed("connect timed out"))
        assertThat(testScheduler.currentTime - started).isEqualTo(YpsoLink.CONNECT_TIMEOUT_MILLIS)
    }

    @Test
    fun `a lost status answer reads nothing and moves no floor`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val floor = rig.store.session!!.readFloor
        rig.emulator.loseAnswer(app.aaps.core.interfaces.pump.emulator.EmulatedCommand.STATUS)

        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.NotRead::class.java)
        assertThat(rig.store.session!!.readFloor).isEqualTo(floor)
    }

    @Test
    fun `a lost bond is named, and bonding again keeps the key and the counters`() = runTest {
        val rig = Rig(this)
        rig.pair()
        assertThat(rig.link.write(YpsoCharacteristic.EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        val kept = rig.store.session!!
        rig.link.close()
        rig.emulator.adapter.removeBond(rig.address)

        assertThat(rig.open()).isEqualTo(LinkOpen.NotBonded)

        rig.bond()
        testScheduler.advanceTimeBy(YpsoLink.PACING_MILLIS)
        assertThat(rig.open()).isInstanceOf(LinkOpen.Ready::class.java)
        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.Read::class.java)
        assertThat(rig.session.isKey(rig.pump.key)).isTrue()
        assertThat(rig.store.session!!.writeCounter).isEqualTo(kept.writeCounter)
        assertThat(rig.store.session!!.readFloor).isGreaterThan(kept.readFloor)
        assertThat(rig.link.write(YpsoCharacteristic.EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
    }

    @Test
    fun `an operation is not run on a link that another caller opened in its place`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.emulator.breakLink()
        assertThat(rig.emulator.connect(rig.address)).isInstanceOf(GattConnect.Ready::class.java)
        val commands = rig.commands()

        assertThat(rig.link.readStatus()).isEqualTo(StatusRead.NotConnected)
        assertThat(rig.link.write(YpsoCharacteristic.EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.NotConnected)
        assertThat(rig.commands()).isEqualTo(commands)
    }

    @Test
    fun `fast connect failures are paced`() = runTest {
        val attempts = mutableListOf<Long>()
        lateinit var rig: Rig
        rig = Rig(this, wrap = { inner ->
            object : YpsoBleTransport by inner {
                override suspend fun connect(address: String): GattConnect {
                    attempts += testScheduler.currentTime
                    return inner.connect(address)
                }
            }
        })

        assertThat(rig.open()).isEqualTo(LinkOpen.NotBonded)
        assertThat(rig.open()).isEqualTo(LinkOpen.NotBonded)

        assertThat(attempts[1] - attempts[0]).isAtLeast(YpsoLink.PACING_MILLIS)
    }

    @Test
    fun `a pump on firmware this driver was not written for is not used`() = runTest {
        val rig = Rig(this, wrap = { inner ->
            object : YpsoBleTransport by inner {
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead =
                    if (characteristic == YpsoCharacteristic.MASTER_SOFTWARE_VERSION) GattRead.Value("V05.02.03".toByteArray() + 0)
                    else inner.read(characteristic)
            }
        })
        rig.bond()

        assertThat(rig.open()).isInstanceOf(LinkOpen.Unsupported::class.java)
        assertThat(rig.link.isReady).isFalse()
        assertThat(rig.emulator.link.value).isNotInstanceOf(GattLink.Ready::class.java)
    }

    @Test
    fun `a control service version this driver was not written for is not used`() = runTest {
        val rig = Rig(this, wrap = { inner ->
            object : YpsoBleTransport by inner {
                override suspend fun read(characteristic: YpsoCharacteristic): GattRead =
                    if (characteristic == YpsoCharacteristic.CONTROL_SERVICE_VERSION) GattRead.Value("1.4".toByteArray() + 0)
                    else inner.read(characteristic)
            }
        })
        rig.bond()

        assertThat(rig.open()).isInstanceOf(LinkOpen.Unsupported::class.java)
    }
}
