package app.aaps.pump.ypsopump.session

import app.aaps.pump.ypsopump.MemorySessionStore
import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.TestVault
import app.aaps.pump.ypsopump.link.EncryptedWrite
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.LinkOpen
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.CounterTail
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoEnvelope
import app.aaps.pump.ypsopump.protocol.YpsoWriteStatus
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.writeMessage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.random.Random

class YpsoSessionCountersTest {

    private val select = YpsoCharacteristic.EVENT_INDEX

    @Test
    fun `the first write of a new key holder clears the pump's floor it does not know`() = runTest {
        val rig = Rig(this)
        rig.pair()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
    }

    @Test
    fun `the write counter is committed before the write goes out`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val commits = rig.store.commits
        rig.store.failing = true
        val commands = rig.commands()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isInstanceOf(EncryptedWrite.NotSent::class.java)
        assertThat(rig.commands()).isEqualTo(commands)
        assertThat(rig.store.commits).isEqualTo(commits)
    }

    @Test
    fun `a process restart after the counter commit and before the write leaves no counter to reuse`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val committed = (rig.session.seal(Rig.SELECT_NEWEST) as Sealed.Message).counter

        rig.restart()
        rig.open()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(rig.store.session!!.writeCounter).isGreaterThan(committed)
    }

    @Test
    fun `a process restart after the write went out and before its result was taken does not reuse its counter`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val sent = rig.session.seal(Rig.SELECT_NEWEST) as Sealed.Message
        assertThat(rig.transport.writeMessage(select, sent.envelope)).isEqualTo(MessageWrite.Accepted)

        rig.restart()
        rig.open()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
    }

    @Test
    fun `after a 139 nothing is sent again, and the next write uses a higher counter`() = runTest {
        val rig = Rig(this)
        rig.pair()
        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        val ours = rig.store.session!!.writeCounter
        val reboot = rig.store.session!!.rebootCounter
        assertThat(rig.otherHolderSelects(ours + YpsoSession.FLOOR_JUMP / 2, reboot)).isEqualTo(MessageWrite.Accepted)
        rig.open()
        rig.link.readStatus()
        val commands = rig.commands()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Refused(YpsoWriteStatus.COUNTER_BELOW_FLOOR))
        assertThat(rig.commands()).isEqualTo(commands + 1)

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(rig.store.session!!.writeCounter).isGreaterThan(ours + YpsoSession.FLOOR_JUMP / 2)
    }

    @Test
    fun `a 139 that a restart separates from the next write still raises it`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.link.write(select, Rig.SELECT_NEWEST)
        val ours = rig.store.session!!.writeCounter
        rig.otherHolderSelects(ours + YpsoSession.FLOOR_JUMP / 2, rig.store.session!!.rebootCounter)
        rig.open()
        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Refused(YpsoWriteStatus.COUNTER_BELOW_FLOOR))

        rig.restart()
        rig.open()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
    }

    @Test
    fun `a reboot needs no extra write, and the counter goes on rising`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.link.write(select, Rig.SELECT_NEWEST)
        val before = rig.store.session!!.writeCounter
        rig.emulator.reboot()
        rig.open()
        assertThat((rig.link.readStatus() as StatusRead.Read).rebooted).isTrue()
        val commands = rig.commands()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)

        assertThat(rig.commands()).isEqualTo(commands + 1)
        assertThat(rig.store.session!!.writeCounter).isEqualTo(before + 1)
    }

    @Test
    fun `the first write of a link carries the reboot counter of a pump that rebooted while the app was away`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.link.write(select, Rig.SELECT_NEWEST)
        val stale = rig.store.session!!.rebootCounter
        rig.restart()
        rig.emulator.reboot()
        rig.open()

        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(rig.store.session!!.rebootCounter).isEqualTo(stale + 1)
    }

    @Test
    fun `a new key keeps the write counter rising`() = runTest {
        val rig = Rig(this)
        rig.pair()
        rig.link.write(select, Rig.SELECT_NEWEST)
        val before = rig.store.session!!.writeCounter
        val newKey = rig.pump.exchangeKey(Random(9))
        assertThat(rig.link.readStatus()).isEqualTo(StatusRead.KeyRejected)
        testScheduler.advanceTimeBy(1)
        assertThat(rig.open()).isInstanceOf(LinkOpen.Ready::class.java)

        assertThat(rig.link.checkKey(rig.address, newKey)).isInstanceOf(KeyCheck.Verified::class.java)

        assertThat(rig.store.session!!.writeCounter).isAtLeast(before)
        assertThat(rig.store.session!!.keyRejected).isFalse()
        assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(rig.store.session!!.writeCounter).isGreaterThan(before)
    }

    @Test
    fun `a replayed response is not taken`() {
        val store = MemorySessionStore()
        val session = YpsoSession(store, TestVault())
        val key = Random(1).nextBytes(32)
        assertThat(session.install(ADDRESS, key, CounterTail(reboot = 4, counter = 100))).isTrue()

        assertThat(session.open(envelope(key, CounterTail(4, 100)))).isEqualTo(Opened.Stale(CounterTail(4, 100)))
        assertThat(session.open(envelope(key, CounterTail(3, 500)))).isEqualTo(Opened.Stale(CounterTail(3, 500)))
        assertThat(session.open(envelope(key, CounterTail(4, 101)))).isInstanceOf(Opened.Body::class.java)
        assertThat(session.open(envelope(key, CounterTail(4, 101)))).isEqualTo(Opened.Stale(CounterTail(4, 101)))
        assertThat(store.session!!.readFloor).isEqualTo(101)
    }

    @Test
    fun `a response whose floor cannot be stored is not used`() {
        val store = MemorySessionStore()
        val session = YpsoSession(store, TestVault())
        val key = Random(1).nextBytes(32)
        session.install(ADDRESS, key, CounterTail(4, 100))
        store.failing = true

        assertThat(session.open(envelope(key, CounterTail(4, 101)))).isEqualTo(Opened.NotStored)
        store.failing = false
        assertThat(session.open(envelope(key, CounterTail(4, 101)))).isInstanceOf(Opened.Body::class.java)
    }

    @Test
    fun `the session of another pump, or a key the vault cannot open, is not used`() {
        val store = MemorySessionStore()
        val vault = TestVault()
        YpsoSession(store, vault).install(ADDRESS, Random(1).nextBytes(32), CounterTail(4, 100))

        assertThat(YpsoSession(store, vault).load("EC:2A:F0:00:00:02")).isFalse()
        assertThat(YpsoSession(store, vault).load(ADDRESS)).isTrue()
        vault.lost = true
        assertThat(YpsoSession(store, vault).load(ADDRESS)).isFalse()
    }

    @Test
    fun `forget leaves nothing usable in memory and keeps storage, erase removes storage`() {
        val store = MemorySessionStore()
        val session = YpsoSession(store, TestVault())
        val key = Random(1).nextBytes(32)
        session.install(ADDRESS, key, CounterTail(4, 100))

        session.forget()
        assertThat(session.hasKey).isFalse()
        assertThat(session.seal(Rig.SELECT_NEWEST)).isEqualTo(Sealed.NoKey)
        assertThat(store.session).isNotNull()

        assertThat(session.load(ADDRESS)).isTrue()
        assertThat(session.erase()).isTrue()
        assertThat(store.session).isNull()
        assertThat(session.hasKey).isFalse()
    }

    private fun envelope(key: ByteArray, tail: CounterTail): ByteArray =
        (YpsoEnvelope.seal(key, ByteArray(20), tail) as YpsoEncoding.Ok).value

    private companion object {

        const val ADDRESS = "EC:2A:F0:00:00:01"
    }

    @Test
    fun `a write counter that would pass the largest value is refused and not stored`() = runTest {
        val rig = Rig(this)
        rig.pair()
        val nearEnd = listOf(
            rig.store.session!!.copy(writeCounter = Long.MAX_VALUE - YpsoSession.FLOOR_JUMP + 1, floorUnknown = true),
            rig.store.session!!.copy(writeCounter = Long.MAX_VALUE, floorUnknown = false)
        )
        for (stored in nearEnd) {
            rig.store.session = stored
            rig.restart()
            rig.open()
            assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.Read::class.java)
            val commands = rig.commands()

            assertThat(rig.session.seal(Rig.SELECT_NEWEST)).isInstanceOf(Sealed.Refused::class.java)
            assertThat(rig.link.write(select, Rig.SELECT_NEWEST)).isInstanceOf(EncryptedWrite.NotSent::class.java)

            assertThat(rig.store.session!!.writeCounter).isEqualTo(stored.writeCounter)
            assertThat(rig.commands()).isEqualTo(commands)
        }
    }
}
