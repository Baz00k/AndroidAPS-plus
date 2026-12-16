package app.aaps.pump.ypsopump

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.pump.ypsopump.history.HistoryPhone
import app.aaps.pump.ypsopump.history.ScanFrom
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_STATUS
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.TEMP_BASAL_START_STOP
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.tempbasal.TempBasalAttempts
import app.aaps.pump.ypsopump.tempbasal.YpsoTempBasals
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Temporary basal commands through the plugin on the emulator, with the phone's and the pump's time virtual: refusals,
 * the driver's interlocks and limits, the change as a stop and a start, `enforceNew`, the records and their binding to
 * the history row. The pump's program A gives 1.00 U/h at 06:00, when every test starts, 1.20 U/h at 07:00 and 0.80 U/h
 * at every other hour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoTempBasalPluginTest {

    private val rig = TempBasalRig(RuntimeEnvironment.getApplication(), RATES, FILE)
    private val pump get() = rig.pump

    @After
    fun tearDown() = rig.close()

    private fun tempBasalWrites(): Int = rig.radio.writesOf(TEMP_BASAL_START_STOP)

    private fun running() = pump.state(linkUp = false).tempBasal

    private fun PumpEnactResult.saysThat(text: Int) = assertWithMessage(comment).that(comment).startsWith("$text")

    /** Started and confirmed, its history read run. */
    private fun started(percent: Int, minutes: Int = 60) {
        val result = rig.percent(percent, minutes)
        assertWithMessage(result.comment).that(result.success).isTrue()
        rig.runQueue()
    }

    // Refusal codes and the pump's own answers.

    @Test
    fun `a start the pump refuses with 134, because one was started on the menu in between, changes no record and sends nothing again`() {
        rig.ready()
        started(150)
        rig.minutes(5)
        val stopsChecked = rig.radio.readsOf(SYSTEM_STATUS) + 2
        rig.radio.afterRead = { c, n -> if (c == SYSTEM_STATUS && n == stopsChecked) pump.tempBasalOnPump(70, 30) }

        val result = rig.percent(50, 60)

        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_not_started)
        assertThat(result.comment).contains("refused with 134")
        assertThat(result.comment).contains("${R.string.ypsopump_tbr_stopped_first}")
        assertThat(running()!!.percent).isEqualTo(70)
        assertThat(rig.aaps.allBasals.single { it.temporaryId != null && it.rate == 50.0 }.valid).isFalse()
        rig.runQueue()
        rig.checkTempBasal()
        assertThat(rig.records().map { it.rate }).containsExactly(150.0, 70.0).inOrder()
    }

    @Test
    fun `a start the pump refuses with 135, because the pump was stopped in between, changes no record`() {
        rig.ready()
        val preRead = rig.radio.readsOf(SYSTEM_STATUS) + 1
        rig.radio.afterRead = { c, n -> if (c == SYSTEM_STATUS && n == preRead) pump.suspendOnPump(true) }

        val result = rig.percent(150, 60)

        assertThat(result.success).isFalse()
        assertThat(result.comment).contains("refused with 135")
        assertThat(rig.records()).isEmpty()
        rig.runQueue()
        assertThat(rig.aaps.basalAt(rig.phone)!!.type).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
    }

    /** The pump answers 130 only to values out of its range, which the driver never sends: the radio answers in its place. */
    @Test
    fun `a start answered 130 changes no record`() {
        rig.ready()
        rig.radio.answerWrite = { if (it == TEMP_BASAL_START_STOP) GattWrite.Status(130) else null }

        val result = rig.percent(150, 60)

        assertThat(result.success).isFalse()
        assertThat(result.comment).contains("refused with 130")
        assertThat(rig.records()).isEmpty()
        assertThat(running()).isNull()
    }

    /** 139 on a command write is taken as an unknown outcome; the radio answers in the pump's place, which never got it. */
    @Test
    fun `a start answered 139 is an unknown outcome, nothing is recorded by guess, and a status read is queued`() {
        rig.ready()
        rig.radio.answerWrite = { if (it == TEMP_BASAL_START_STOP) GattWrite.Status(139) else null }

        val result = rig.percent(150, 60)

        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_start_unknown)
        assertThat(rig.records()).isEmpty()
        assertThat(rig.queuedNames()).contains("Status")
        rig.radio.answerWrite = { null }
        rig.runQueue()
        rig.checkTempBasal()
    }

    // The interlocks: nothing is sent, and the result says why.

    private fun refusedWithNothingSent(text: Int, percent: Int = 150) {
        val writes = tempBasalWrites()
        val result = rig.percent(percent, 60)
        assertWithMessage(result.comment).that(result.success).isFalse()
        result.saysThat(text)
        assertThat(tempBasalWrites()).isEqualTo(writes)
        assertThat(rig.records()).isEmpty()
    }

    @Test
    fun `no start while the pump's schedule is not read`() {
        rig.pair()
        rig.clearQueue()
        assertThat(rig.plugin.driver.basal.schedule).isNull()
        refusedWithNothingSent(R.string.ypsopump_tbr_schedule_not_confirmed)
        assertThat(rig.absolute(1.5, 60).comment).startsWith("${R.string.ypsopump_tbr_schedule_not_confirmed}")
    }

    @Test
    fun `no start while the pump's rate at its hour is 0`() {
        pump.setHourlyRateOnPump(BasalProgram.A, 6, 0.0)
        rig.pair()
        rig.runQueue()
        rig.status()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(RATES.mapIndexed { hour, rate -> if (hour == 6) 0 else rate }))).isTrue()
        refusedWithNothingSent(R.string.ypsopump_tbr_no_base_rate)
        assertThat(rig.absolute(0.5, 60).comment).startsWith("${R.string.ypsopump_tbr_no_base_rate}")
    }

    @Test
    fun `no start while the AAPS profile is not the pump's, nor before AAPS asked about one`() {
        rig.ready()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(RATES.map { it + 10 }))).isFalse()
        refusedWithNothingSent(R.string.ypsopump_tbr_profile_not_set)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        rig.runQueue()
        rig.status()
        assertThat(rig.plugin.driver.basal.schedule?.confirmed).isTrue()
        refusedWithNothingSent(R.string.ypsopump_tbr_profile_not_set)
    }

    @Test
    fun `no start before the history is read after a start of the driver, and one once it is`() {
        rig.ready()
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        rig.runQueue()
        assertThat(rig.plugin.isThisProfileSet(rig.profile())).isTrue()

        refusedWithNothingSent(R.string.ypsopump_tbr_history_incomplete)
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory")
        rig.runQueue()
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    @Test
    fun `no start while a history read did not complete`() {
        rig.ready()
        rig.radio.afterRead = { c, _ -> if (c != SYSTEM_STATUS) rig.emulator.breakLink() }
        rig.status()
        rig.radio.afterRead = { _, _ -> }
        refusedWithNothingSent(R.string.ypsopump_tbr_history_incomplete)
    }

    @Test
    fun `no start while a square bolus runs on the pump, and one after it ended`() {
        rig.ready()
        assertThat(pump.squareBolusOnPump(1.0, 30)).isTrue()
        rig.status()
        refusedWithNothingSent(R.string.ypsopump_tbr_bolus_running)
        rig.minutes(31)
        rig.status()
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    @Test
    fun `no start while the pump is in Stop`() {
        rig.ready()
        pump.suspendOnPump(true)
        rig.status()
        refusedWithNothingSent(R.string.ypsopump_tbr_pump_stopped)
    }

    @Test
    fun `no start at 0 U`() {
        rig.ready()
        pump.suspendOnPump(true)
        assertThat(pump.changeCartridge(0.0)).isTrue()
        assertThat(pump.suspendOnPump(false)).isTrue()
        rig.status()
        refusedWithNothingSent(R.string.ypsopump_tbr_no_insulin)
    }

    @Test
    fun `no start after a restart of the pump until its history is read`() {
        rig.ready()
        rig.emulator.reboot()
        refusedWithNothingSent(R.string.ypsopump_tbr_restart)
    }

    @Test
    fun `a refusal reads status and queues the history read, so the loop is not refused again for a read in progress`() {
        rig.ready()
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        rig.runQueue()
        rig.plugin.isThisProfileSet(rig.profile())
        assertThat(rig.percent(150, 60).success).isFalse()
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory")
        rig.runQueue()
        rig.minutes(5)
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    // The limits.

    @Test
    fun `the driver takes 0 to 500 percent for 15 to 1440 minutes and refuses anything else before sending`() {
        rig.ready()
        for ((percent, minutes) in listOf(501 to 60, -1 to 60, 150 to 14, 150 to 1441, 150 to 0)) {
            val writes = tempBasalWrites()
            val result = rig.percent(percent, minutes)
            assertWithMessage("$percent % $minutes min").that(result.success).isFalse()
            result.saysThat(R.string.ypsopump_tbr_out_of_range)
            assertThat(tempBasalWrites()).isEqualTo(writes)
        }
        for ((percent, minutes) in listOf(0 to 15, 500 to 1440, 1 to 15, 499 to 15)) {
            val result = rig.percent(percent, minutes)
            assertWithMessage("$percent % $minutes min: ${result.comment}").that(result.success).isTrue()
            assertThat(running()!!.percent).isEqualTo(percent)
            rig.runQueue()
            rig.minutes(1)
        }
    }

    @Test
    fun `an absolute rate is sent as the nearest percent of the pump's rate, never cut, and recorded as that percent`() {
        rig.ready()
        val sent = mutableListOf<Int>()
        for ((rate, percent) in listOf(1.15 to 115, 0.57 to 57, 1.154 to 115, 1.156 to 116, 2.345 to 234, 5.0 to 500, 5.004 to 500)) {
            val result = rig.absolute(rate, 30)
            assertWithMessage("$rate U/h: ${result.comment}").that(result.success).isTrue()
            assertThat(result.percent).isEqualTo(percent)
            assertThat(result.isPercent).isTrue()
            sent += running()!!.percent!!
            rig.runQueue()
            assertThat(rig.aaps.basalAt(rig.phone)!!.rate).isEqualTo(percent.toDouble())
            rig.minutes(1)
        }
        assertThat(sent).containsExactly(115, 57, 115, 116, 234, 500, 500).inOrder()
    }

    @Test
    fun `with the pump clock half an hour ahead, an absolute rate is a percent of the rate at the pump's hour, not the phone's`() {
        rig.ready()
        rig.minutes(40)
        assertThat(pump.driftClock(30 * 60_000L)).isTrue()
        rig.status()
        assertThat(rig.plugin.isThisProfileSet(rig.profile())).isTrue()

        val result = rig.absolute(2.4, 30)

        assertWithMessage(result.comment).that(result.success).isTrue()
        assertThat(running()!!.percent).isEqualTo(200)
        rig.runQueue()
        assertThat(rig.aaps.basalAt(rig.phone)!!.rate).isEqualTo(200.0)
    }

    @Test
    fun `an absolute rate that needs more than 500 percent is refused before sending`() {
        rig.ready()
        val writes = tempBasalWrites()
        val result = rig.absolute(5.006, 30)
        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_above_limit)
        assertThat(result.comment).contains("501")
        assertThat(tempBasalWrites()).isEqualTo(writes)
    }

    @Test
    fun `an absolute rate at the pump's own rate ends the running one, and is no temporary basal when none runs`() {
        rig.ready()
        val writes = tempBasalWrites()
        val none = rig.absolute(1.0, 30)
        assertThat(none.success).isTrue()
        assertThat(none.enacted).isFalse()
        assertThat(tempBasalWrites()).isEqualTo(writes)
        started(150)
        val ended = rig.absolute(1.0, 30)
        assertThat(ended.success).isTrue()
        assertThat(ended.isTempCancel).isTrue()
        assertThat(running()).isNull()
        rig.runQueue()
        rig.checkTempBasal()
    }

    // An hour crossed.

    @Test
    fun `a percent temporary basal across a full hour gives the percent of each hour's rate, and AAPS counts what the pump gave`() {
        rig.ready()
        rig.minutes(40)
        val before = pump.state(linkUp = false).reservoir!!
        val from = rig.phone
        started(150, 40)
        repeat(4) {
            rig.minutes(10)
            rig.status()
        }
        rig.minutes(1)
        rig.status()
        val given = before - pump.state(linkUp = false).reservoir!!
        val record = rig.records().single()
        assertThat(record.rate).isEqualTo(150.0)
        assertThat(record.absolute).isFalse()
        val counted = countedBetween(from, rig.phone)
        assertWithMessage("given $given U, counted $counted U").that(abs(given - counted)).isAtMost(0.02)
        assertThat(given).isWithin(0.02).of(1.5 * (20 / 60.0 * 1.0 + 20 / 60.0 * 1.2) + 1 / 60.0 * 1.2)
    }

    /** What AAPS counts of basal between [from] and [to]: the profile's rate, scaled by the percent of the record running. */
    private fun countedBetween(from: Long, to: Long): Double {
        var units = 0.0
        var at = from
        while (at < to) {
            val rate = RATES[java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault()).hour] / 100.0
            val percent = rig.aaps.basalAt(at)?.rate ?: 100.0
            units += rate * percent / 100.0 * STEP_MILLIS / 3_600_000.0
            at += STEP_MILLIS
        }
        return units
    }

    // enforceNew.

    @Test
    fun `the loop keeps a temporary basal that runs as asked, by the pump's status, and sends nothing`() {
        rig.ready()
        started(150, 30)
        rig.minutes(10)
        val writes = tempBasalWrites()
        val ops = rig.operations()

        val kept = rig.percent(150, 30, enforceNew = false)

        assertThat(kept.success).isTrue()
        assertThat(kept.enacted).isFalse()
        assertThat(kept.duration).isEqualTo(19)
        assertThat(tempBasalWrites()).isEqualTo(writes)
        assertThat(rig.operations() - ops).isEqualTo(1)
    }

    @Test
    fun `the loop replaces one with less than 5 minutes left, and one of another percent`() {
        rig.ready()
        started(150, 30)
        rig.minutes(26)
        val nearlyOver = rig.percent(150, 30, enforceNew = false)
        assertThat(nearlyOver.enacted).isTrue()
        rig.runQueue()
        rig.minutes(5)
        assertThat(rig.percent(140, 30, enforceNew = false).enacted).isTrue()
        rig.runQueue()
        assertThat(rig.records().map { it.rate }).containsExactly(150.0, 150.0, 140.0).inOrder()
        rig.checkTempBasal()
    }

    @Test
    fun `the keep follows the pump, not the record`() {
        rig.ready()
        started(150, 30)
        pump.cancelTempBasalOnPump()
        assertThat(rig.records().single().end).isGreaterThan(rig.phone)

        val result = rig.percent(150, 30, enforceNew = false)

        assertThat(result.enacted).isTrue()
        assertThat(running()!!.percent).isEqualTo(150)
    }

    @Test
    fun `the dialog's enforceNew replaces one that runs as asked`() {
        rig.ready()
        started(150, 30)
        rig.minutes(5)
        val result = rig.percent(150, 30)
        assertThat(result.enacted).isTrue()
        rig.runQueue()
        assertThat(rig.records()).hasSize(2)
        rig.checkTempBasal()
    }

    // Cancels.

    @Test
    fun `a cancel with none running sends the stop, succeeds and changes no record`() {
        rig.ready()
        val writes = tempBasalWrites()
        val result = rig.cancel()
        assertThat(result.success).isTrue()
        assertThat(result.isTempCancel).isTrue()
        assertThat(tempBasalWrites()).isEqualTo(writes + 1)
        assertThat(rig.aaps.allBasals).isEmpty()
    }

    @Test
    fun `a cancel while the session holds an unacknowledged restart sends nothing, and the pump's Stop ended the temporary basal, which AAPS ends`() {
        rig.ready()
        started(150)
        rig.minutes(10)
        val writes = tempBasalWrites()
        rig.emulator.reboot()

        val result = rig.cancel()

        assertThat(rig.plugin.driver.restartSeen).isTrue()
        assertThat(tempBasalWrites()).isEqualTo(writes)
        assertThat(result.success).isTrue()
        assertThat(result.enacted).isFalse()
        assertThat(rig.records().single().end).isAtMost(rig.phone)
        rig.runQueue()
        assertThat(rig.plugin.driver.restartSeen).isFalse()
        assertThat(rig.records().single().duration).isIn(Range.closedOpen(10 * 60_000L, 11 * 60_000L))
        assertThat(rig.aaps.basalAt(rig.phone)!!.type).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
    }

    // A change: a stop, then a start.

    @Test
    fun `a change is a stop, a status read and a start, one and a half seconds apart, and the records meet`() {
        rig.ready()
        started(150, 30)
        rig.minutes(10)
        val at = mutableListOf<Pair<String, Long>>()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) at += "write" to rig.phone }
        rig.radio.afterRead = { c, _ -> if (c == SYSTEM_STATUS) at += "status" to rig.phone }
        val ops = rig.operations()

        assertThat(rig.percent(50, 30).enacted).isTrue()

        assertThat(at.map { it.first }).containsExactly("status", "write", "status", "write", "status").inOrder()
        assertThat(rig.operations() - ops).isEqualTo(5)
        val gap = at[3].second - at[1].second
        assertThat(gap).isEqualTo(YpsoTempBasals.STATUS_SETTLE_MILLIS)
        rig.runQueue()
        val (old, new) = rig.records()
        assertThat(old.end).isAtMost(new.timestamp)
        assertThat(new.timestamp - old.end).isAtMost(YpsoTempBasals.STATUS_SETTLE_MILLIS + 2_000L)
        rig.checkTempBasal()
    }

    @Test
    fun `a link lost between the stop and the start leaves the pump on its own basal, records exactly that and sends nothing again`() {
        rig.ready()
        started(150, 30)
        rig.minutes(10)
        val stopChecked = rig.radio.readsOf(SYSTEM_STATUS) + 2
        rig.radio.afterRead = { c, n -> if (c == SYSTEM_STATUS && n == stopChecked) rig.emulator.breakLink() }
        val writes = tempBasalWrites()

        val result = rig.percent(50, 30)

        assertThat(result.success).isFalse()
        assertThat(result.comment).contains("${R.string.ypsopump_tbr_stopped_first}")
        assertThat(tempBasalWrites()).isEqualTo(writes + 1)
        assertThat(running()).isNull()
        assertThat(rig.records().single().end).isAtMost(rig.phone)
        assertThat(rig.aaps.allBasals.filter { it.rate == 50.0 }.map { it.valid }).containsExactly(false)
        rig.radio.afterRead = { _, _ -> }
        rig.runQueue()
        assertThat(tempBasalWrites()).isEqualTo(writes + 1)
        rig.checkTempBasal()
    }

    @Test
    fun `a temporary basal set on the pump while AAPS believes another runs is stopped and replaced, and every record comes out true`() {
        rig.ready()
        started(150, 60)
        rig.minutes(10)
        assertThat(pump.cancelTempBasalOnPump()).isTrue()
        rig.minutes(2)
        assertThat(pump.tempBasalOnPump(70, 60)).isTrue()
        rig.minutes(3)
        assertThat(rig.aaps.basalAt(rig.phone)!!.rate).isEqualTo(150.0)

        val result = rig.percent(150, 60, enforceNew = false)

        assertThat(result.enacted).isTrue()
        rig.runQueue()
        val records = rig.records()
        assertThat(records.map { it.rate }).containsExactly(150.0, 70.0, 150.0).inOrder()
        assertThat(records[0].duration).isEqualTo(10 * 60_000L)
        assertThat(records[1].duration).isEqualTo(3 * 60_000L)
        assertThat(records.zipWithNext().all { (a, b) -> a.end <= b.timestamp }).isTrue()
        rig.checkTempBasal()
    }

    // Records.

    @Test
    fun `a row that ended in its first minute is recorded with a positive duration, once`() {
        rig.ready()
        started(150, 30)
        rig.seconds(20)
        assertThat(rig.cancel().success).isTrue()
        rig.runQueue()
        val record = rig.records().single()
        assertThat(record.duration).isGreaterThan(0L)
        assertThat(record.duration).isAtMost(60_000L)
        assertThat(rig.aaps.allBasals).hasSize(1)
    }

    @Test
    fun `the command's record and the imported row are one record, the row read before the stop`() {
        rig.ready()
        started(150, 30)
        val record = rig.records().single()
        assertThat(record.pumpId).isNotNull()
        rig.minutes(12)
        rig.cancel()
        rig.runQueue()
        assertThat(rig.aaps.allBasals).containsExactly(record)
        assertThat(record.duration).isIn(Range.closedOpen(12 * 60_000L, 13 * 60_000L))
    }

    @Test
    fun `the command's record and the imported row are one record, the row first read after the stop`() {
        rig.ready()
        assertThat(rig.percent(150, 30).success).isTrue()
        rig.clearQueue()
        val record = rig.records().single()
        assertThat(record.pumpId).isNull()
        rig.minutes(12)
        rig.cancel()
        rig.clearQueue()
        rig.checkTempBasal("after the stop, before its row is read")
        rig.status()
        assertThat(rig.aaps.allBasals).containsExactly(record)
        assertThat(record.pumpId).isNotNull()
        assertThat(record.duration).isIn(Range.closedOpen(12 * 60_000L, 13 * 60_000L))
        assertThat(rig.ledger.tempBasalAttempts.unsettled(rig.serial)).isEmpty()
    }

    @Test
    fun `the same rows read a hundred times make no second record`() {
        rig.ready()
        started(150, 30)
        rig.minutes(12)
        rig.cancel()
        rig.runQueue()
        val records = rig.aaps.allBasals.toList()
        val created = rig.aaps.created.size
        repeat(100) {
            rig.seconds(30)
            rig.status()
        }
        assertThat(rig.aaps.allBasals).containsExactlyElementsIn(records)
        assertThat(rig.aaps.created).hasSize(created)
        assertThat(records.single().duration).isIn(Range.closedOpen(12 * 60_000L, 13 * 60_000L))
    }

    @Test
    fun `a Stop on the pump ends the temporary basal, and Run does not bring it back`() {
        rig.ready()
        started(150, 60)
        rig.minutes(10)
        pump.suspendOnPump(true)
        rig.minutes(5)
        rig.status()
        assertWithMessage("a status read during the Stop").that(rig.aaps.basalAt(rig.phone)?.type).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
        rig.minutes(5)
        pump.suspendOnPump(false)
        rig.minutes(1)
        rig.status()
        assertThat(rig.records().single().duration).isEqualTo(10 * 60_000L)
        assertThat(rig.aaps.basalAt(rig.phone)).isNull()
        rig.checkTempBasal()
    }

    @Test
    fun `what a process that died during a start left unsettled is withdrawn when the plugin starts`() {
        rig.ready()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) throw IllegalStateException("the process died") }
        runCatching { rig.percent(150, 30) }
        rig.radio.afterWrite = { _, _ -> }
        assertThat(rig.ledger.tempBasalAttempts.unsettled(rig.serial)).hasSize(1)
        assertThat(rig.records()).hasSize(1)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        assertThat(rig.ledger.tempBasalAttempts.unsettled(rig.serial)).isEmpty()
        assertThat(rig.records()).isEmpty()
        rig.clearQueue()
        rig.status()
        rig.checkTempBasal()
        assertThat(rig.records()).hasSize(1)
    }

    // Suspension points.

    @Test
    fun `a pump removed while a start waits for its check records nothing more`() {
        rig.ready()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) rig.plugin.driver.forgetPump() }

        val result = rig.percent(150, 30)

        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_abandoned)
        assertThat(rig.records()).isEmpty()
    }

    @Test
    fun `the plugin stopped while a start waits for its check records nothing more`() {
        rig.ready()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) rig.plugin.driver.stop() }

        val result = rig.percent(150, 30)

        assertThat(result.success).isFalse()
        assertThat(rig.records()).isEmpty()
    }

    @Test
    fun `a status read whose answer is lost after the start's write is an unknown outcome, and the next read decides`() {
        rig.ready()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) rig.emulator.loseAnswer(app.aaps.core.interfaces.pump.emulator.EmulatedCommand.STATUS) }

        val result = rig.percent(150, 30)

        rig.radio.afterWrite = { _, _ -> }
        result.saysThat(R.string.ypsopump_tbr_start_unknown)
        assertThat(rig.records()).isEmpty()
        assertThat(running()!!.percent).isEqualTo(150)
        rig.runQueue()
        rig.checkTempBasal()
        assertThat(rig.records()).hasSize(1)
    }

    @Test
    fun `a change whose stop has an unknown outcome sends no start, and a status read is queued`() {
        rig.ready()
        started(150)
        rig.minutes(5)
        val writes = tempBasalWrites()
        rig.radio.answerWrite = { if (it == TEMP_BASAL_START_STOP) GattWrite.Status(139) else null }

        val result = rig.percent(50, 60)

        rig.radio.answerWrite = { null }
        result.saysThat(R.string.ypsopump_tbr_stop_unknown)
        assertThat(tempBasalWrites()).isEqualTo(writes + 1)
        assertThat(rig.queuedNames()).contains("Status")
        rig.runQueue()
        rig.checkTempBasal()
        assertThat(rig.records().map { it.rate }).containsExactly(150.0)
    }

    @Test
    fun `an accepted start the check does not show, as it was cancelled on the menu at once, is no success`() {
        rig.ready()
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) pump.cancelTempBasalOnPump() }

        val result = rig.percent(150, 30)

        rig.radio.afterWrite = { _, _ -> }
        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_not_started)
        rig.runQueue()
        assertWithMessage("its row ended in its first minute: one minute").that(rig.records().single().duration).isEqualTo(60_000L)
        rig.minutes(1)
        rig.checkTempBasal()
    }

    @Test
    fun `an accepted stop the check does not show, as one was started on the menu at once, is no success`() {
        rig.ready()
        started(150)
        rig.minutes(5)
        rig.radio.afterWrite = { c, _ -> if (c == TEMP_BASAL_START_STOP) pump.tempBasalOnPump(70, 30) }

        val result = rig.cancel()

        rig.radio.afterWrite = { _, _ -> }
        assertThat(result.success).isFalse()
        result.saysThat(R.string.ypsopump_tbr_not_stopped)
        rig.runQueue()
        rig.checkTempBasal()
    }

    @Test
    fun `the rest recorded after a pump switch ends when the pump ends the temporary basal`() {
        rig.ready()
        started(150, 60)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.aaps.connectNewPump(endRunning = true)
        rig.seconds(20)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        rig.runQueue()
        rig.status()
        rig.checkTempBasal("after the switch")

        rig.minutes(10)
        assertThat(pump.cancelTempBasalOnPump()).isTrue()
        rig.minutes(1)
        rig.status()

        rig.checkTempBasal("after the cancel on the menu")
        assertThat(rig.aaps.basalAt(rig.phone)).isNull()
    }

    @Test
    fun `the rest after a pump switch is recorded only for the row the status read showed`() {
        rig.ready()
        started(150, 60)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        rig.aaps.connectNewPump(endRunning = true)
        rig.seconds(20)
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        rig.clearQueue()
        rig.minutes(5)
        var menuAt = 0L
        rig.radio.afterRead = { c, _ ->
            if (c != SYSTEM_STATUS && menuAt == 0L) {
                rig.seconds(10)
                menuAt = rig.phone
                assertThat(pump.cancelTempBasalOnPump()).isTrue()
                assertThat(pump.tempBasalOnPump(70, 30)).isTrue()
            }
        }

        rig.status()

        rig.radio.afterRead = { _, _ -> }
        assertThat(menuAt).isNotEqualTo(0L)
        assertWithMessage("no 70 % before it began: ${rig.records()}").that(rig.records().filter { it.rate == 70.0 && it.timestamp < menuAt - 1_000 }).isEmpty()
        rig.status()
        rig.checkTempBasal()
    }

    @Test
    fun `a temporary basal that runs when the pump is paired is recorded from the first status read, once`() {
        assertThat(pump.tempBasalOnPump(150, 60)).isTrue()
        rig.minutes(5)
        rig.ready()
        val from = rig.phone
        rig.minutes(5)
        rig.status()

        rig.checkTempBasal()
        val record = rig.records().single()
        assertThat(record.timestamp).isAtMost(from)
        assertThat(record.end).isAtMost(TempBasalRig.START + 60 * 60_000L + 60_000L)
    }

    @Test
    fun `no start while a history read left rows of the pump to read`() {
        rig.ready()
        repeat(110) {
            assertThat(pump.bolusOnPump(0.1)).isTrue()
            rig.seconds(30)
        }
        runBlocking { rig.plugin.getPumpStatus("test") }
        assertThat(rig.runQueue(1)).containsExactly("YpsoReadHistory")
        rig.clearQueue()
        refusedWithNothingSent(R.string.ypsopump_tbr_history_incomplete)
        rig.runQueue()
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    @Test
    fun `no start while a history read ran out of time before every row was imported`() {
        rig.ready()
        repeat(3) {
            assertThat(pump.bolusOnPump(0.1)).isTrue()
            rig.seconds(30)
        }
        var jumped = false
        rig.aaps.beforeCall = { if (!jumped) { jumped = true; rig.phone += YpsoHistorySync.IMPORT_MILLIS + 1 } }
        rig.status()
        rig.aaps.beforeCall = {}
        assertThat(jumped).isTrue()
        refusedWithNothingSent(R.string.ypsopump_tbr_history_incomplete)
        rig.runQueue()
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    @Test
    fun `no start while a row of the history does not decode`() {
        rig.ready()
        val broken = (rig.ledger.next(rig.serial) as ScanFrom.Cursor).sequence + 1
        repeat(3) {
            assertThat(pump.bolusOnPump(0.1)).isTrue()
            rig.seconds(30)
        }
        rig.radio.rewrite = { c, _, body -> if (c == EVENT_VALUE && HistoryPhone.sequenceOf(body) == broken) body.copyOf().also { it[4] = (it[4] + 1).toByte() } else null }
        rig.status()
        refusedWithNothingSent(R.string.ypsopump_tbr_history_incomplete)
        rig.radio.rewrite = { _, _, _ -> null }
        rig.status()
        assertThat(rig.percent(150, 60).success).isTrue()
    }

    @Test
    fun `a key installed while the start's record is stored sends nothing`() {
        rig.ready()
        val writes = tempBasalWrites()
        rig.aaps.beforeCall = {
            rig.aaps.beforeCall = {}
            rig.plugin.offerKey(pump.exchangeKey())
            val verified = rig.plugin.verifyOfferedKey()
            assertWithMessage(verified.comment).that(verified.success).isTrue()
        }

        val result = rig.percent(150, 30)

        rig.aaps.beforeCall = {}
        assertThat(result.success).isFalse()
        assertThat(tempBasalWrites()).isEqualTo(writes)
        assertThat(running()).isNull()
    }

    // Cost.

    @Test
    fun `each command's pump operations`() {
        rig.ready()
        val counts = mutableMapOf<String, Int>()
        fun measure(name: String, run: () -> Unit) {
            val before = rig.operations()
            run()
            counts[name] = rig.operations() - before
            rig.runQueue()
            rig.minutes(5)
        }
        measure("start, none running") { rig.percent(150, 30) }
        measure("replace") { rig.percent(50, 30) }
        measure("kept") { rig.percent(50, 30, enforceNew = false) }
        measure("cancel") { rig.cancel() }
        measure("refused") { rig.percent(150, 14) }
        rig.plugin.isThisProfileSet(rig.profile(RATES.map { it + 10 }))
        measure("refused by an interlock") { rig.percent(150, 30) }
        assertThat(counts).containsExactly(
            "start, none running", 3, "replace", 5, "kept", 1, "cancel", 2, "refused", 0, "refused by an interlock", 1
        )
    }

    @Test
    fun `a day of the loop changing the temporary basal at every run costs the same on the second day as on the first`() {
        rig.ready()
        val days = (1..3).map {
            val ops = rig.operations()
            val wall = System.nanoTime()
            repeat(RUNS_PER_DAY) { run ->
                val runStart = rig.phone
                assertThat(rig.percent(if (run % 2 == 0) 120 else 80, 30, enforceNew = false).success).isTrue()
                rig.runQueue()
                rig.phone = runStart + 5 * 60_000L
            }
            Day(rig.operations() - ops, (System.nanoTime() - wall) / 1_000_000, rig.ledger.tempBasalAttempts.count(rig.serial), rig.ledger.rowCount(rig.serial))
        }
        println("YpsoPump temporary basal days: $days")
        assertThat(days[1].operations).isAtMost(days[0].operations)
        assertThat(days[2].operations).isEqualTo(days[1].operations)
        assertThat(days.map { it.attempts }).containsExactly(0, 0, 0)
    }

    private data class Day(val operations: Int, val wallMillis: Long, val attempts: Int, val ledgerRows: Int)

    private companion object {

        const val FILE = "ypso_temp_basal_plugin_test.db"
        val RATES = List(24) { hour -> if (hour == 6) 100 else if (hour == 7) 120 else 80 }
        const val STEP_MILLIS = 1_000L
        const val RUNS_PER_DAY = 288
    }
}
