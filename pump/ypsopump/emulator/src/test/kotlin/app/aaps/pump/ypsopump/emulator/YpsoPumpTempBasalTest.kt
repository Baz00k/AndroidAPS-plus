package app.aaps.pump.ypsopump.emulator

import app.aaps.core.interfaces.pump.emulator.EmulatedTempBasal
import app.aaps.pump.ypsopump.protocol.HistoryEvent
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoHistory
import app.aaps.pump.ypsopump.protocol.YpsoSafeVariable
import app.aaps.pump.ypsopump.protocol.YpsoWriteStatus
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class YpsoPumpTempBasalTest {

    private suspend fun Phone.tempBasal(percent: Int, minutes: Int): MessageWrite =
        send(YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoCommands.startTempBasal(percent, minutes).ok())

    /** What the protocol module's encoder refuses to build, built the same way. */
    private suspend fun Phone.rawTempBasal(percent: Long, minutes: Long): MessageWrite =
        send(YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoSafeVariable.encode(percent).ok() + YpsoSafeVariable.encode(minutes).ok())

    private suspend fun Phone.stopTempBasal(): MessageWrite = send(YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoCommands.stopTempBasal())

    @Test
    fun `B1 a start writes its row and shows in status at the first read with the rate in effect, and a second later a minute has begun`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val before = phone.rowsWritten()
        assertThat(phone.tempBasal(150, 30)).isEqualTo(MessageWrite.Accepted)
        val first = phone.systemStatus()
        assertThat(first.tempBasalPercent).isEqualTo(150)
        assertThat(first.tempBasalMinutesRemaining).isGreaterThan(0)
        assertThat(first.basalCentiUnitsPerHour).isEqualTo(150)
        assertThat(phone.rowsWritten()).isEqualTo(before + 1)
        assertThat(YpsoHistory.classify(phone.newestRow()).ok()).isEqualTo(HistoryEvent.TempBasalStarted(150, 30))
        delay(1_000)
        assertThat(phone.systemStatus().tempBasalMinutesRemaining).isEqualTo(29)
        assertThat(phone.transport.state().tempBasal).isEqualTo(EmulatedTempBasal(null, 150))
    }

    @Test
    fun `the captured status of a running zero percent temporary basal comes out byte for byte`() = runTest {
        val phone = Phone(this)
        phone.pump.configure {
            reservoir = 3454.5
            batteryBars = 3
        }
        phone.connect()
        phone.tempBasal(0, 60)
        delay(1_000)
        assertThat(phone.read(YpsoCharacteristic.SYSTEM_STATUS).toHex()).isEqualTo("0a7e0d00000300000000000000003b000000d660")
    }

    @Test
    fun `status shows the scheduled rate scaled by the percent, as captured`() = runTest {
        val phone = Phone(this)
        phone.pump.configure {
            programA.fill(60)
            // Between two pulses: the level reads in whole centi-units.
            reservoir = 4105.5
            batteryBars = 2
        }
        phone.connect()
        phone.tempBasal(130, 145)
        delay(1_000)
        assertThat(phone.read(YpsoCharacteristic.SYSTEM_STATUS).toHex()).isEqualTo("0a09100000024e00000082000000900000007a96")
    }

    @Test
    fun `a start while one runs gets 134, since there is no replace, and changes nothing`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.tempBasal(150, 30)
        val rows = phone.rowsWritten()
        assertThat(phone.tempBasal(50, 60)).isEqualTo(MessageWrite.FinalFrameStatus(YpsoWriteStatus.TEMP_BASAL_RUNNING))
        assertThat(phone.rowsWritten()).isEqualTo(rows)
        delay(1_000)
        assertThat(phone.systemStatus().tempBasalPercent).isEqualTo(150)
    }

    @Test
    fun `a start in Stop gets 135, starts nothing and writes no row`() = runTest {
        val phone = Phone(this)
        phone.pump.suspendOnPump(true)
        phone.connect()
        val rows = phone.rowsWritten()
        assertThat(phone.tempBasal(150, 30)).isEqualTo(MessageWrite.FinalFrameStatus(YpsoWriteStatus.PUMP_STOPPED))
        assertThat(phone.rowsWritten()).isEqualTo(rows)
        delay(1_000)
        val status = phone.systemStatus()
        assertThat(status.mode).isEqualTo(PumpMode.STOPPED)
        assertThat(status.tempBasalPercent).isEqualTo(100)
        assertThat(status.basalCentiUnitsPerHour).isEqualTo(0)
    }

    @Test
    fun `the range is 0 to 500 percent and 15 to 1440 minutes, and a value outside it gets 130 with no effect, also while one runs`() = runTest {
        val phone = Phone(this)
        phone.connect()
        suspend fun refused() {
            val rows = phone.rowsWritten()
            for ((percent, minutes) in listOf(510L to 30L, 150L to 1L, 150L to 14L, 150L to 1455L)) {
                assertWithMessage("$percent % for $minutes min").that(phone.rawTempBasal(percent, minutes).code).isEqualTo(130)
            }
            assertThat(phone.rowsWritten()).isEqualTo(rows)
        }
        refused()
        assertThat(phone.transport.state().tempBasal).isNull()
        assertThat(phone.rawTempBasal(500, 15).code).isEqualTo(0)
        refused()
        assertThat(phone.transport.state().tempBasal).isEqualTo(EmulatedTempBasal(null, 500))
        phone.stopTempBasal()
        assertThat(phone.rawTempBasal(0, 1440).code).isEqualTo(0)
    }

    @Test
    fun `B2 a stop ends a running one at once, rewriting its row in place, as does 100 percent, and is harmless when none runs`() = runTest {
        val phone = Phone(this)
        phone.connect()
        assertThat(phone.stopTempBasal()).isEqualTo(MessageWrite.Accepted)
        phone.tempBasal(150, 30)
        val started = phone.newestRow()
        delay(3 * 60_000L + 5_000)
        assertThat(phone.stopTempBasal()).isEqualTo(MessageWrite.Accepted)
        val status = phone.systemStatus()
        assertThat(status.tempBasalPercent).isEqualTo(100)
        assertThat(status.tempBasalMinutesRemaining).isEqualTo(0)
        assertThat(status.basalCentiUnitsPerHour).isEqualTo(100)
        val ended = phone.newestRow()
        assertThat(ended.sequence).isEqualTo(started.sequence)
        assertThat(ended.pumpSeconds).isEqualTo(started.pumpSeconds)
        assertThat(YpsoHistory.classify(ended).ok()).isEqualTo(HistoryEvent.TempBasalEnded(150, 3))
        assertThat(phone.transport.state().tempBasal).isNull()

        assertThat(phone.tempBasal(50, 30)).isEqualTo(MessageWrite.Accepted)
        assertThat(phone.rawTempBasal(100, 30)).isEqualTo(MessageWrite.Accepted)
        assertThat(phone.transport.state().tempBasal).isNull()
        assertThat(YpsoHistory.classify(phone.newestRow()).ok()).isEqualTo(HistoryEvent.TempBasalEnded(50, 0))
    }

    @Test
    fun `at its end the row becomes an end with the requested minutes, by the clock alone`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.tempBasal(150, 30)
        val started = phone.newestRow()
        delay(30 * 60_000L + 1_000)
        val ended = phone.rows(2).first { it.sequence == started.sequence }
        assertThat(YpsoHistory.classify(ended).ok()).isEqualTo(HistoryEvent.TempBasalEnded(150, 30))
        assertThat(phone.systemStatus().tempBasalPercent).isEqualTo(100)
    }

    @Test
    fun `a pump Stop ends it, rewriting its row before the Stop row, and shows in status at once, and Run does not restore it`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.tempBasal(150, 30)
        val started = phone.newestRow()
        delay(2 * 60_000L)
        phone.transport.suspendOnPump(true)
        val stopped = phone.systemStatus()
        assertThat(stopped.tempBasalPercent).isEqualTo(100)
        assertThat(stopped.basalCentiUnitsPerHour).isEqualTo(0)
        val (stop, ended) = phone.rows(2)
        assertThat(YpsoHistory.classify(stop).ok()).isEqualTo(HistoryEvent.PumpStopped)
        assertThat(stop.sequence).isEqualTo(started.sequence + 1)
        assertThat(ended.sequence).isEqualTo(started.sequence)
        assertThat(YpsoHistory.classify(ended).ok()).isEqualTo(HistoryEvent.TempBasalEnded(150, 2))

        phone.transport.suspendOnPump(false)
        assertThat(YpsoHistory.classify(phone.newestRow()).ok()).isEqualTo(HistoryEvent.PumpRunning)
        delay(1_000)
        val status = phone.systemStatus()
        assertThat(status.mode).isEqualTo(PumpMode.RUNNING)
        assertThat(status.tempBasalPercent).isEqualTo(100)
        assertThat(phone.transport.state().tempBasal).isNull()
    }

    @Test
    fun `one started on the menu writes its row and ends by the clock like one started over Bluetooth`() = runTest {
        val phone = Phone(this)
        phone.connect()
        assertThat(phone.pump.tempBasalOnPump(150, 30)).isTrue()
        val started = phone.newestRow()
        assertThat(YpsoHistory.classify(started).ok()).isEqualTo(HistoryEvent.TempBasalStarted(150, 30))
        assertThat(phone.pump.tempBasalOnPump(50, 30)).isFalse()

        delay(30 * 60_000L + 1_000)
        val ended = phone.rows(2).first { it.sequence == started.sequence }
        assertThat(YpsoHistory.classify(ended).ok()).isEqualTo(HistoryEvent.TempBasalEnded(150, 30))
        assertThat(ended.pumpSeconds).isEqualTo(started.pumpSeconds)
    }

    @Test
    fun `a cancel on the menu ends it, its row with the minutes elapsed, and is refused when none runs`() = runTest {
        val phone = Phone(this)
        phone.connect()
        assertThat(phone.pump.cancelTempBasalOnPump()).isFalse()
        phone.tempBasal(150, 30)
        val started = phone.newestRow()
        delay(7 * 60_000L + 30_000L)
        val before = phone.rowsWritten()

        assertThat(phone.pump.cancelTempBasalOnPump()).isTrue()

        assertThat(phone.rowsWritten()).isEqualTo(before)
        val ended = phone.newestRow()
        assertThat(ended.sequence).isEqualTo(started.sequence)
        assertThat(ended.pumpSeconds).isEqualTo(started.pumpSeconds)
        assertThat(YpsoHistory.classify(ended).ok()).isEqualTo(HistoryEvent.TempBasalEnded(150, 7))
        assertThat(phone.systemStatus().tempBasalPercent).isEqualTo(100)
        assertThat(phone.transport.state().tempBasal).isNull()
        assertThat(phone.pump.cancelTempBasalOnPump()).isFalse()
    }

    @Test
    fun `the menu offers 0 to 200 percent in 10 percent steps and 15-minute steps, and nothing in Stop`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val before = phone.rowsWritten()
        assertThat(phone.pump.tempBasalOnPump(210, 30)).isFalse()
        assertThat(phone.pump.tempBasalOnPump(155, 30)).isFalse()
        assertThat(phone.pump.tempBasalOnPump(100, 30)).isFalse()
        assertThat(phone.pump.tempBasalOnPump(150, 20)).isFalse()
        assertThat(phone.pump.tempBasalOnPump(150, 0)).isFalse()
        phone.transport.suspendOnPump(true)
        assertThat(phone.pump.tempBasalOnPump(150, 30)).isFalse()
        assertThat(phone.rowsWritten()).isEqualTo(before + 1)
        phone.transport.suspendOnPump(false)
        assertThat(phone.pump.tempBasalOnPump(0, 15)).isTrue()
    }

    @Test
    fun `a temporary basal and a bolus run together, and stopping the temporary basal leaves an extended bolus running`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.tempBasal(150, 30)
        assertThat(phone.send(YpsoCharacteristic.BOLUS_START_STOP, YpsoCommands.extendedBolus(100, 30).ok())).isEqualTo(MessageWrite.Accepted)
        phone.stopTempBasal()
        assertThat(phone.transport.state().extendedBolus).isNotNull()
    }

    @Test
    fun `the reservoir falls by the basal the pump gives`() = runTest {
        val phone = Phone(this)
        phone.pump.configure { reservoir = 10_000.0 }
        phone.connect()
        phone.tempBasal(200, 60)
        delay(60 * 60_000L)
        // 1 U/h scheduled, at 200 % for the hour.
        assertThat(phone.transport.state().reservoir).isWithin(0.02).of(98.0)
    }

    @Test
    fun `100 percent for 15 minutes or more in Stop gets 135`() = runTest {
        val phone = Phone(this)
        phone.pump.suspendOnPump(true)
        phone.connect()
        val rows = phone.rowsWritten()
        assertThat(phone.rawTempBasal(100, 30)).isEqualTo(MessageWrite.FinalFrameStatus(YpsoWriteStatus.PUMP_STOPPED))
        assertThat(phone.rowsWritten()).isEqualTo(rows)
    }

    @Test
    fun `status rounds the scaled basal half up to the next centi-unit`() = runTest {
        val phone = Phone(this)
        phone.pump.configure { programA.fill(85) }
        phone.connect()
        phone.tempBasal(150, 30)
        delay(1_000)
        assertThat(phone.systemStatus().basalCentiUnitsPerHour).isEqualTo(128)
    }
}
