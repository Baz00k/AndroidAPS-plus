package app.aaps.pump.ypsopump.emulator

import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.HistoryEvent
import app.aaps.pump.ypsopump.protocol.YpsoChecksum
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoClock
import app.aaps.pump.ypsopump.protocol.YpsoCommands
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoHistory
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import app.aaps.pump.ypsopump.protocol.YpsoReadStatus
import app.aaps.pump.ypsopump.protocol.YpsoSafeVariable
import app.aaps.pump.ypsopump.protocol.YpsoSettings
import app.aaps.pump.ypsopump.protocol.ble.MessageRead
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.readMessage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

class YpsoPumpHistoryAndClockTest {

    private suspend fun Phone.date(): LocalDate = YpsoClock.decodeDate(read(YpsoCharacteristic.SYSTEM_DATE)).ok()
    private suspend fun Phone.time(): LocalTime = YpsoClock.decodeTime(read(YpsoCharacteristic.SYSTEM_TIME)).ok()
    private suspend fun Phone.setDate(date: LocalDate): MessageWrite = send(YpsoCharacteristic.SYSTEM_DATE, Bodies.date(date))
    private suspend fun Phone.setTime(time: LocalTime): MessageWrite = send(YpsoCharacteristic.SYSTEM_TIME, Bodies.time(time))
    private suspend fun Phone.eventIndex(): Long = YpsoHistory.decodeIndex(read(YpsoCharacteristic.EVENT_INDEX)).ok()
    private suspend fun Phone.selectSetting(id: Int): MessageWrite = send(YpsoCharacteristic.SETTING_ID, YpsoCommands.selectSetting(id).ok())
    private suspend fun Phone.setting(): Long = YpsoSettings.decodeValue(read(YpsoCharacteristic.SETTING_VALUE)).ok()
    private suspend fun Phone.writeSetting(value: Long): MessageWrite = send(YpsoCharacteristic.SETTING_VALUE, YpsoSafeVariable.encode(value).ok())

