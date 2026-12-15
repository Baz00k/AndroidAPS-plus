package app.aaps.pump.ypsopump.link

import app.aaps.pump.ypsopump.Rig
import app.aaps.pump.ypsopump.WireLog
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_INDEX
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.TEMP_BASAL_START_STOP
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoWriteStatus
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class YpsoLinkWriteTest {

    private val tempBasal = (YpsoCommands.startTempBasal(150, 30) as YpsoEncoding.Ok).value

    private class Wired(val rig: Rig, val wire: WireLog)

    /** Paired, one selector write accepted, then a new link: the pump's floor is the session's counter. */
    private suspend fun TestScope.wired(): Wired {
        val rig = Rig(this, wrap = ::WireLog)
        rig.pair()
        assertThat(rig.link.write(EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        rig.open()
        return Wired(rig, rig.transport as WireLog).also { it.wire.clear() }
    }

    private fun Rig.tempBasalPercent(): Int? = emulator.state().tempBasal?.percent

    @Test
    fun `a command write as the first write of a link goes out once, after the gate's selector write`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        val ours = rig.store.session!!.writeCounter

        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isEqualTo(EncryptedWrite.Accepted)

        assertThat(wire.characteristics).containsExactly(EVENT_INDEX, TEMP_BASAL_START_STOP).inOrder()
        assertThat(wire.counters).containsExactly(ours + 1, ours + 2).inOrder()
        assertThat(rig.tempBasalPercent()).isEqualTo(150)
        wire.clear()
        assertThat(rig.link.write(TEMP_BASAL_START_STOP, YpsoCommands.stopTempBasal())).isEqualTo(EncryptedWrite.Accepted)
        assertThat(wire.characteristics).containsExactly(TEMP_BASAL_START_STOP)
    }

    @Test
    fun `a clock write is a command write and is gated`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }

        rig.link.write(YpsoCharacteristic.SYSTEM_TIME, byteArrayOf(6, 0, 0))

        assertThat(wire.characteristics).containsExactly(EVENT_INDEX, YpsoCharacteristic.SYSTEM_TIME).inOrder()
    }

    @Test
    fun `a write to any selector refused with 139 is sent again, and a command write is not`() = runTest {
        val selectors = listOf(EVENT_INDEX, YpsoCharacteristic.ALARM_INDEX, YpsoCharacteristic.SYSTEM_HISTORY_INDEX, YpsoCharacteristic.SETTING_ID)
        for (characteristic in selectors + TEMP_BASAL_START_STOP) {
            val (rig, wire) = wired().let { it.rig to it.wire }
            assertThat(rig.link.write(EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
            wire.clear()
            wire.answer = { if (wire.sends.size == 1) GattWrite.Status(YpsoWriteStatus.COUNTER_BELOW_FLOOR.code) else null }

            val result = rig.link.write(characteristic, if (characteristic == TEMP_BASAL_START_STOP) tempBasal else Rig.SELECT_NEWEST)

            if (characteristic in selectors) {
                assertThat(wire.characteristics).containsExactly(characteristic, characteristic)
                assertThat(result).isNotInstanceOf(EncryptedWrite.Unknown::class.java)
            } else {
                assertThat(wire.characteristics).containsExactly(characteristic)
                assertThat(result).isInstanceOf(EncryptedWrite.Unknown::class.java)
            }
        }
    }

    @Test
    fun `with the floor raised, the search happens on the gate and the command goes out once`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        val ours = rig.store.session!!.writeCounter
        rig.otherHolderSelects(ours + 1_000, rig.store.session!!.rebootCounter)
        rig.open()

        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isEqualTo(EncryptedWrite.Accepted)

        assertThat(wire.characteristics.dropLast(1).toSet()).containsExactly(EVENT_INDEX)
        assertThat(wire.characteristics.count { it == TEMP_BASAL_START_STOP }).isEqualTo(1)
        assertThat(wire.characteristics.last()).isEqualTo(TEMP_BASAL_START_STOP)
        assertThat(wire.sends.size).isGreaterThan(2)
        assertThat(wire.counters.last()).isEqualTo(wire.counters[wire.counters.size - 2] + 1)
        assertThat(rig.tempBasalPercent()).isEqualTo(150)
        wire.assertNoCounterRepeated()
    }

    @Test
    fun `a gate that ends with another code, an unknown outcome or 32 refusals sends no command`() = runTest {
        val endings = listOf(
            GattWrite.Status(YpsoWriteStatus.VALUE_INVALID.code) to EncryptedWrite.GateNotPassed(EncryptedWrite.Refused(YpsoWriteStatus.VALUE_INVALID)),
            GattWrite.Status(UNLISTED_STATUS) to null,
            GattWrite.Status(YpsoWriteStatus.COUNTER_BELOW_FLOOR.code) to EncryptedWrite.GateNotPassed(EncryptedWrite.FloorNotFound)
        )
        for ((answer, expected) in endings) {
            val (rig, wire) = wired().let { it.rig to it.wire }
            wire.answer = { if (it.characteristic == EVENT_INDEX) answer else null }

            val result = rig.link.write(TEMP_BASAL_START_STOP, tempBasal)

            if (expected != null) assertThat(result).isEqualTo(expected)
            else assertThat((result as EncryptedWrite.GateNotPassed).gate).isInstanceOf(EncryptedWrite.Unknown::class.java)
            assertThat(wire.characteristics).doesNotContain(TEMP_BASAL_START_STOP)
            assertThat(rig.tempBasalPercent()).isNull()
        }
    }

    @Test
    fun `a gate whose counter cannot be stored sends nothing`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        assertThat(rig.link.readStatus()).isInstanceOf(StatusRead.Read::class.java)
        rig.store.failing = true

        val result = rig.link.write(TEMP_BASAL_START_STOP, tempBasal)

        assertThat((result as EncryptedWrite.GateNotPassed).gate).isInstanceOf(EncryptedWrite.NotSent::class.java)
        assertThat(wire.sends).isEmpty()
        assertThat(rig.tempBasalPercent()).isNull()
    }

    @Test
    fun `a 139 on a command write after an accepted write is not sent again and reads as unknown`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        assertThat(rig.link.write(EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        wire.clear()
        wire.answer = { if (it.characteristic == TEMP_BASAL_START_STOP) GattWrite.Status(YpsoWriteStatus.COUNTER_BELOW_FLOOR.code) else null }

        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isInstanceOf(EncryptedWrite.Unknown::class.java)

        assertThat(wire.characteristics).containsExactly(TEMP_BASAL_START_STOP)
        assertThat(rig.link.isReady).isFalse()
        wire.answer = null
        rig.open()
        wire.clear()
        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(wire.characteristics).containsExactly(EVENT_INDEX, TEMP_BASAL_START_STOP).inOrder()
        wire.assertNoCounterRepeated()
    }

    @Test
    fun `a refusal with another code does not verify the floor`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        var refuse = true
        wire.answer = { if (refuse && it.characteristic == EVENT_INDEX) GattWrite.Status(YpsoWriteStatus.VALUE_INVALID.code) else null }
        assertThat(rig.link.write(EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Refused(YpsoWriteStatus.VALUE_INVALID))
        refuse = false
        wire.clear()

        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isEqualTo(EncryptedWrite.Accepted)

        assertThat(wire.characteristics).containsExactly(EVENT_INDEX, TEMP_BASAL_START_STOP).inOrder()
    }

    @Test
    fun `a pump restart found before the first write of a link stops a command write and lets a selector write go`() = runTest {
        val (rig, wire) = wired().let { it.rig to it.wire }
        val reboot = rig.session.rebootCounter!!
        rig.emulator.reboot()
        rig.open()

        assertThat(rig.link.write(TEMP_BASAL_START_STOP, tempBasal)).isEqualTo(EncryptedWrite.PumpRestarted)

        assertThat(wire.sends).isEmpty()
        assertThat(rig.tempBasalPercent()).isNull()
        assertThat(rig.session.rebootCounter).isEqualTo(reboot + 1)

        rig.emulator.reboot()
        rig.open()
        assertThat(rig.link.write(EVENT_INDEX, Rig.SELECT_NEWEST)).isEqualTo(EncryptedWrite.Accepted)
        assertThat(wire.characteristics).containsExactly(EVENT_INDEX)
        assertThat(rig.session.rebootCounter).isEqualTo(reboot + 2)
    }

    private companion object {

        const val UNLISTED_STATUS = 133
    }
}