    private fun phoneWallClock(phone: Phone): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(phone.now()), ZoneOffset.UTC)

    @Test
    fun `the pump clock is the phone clock`() = runTest {
        val phone = Phone(this)
        phone.connect()
        delay(3_600_000)
        val date = phone.date()
        val time = phone.time()
        val phoneClock = phoneWallClock(phone)
        assertThat(date).isEqualTo(phoneClock.toLocalDate())
        assertThat(Math.abs(time.toSecondOfDay() - phoneClock.toLocalTime().toSecondOfDay())).isAtMost(1)
    }

    @Test
    fun `the captured clock change rows come out byte for byte, stamped with the clock they replaced`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.pump.configure { nextSequence = 56012 }
        phone.setPumpClock(LocalDateTime.of(2026, 10, 27, 19, 22, 17))
        assertThat(phone.setDate(LocalDate.of(2026, 10, 28))).isEqualTo(MessageWrite.Accepted)
        delay(41_000)
        assertThat(phone.setTime(LocalTime.of(19, 23, 0))).isEqualTo(MessageWrite.Accepted)
        phone.transport.suspendOnPump(true)
        delay(8_000)
        assertThat(phone.setDate(LocalDate.of(2026, 10, 27))).isEqualTo(MessageWrite.Accepted)
        phone.transport.suspendOnPump(false)

        val rows = listOf(4, 3, 1).map { index ->
            phone.select(index)
            phone.read(YpsoCharacteristic.EVENT_VALUE).toHex()
        }
        assertThat(rows).containsExactly(
            "69b673320c1c000a001a00ccda00000400c6e6",
            "120875320d130017000000cdda00000300bbc3",
            "1c0875320c1b000a001a00cfda000001004826"
        ).inOrder()
    }

    @Test
    fun `a time write keeps the date and a date write keeps the time`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val today = phone.date()
        assertThat(phone.setTime(LocalTime.of(23, 59, 50))).isEqualTo(MessageWrite.Accepted)
        assertThat(phone.date()).isEqualTo(today)
        assertThat(phone.setDate(LocalDate.of(2027, 2, 3))).isEqualTo(MessageWrite.Accepted)
        assertThat(phone.time().hour).isEqualTo(23)
        assertThat(phone.date()).isEqualTo(LocalDate.of(2027, 2, 3))
    }

    @Test
    fun `a date write of the date the pump holds adds no row`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val rows = phone.historySize()
        assertThat(phone.setDate(phone.date())).isEqualTo(MessageWrite.Accepted)
        assertThat(phone.historySize()).isEqualTo(rows)
    }

    @Test
    fun `a clock write with a checksum appended gets 138 and changes nothing`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val rows = phone.historySize()
        val date = phone.date()
        assertThat(phone.send(YpsoCharacteristic.SYSTEM_TIME, YpsoChecksum.append(Bodies.time(LocalTime.of(3, 4, 5)))).code).isEqualTo(138)
        assertThat(phone.send(YpsoCharacteristic.SYSTEM_DATE, YpsoChecksum.append(Bodies.date(LocalDate.of(2027, 1, 1)))).code).isEqualTo(138)
        assertThat(phone.historySize()).isEqualTo(rows)
        assertThat(phone.date()).isEqualTo(date)
        assertThat(phone.time().hour).isNotEqualTo(3)
    }

    @Test
    fun `a shifted pump clock writes the time row and then the date row, each stamped with the clock it replaced`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.setPumpClock(LocalDateTime.of(2026, 12, 15, 23, 50, 0))
        val sequence = phone.newestRow().sequence
        assertThat(phone.transport.shiftPumpClock(20 * 60_000L)).isTrue()
        val (date, time) = phone.rows(2)
        assertThat(time.sequence).isEqualTo(sequence + 1)
        assertThat(YpsoHistory.classify(time).ok()).isEqualTo(HistoryEvent.TimeSet(time = LocalTime.of(0, 10, 0)))
        assertThat(time.pumpWallClock.toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 15))
        assertThat(time.pumpWallClock.toLocalTime().hour).isEqualTo(23)
        assertThat(YpsoHistory.classify(date).ok()).isEqualTo(HistoryEvent.DateSet(LocalDate.of(2026, 12, 16)))
        assertThat(date.pumpWallClock.toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 15))
        assertThat(date.pumpWallClock.toLocalTime().hour).isEqualTo(0)
        assertThat(phone.date()).isEqualTo(LocalDate.of(2026, 12, 16))
    }

    @Test
    fun `history timestamps are the pump's wall clock`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.setPumpClock(LocalDateTime.of(2026, 9, 15, 14, 2, 16))
        phone.transport.suspendOnPump(true)
        assertThat(phone.newestRow().pumpSeconds).isEqualTo(842796136)
    }

    @Test
    fun `each value read moves the selector one row older, and each row carries the index it was read at`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val rows = phone.rows(3)
        assertThat(rows.map { it.ringIndex }).containsExactly(0, 1, 2).inOrder()
        assertThat(rows.map { it.sequence }).isInStrictOrder(Comparator.reverseOrder<Long>())
        assertThat(phone.eventIndex()).isEqualTo(3)
    }

    @Test
    fun `the selector is pump state that keeps its place across a reconnect`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.select(2)
        phone.transport.gatt.close()
        phone.connect()
        assertThat(phone.eventIndex()).isEqualTo(2)
    }

    @Test
    fun `when the pump appends a row the indexes shift, so the selector then names a newer row`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.select(0)
        val first = YpsoHistory.decodeRow(phone.read(YpsoCharacteristic.EVENT_VALUE)).ok()
        phone.transport.suspendOnPump(true)
        val next = YpsoHistory.decodeRow(phone.read(YpsoCharacteristic.EVENT_VALUE)).ok()
        assertThat(next.sequence).isEqualTo(first.sequence)
        assertThat(next.ringIndex).isEqualTo(1)
    }

    @Test
    fun `the count is the number of rows held, up to a ring of 3000`() = runTest {
        val phone = Phone(this)
        phone.connect()
        assertThat(YpsoHistory.decodeCount(phone.read(YpsoCharacteristic.EVENT_COUNT)).ok()).isEqualTo(phone.historySize().toLong())
        phone.pump.configure { rules ->
            repeat(YpsoLimits.EVENT_RING_SIZE + 5) { rules.append(phone.now(), PumpRules.STOP_OR_RUN, 10) }
        }
        val newest = phone.pump.inspect { history.last().sequence }
        assertThat(YpsoHistory.decodeCount(phone.read(YpsoCharacteristic.EVENT_COUNT)).ok()).isEqualTo(3000)
        assertThat(phone.newestRow().sequence).isEqualTo(newest)
        phone.select(2999)
        assertThat(YpsoHistory.decodeRow(phone.read(YpsoCharacteristic.EVENT_VALUE)).ok().sequence).isEqualTo(newest - 2999)
    }

    @Test
    fun `alarm and system history counts read 200 and 600`() = runTest {
        val phone = Phone(this)
        phone.connect()
        assertThat(YpsoHistory.decodeCount(phone.read(YpsoCharacteristic.ALARM_COUNT)).ok()).isEqualTo(200)
        assertThat(YpsoHistory.decodeCount(phone.read(YpsoCharacteristic.SYSTEM_HISTORY_COUNT)).ok()).isEqualTo(600)
    }

    @Test
    fun `a day that ends adds a row the driver does not know`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.setPumpClock(LocalDateTime.of(2026, 12, 15, 23, 59, 0))
        val sequence = phone.newestRow().sequence
        delay(2 * 60_000L)
        val row = phone.newestRow()
        assertThat(row.sequence).isEqualTo(sequence + 1)
        assertThat(row.type).isEqualTo(PumpRules.DAILY_TOTAL)
        assertThat(row.pumpWallClock).isEqualTo(LocalDateTime.of(2026, 12, 16, 0, 0))
        assertThat(YpsoHistory.classify(row)).isInstanceOf(YpsoDecoding.NotUnderstood::class.java)
    }

    @Test
    fun `the programs and the active one read as settings`() = runTest {
        val phone = Phone(this)
        phone.pump.configure {
            programA[7] = 85
            programB[23] = 40
        }
        phone.connect()
        assertThat(phone.selectSetting(YpsoSettings.ACTIVE_PROGRAM)).isEqualTo(MessageWrite.Accepted)
        assertThat(YpsoSettings.decodeSelectedId(phone.read(YpsoCharacteristic.SETTING_ID)).ok()).isEqualTo(1)
        assertThat(YpsoSettings.decodeActiveProgram(phone.read(YpsoCharacteristic.SETTING_VALUE)).ok()).isEqualTo(BasalProgram.A)
        phone.selectSetting(YpsoSettings.hourlyRateId(BasalProgram.A, 7).ok())
        assertThat(phone.setting()).isEqualTo(85)
        phone.selectSetting(YpsoSettings.hourlyRateId(BasalProgram.B, 23).ok())
        assertThat(phone.setting()).isEqualTo(40)
    }

    @Test
    fun `a setting the pump does not hold reads as 131`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.send(YpsoCharacteristic.SETTING_ID, YpsoSafeVariable.encode(70).ok())
        assertThat(phone.transport.readMessage(YpsoCharacteristic.SETTING_VALUE)).isEqualTo(MessageRead.ReadStatus(1, YpsoReadStatus.INVALID_ID))
    }

    @Test
    fun `every setting value write gets 8 on its final frame and changes nothing, in Run and in Stop`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val rows = phone.historySize()
        phone.selectSetting(YpsoSettings.ACTIVE_PROGRAM)
        assertThat(phone.writeSetting(BasalProgram.B.wire)).isEqualTo(MessageWrite.UnknownOutcome(4, 8))
        assertThat(phone.writeSetting(BasalProgram.A.wire)).isEqualTo(MessageWrite.UnknownOutcome(4, 8))
        phone.selectSetting(YpsoSettings.hourlyRateId(BasalProgram.B, 3).ok())
        assertThat(phone.writeSetting(200)).isEqualTo(MessageWrite.UnknownOutcome(4, 8))
        phone.transport.suspendOnPump(true)
        val stopped = phone.historySize()
        assertThat(phone.writeSetting(200)).isEqualTo(MessageWrite.UnknownOutcome(4, 8))
        assertThat(phone.historySize()).isEqualTo(stopped)
        assertThat(stopped).isEqualTo(rows + 1)
        assertThat(phone.setting()).isEqualTo(50)
        phone.selectSetting(YpsoSettings.ACTIVE_PROGRAM)
        assertThat(phone.setting()).isEqualTo(BasalProgram.A.wire)
    }

    @Test
    fun `reading a setting value does not move the setting selector`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.selectSetting(YpsoSettings.hourlyRateId(BasalProgram.A, 5).ok())
        phone.setting()
        phone.setting()
        assertThat(YpsoSettings.decodeSelectedId(phone.read(YpsoCharacteristic.SETTING_ID)).ok()).isEqualTo(19)
    }

    @Test
    fun `the user switches to the program that holds the rates, which writes one row`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val rows = phone.historySize()
        assertThat(phone.transport.programBasalOnPump(List(24) { 0.5 })).isTrue()
        assertThat(phone.historySize()).isEqualTo(rows + 1)
        val row = phone.newestRow()
        assertThat(row.type).isEqualTo(6)
        assertThat(row.value1).isEqualTo(10)
        assertThat(phone.transport.state().basal).isEqualTo(List(24) { 0.5 })
    }

    @Test
    fun `the user types other rates into the active program, and the menu switches no program while a temporary basal runs`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.send(YpsoCharacteristic.TEMP_BASAL_START_STOP, YpsoCommands.startTempBasal(150, 30).ok())
        val rows = phone.historySize()
        assertThat(phone.transport.programBasalOnPump(List(24) { 0.5 })).isTrue()
        assertThat(phone.transport.programBasalOnPump(List(24) { if (it < 12) 0.75 else 1.2 })).isTrue()
        assertThat(phone.historySize()).isEqualTo(rows)
        phone.selectSetting(YpsoSettings.ACTIVE_PROGRAM)
        assertThat(phone.setting()).isEqualTo(BasalProgram.A.wire)
        phone.selectSetting(YpsoSettings.hourlyRateId(BasalProgram.A, 13).ok())
        assertThat(phone.setting()).isEqualTo(120)
        assertThat(phone.transport.programBasalOnPump(List(24) { 0.005 })).isFalse()
        assertThat(phone.transport.programBasalOnPump(List(23) { 1.0 })).isFalse()
    }

    @Test
    fun `an event index outside the ring is refused`() = runTest {
        val phone = Phone(this)
        phone.connect()
        val index = phone.send(YpsoCharacteristic.EVENT_INDEX, YpsoSafeVariable.encode(3000).ok())
        assertThat(index.code).isEqualTo(YpsoPumpEmulator.UNNAMED_REFUSAL)
    }

    @Test
    fun `a row index beyond the rows held reads as a refusal`() = runTest {
        val phone = Phone(this)
        phone.connect()
        phone.select(phone.historySize())
        assertThat(phone.transport.readMessage(YpsoCharacteristic.EVENT_VALUE)).isInstanceOf(MessageRead.UnknownOutcome::class.java)
    }
}
