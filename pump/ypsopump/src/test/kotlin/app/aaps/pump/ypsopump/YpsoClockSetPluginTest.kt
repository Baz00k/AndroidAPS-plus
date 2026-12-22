package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.BOLUS_STATUS
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_COUNT
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_DATE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_TIME
import com.google.common.truth.Expect
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mockingDetails
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The pump's time or date set to the phone's through the plugin on the emulator, with the phone's and the pump's time
 * virtual. Program A gives another rate in every hour, so the rate tells the hour the driver takes for the pump's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoClockSetPluginTest {

    @get:Rule val expect: Expect = Expect.create()

    private val rig = TempBasalRig(RuntimeEnvironment.getApplication(), RATES, FILE)
    private val pump get() = rig.pump

    @After
    fun tearDown() = rig.close()

    private fun setTime(): PumpEnactResult = rig.command { executeCustomCommand(YpsoSetTime("set time"))!! }

    private fun setDate(): PumpEnactResult = rig.command { executeCustomCommand(YpsoSetDate("set date"))!! }

    private fun clockPosts(): List<Any?> = mockingDetails(rig.notificationManager).invocations
        .filter { it.method.name == "post" && it.arguments[0] == NotificationId.PUMP_WARNING }.map { it.arguments[1] }

    private fun clockDismissals(): Int = mockingDetails(rig.notificationManager).invocations
        .count { it.method.name == "dismiss" && it.arguments[0] == NotificationId.PUMP_WARNING }

    private fun phoneWall(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(rig.phone + rig.phoneClockSetBy), ZoneId.systemDefault())

    private fun phoneHour(): Int = phoneWall().hour

    private fun rate(hour: Int): Double = RATES[hour] / 100.0

    private fun expectPumpReadsPhone(what: String) =
        expect.withMessage("$what: the pump's clock").that(pump.clockOnPump().truncatedTo(ChronoUnit.SECONDS)).isEqualTo(phoneWall().truncatedTo(ChronoUnit.SECONDS))

    private fun expectSays(result: PumpEnactResult, text: Int) = expect.withMessage(result.comment).that(result.comment).startsWith("$text")

    private fun clockWrites(): Int = rig.radio.writesOf(SYSTEM_TIME) + rig.radio.writesOf(SYSTEM_DATE)

    /** Ready at 06:40 on the phone with the pump's clock 1 h ahead, read and told to the user. */
    private fun pumpAnHourAhead() {
        rig.ready()
        pump.driftClock(HOUR_MILLIS)
        rig.minutes(40)
        rig.status()
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_ahead} 60")
        expect.withMessage("the pump's hour's rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(rate(7))
    }

    /**
     * A 50 % temporary basal for 60 min runs and a menu bolus was given; the time set moves the pump's clock across an
     * hour boundary to the phone's. Then AAPS takes the phone's hour as the pump's, the clock notification is gone, an
     * increase goes out, and the temporary basal record keeps its start and length through its end.
     */
    private fun setAcrossTheHourDuringATempBasal(what: String, bolusUnits: Double): Pair<Long, Double> {
        val started = rig.percent(50, 60)
        expect.withMessage("$what: ${started.comment}").that(started.success).isTrue()
        rig.runQueue()
        val record = rig.records().last()
        val start = record.timestamp
        expect.withMessage("$what: the record's length before").that(record.duration).isEqualTo(HOUR_MILLIS)
        val bolusAt = rig.phone
        expect.that(pump.bolusOnPump(bolusUnits)).isTrue()
        rig.minutes(15)
        val pumpHourBefore = pump.clockOnPump().hour
        val dismissed = clockDismissals()

        val result = setTime()

        expect.withMessage("$what: ${result.comment}").that(result.success).isTrue()
        expect.withMessage(what).that(result.enacted).isTrue()
        expectSays(result, R.string.ypsopump_clock_time_set)
        expectPumpReadsPhone(what)
        expect.withMessage("$what: the pump's hour moved").that(pump.clockOnPump().hour).isNotEqualTo(pumpHourBefore)
        expect.withMessage("$what: base rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(rate(phoneHour()))
        expect.withMessage("$what: clock notification taken back").that(clockDismissals()).isEqualTo(dismissed + 1)
        rig.runQueue()
        rig.status()
        expect.withMessage("$what: the pump's status rate").that(rig.plugin.driver.reading.value!!.status.basalCentiUnitsPerHour)
            .isEqualTo(RATES[phoneHour()] * 50L / 100)
        expect.withMessage("$what: the record's start after the set").that(rig.records().last().timestamp).isEqualTo(start)
        expect.withMessage("$what: the record's length after the set").that(rig.records().last().duration).isEqualTo(HOUR_MILLIS)

        rig.minutes(60)
        rig.status()
        expect.withMessage("$what: the pump ended it").that(pump.state(linkUp = true).tempBasal).isNull()
        expect.withMessage("$what: the record's start after the done row").that(rig.records().last().timestamp).isEqualTo(start)
        expect.withMessage("$what: the record's length after the done row").that(rig.records().last().duration).isEqualTo(HOUR_MILLIS)
        val increase = rig.percent(150, 30)
        expect.withMessage("$what: ${increase.comment}").that(increase.success).isTrue()
        rig.runQueue()
        return bolusAt to bolusUnits
    }

    @Test
    fun `the time set back and then forward across an hour during a temporary basal gives the phone's hour, its rate and both boluses at their times`() {
        pumpAnHourAhead()
        val first = setAcrossTheHourDuringATempBasal("back", 0.5)

        pump.driftClock(-HOUR_MILLIS)
        rig.minutes(1)
        rig.status()
        expect.withMessage("the clock off again").that(clockPosts()).containsExactly("${R.string.ypsopump_clock_ahead} 60", "${R.string.ypsopump_clock_behind} 60")
        val second = setAcrossTheHourDuringATempBasal("forward", 0.7)

        for ((at, units) in listOf(first, second)) {
            val held = rig.aaps.validBoluses.filter { it.amount == units }
            expect.withMessage("$units U").that(held).hasSize(1)
            held.forEach { expect.withMessage("$units U at its time").that(it.timestamp - at).isIn(-BOLUS_SLACK_MILLIS..BOLUS_SLACK_MILLIS) }
        }
    }

    @Test
    fun `the date set gives the phone's date, one date row, no clock notification and a menu bolus before it at its time`() {
        rig.ready()
        rig.minutes(8 * 60)
        pump.driftClock(-DAY_MILLIS)
        rig.status()
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_behind} 1440")
        val baseline = rig.ledger.newest(rig.serial)!!
        val bolusAt = rig.phone
        expect.that(pump.bolusOnPump(0.5)).isTrue()
        rig.minutes(1)
        val dismissed = clockDismissals()

        val result = setDate()

        expect.withMessage(result.comment).that(result.success).isTrue()
        expect.that(result.enacted).isTrue()
        expectSays(result, R.string.ypsopump_clock_date_set)
        expectPumpReadsPhone("date")
        val dateRow = rig.ledger.nextOfType(baseline, DATE_SET)
        expect.withMessage("a date row").that(dateRow).isNotNull()
        dateRow?.let { expect.withMessage("a second date row").that(rig.ledger.nextOfType(it.key, DATE_SET)).isNull() }
        expect.withMessage("clock notification taken back").that(clockDismissals()).isEqualTo(dismissed + 1)
        val held = rig.aaps.validBoluses.filter { it.amount == 0.5 }
        expect.that(held).hasSize(1)
        held.forEach { expect.withMessage("at its time").that(it.timestamp - bolusAt).isIn(-BOLUS_SLACK_MILLIS..BOLUS_SLACK_MILLIS) }
    }

    @Test
    fun `a time set whose answer is lost is unknown, holds no base rate and reads status, which finds the clock set`() {
        pumpAnHourAhead()
        val dismissed = clockDismissals()
        expect.that(rig.emulator.loseClockAnswer()).isTrue()

        val result = setTime()

        expect.withMessage(result.comment).that(result.success).isFalse()
        expect.that(result.enacted).isFalse()
        expectSays(result, R.string.ypsopump_clock_unknown)
        expect.withMessage("base rate before a read").that(rig.plugin.baseBasalRate.cU).isEqualTo(0.0)
        expect.that(rig.queuedNames()).contains("Status")
        expect.that(rig.runQueue()).containsAtLeast("Status", "YpsoReadHistory").inOrder()
        expectPumpReadsPhone("the answer lost")
        expect.withMessage("base rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(rate(phoneHour()))
        expect.withMessage("clock notification taken back").that(clockDismissals()).isEqualTo(dismissed + 1)
    }

    @Test
    fun `a time set lost before the pump took it is unknown, holds no base rate and reads status, which finds the clock as it was`() {
        pumpAnHourAhead()
        val dismissed = clockDismissals()
        expect.that(rig.emulator.loseClockWrite()).isTrue()

        val result = setTime()

        expect.withMessage(result.comment).that(result.success).isFalse()
        expect.that(result.enacted).isFalse()
        expectSays(result, R.string.ypsopump_clock_unknown)
        expect.withMessage("base rate before a read").that(rig.plugin.baseBasalRate.cU).isEqualTo(0.0)
        expect.that(rig.queuedNames()).contains("Status")
        expect.that(rig.runQueue()).containsAtLeast("Status", "YpsoReadHistory").inOrder()
        expect.withMessage("the pump's clock still ahead").that(pump.clockOnPump().hour).isEqualTo((phoneHour() + 1) % 24)
        expect.withMessage("base rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(rate((phoneHour() + 1) % 24))
        expect.withMessage("clock notification kept").that(clockDismissals()).isEqualTo(dismissed)
    }

    @Test
    fun `a time set the pump accepted whose read after is lost succeeds, holds no base rate and reads status, which gives the phone's hour`() {
        pumpAnHourAhead()
        rig.radio.afterWrite = { characteristic, _ -> if (characteristic == SYSTEM_TIME) rig.emulator.breakLink() }

        val result = setTime()

        rig.radio.afterWrite = { _, _ -> }
        expect.withMessage(result.comment).that(result.success).isTrue()
        expect.that(result.enacted).isTrue()
        expectSays(result, R.string.ypsopump_clock_time_set_not_read)
        expect.withMessage("base rate before a read").that(rig.plugin.baseBasalRate.cU).isEqualTo(0.0)
        expect.that(rig.queuedNames()).contains("Status")
        rig.runQueue()
        expectPumpReadsPhone("the read after lost")
        expect.withMessage("base rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(rate(phoneHour()))
    }

    @Test
    fun `a standard and then a square bolus given on the pump refuse the time and the date set, and nothing is written`() {
        pumpAnHourAhead()

        expect.that(pump.bolusOnPump(2.0)).isTrue()
        for (result in listOf(setTime(), setDate())) {
            expect.withMessage(result.comment).that(result.success).isFalse()
            expect.withMessage("standard").that(result.comment).isEqualTo("${R.string.ypsopump_clock_standard_bolus}")
        }
        expect.withMessage("clock writes during the standard bolus").that(clockWrites()).isEqualTo(0)
        expect.withMessage("the pump's clock still ahead").that(pump.clockOnPump().hour).isEqualTo((phoneHour() + 1) % 24)
        rig.minutes(1)
        rig.runQueue()

        expect.that(pump.squareBolusOnPump(1.0, 30)).isTrue()
        for (result in listOf(setTime(), setDate())) {
            expect.withMessage(result.comment).that(result.success).isFalse()
            expect.withMessage("square").that(result.comment).isEqualTo("${R.string.ypsopump_clock_extended_bolus}")
        }
        expect.withMessage("clock writes during the square bolus").that(clockWrites()).isEqualTo(0)
        expect.withMessage("the pump's clock still ahead").that(pump.clockOnPump().hour).isEqualTo((phoneHour() + 1) % 24)
    }

    @Test
    fun `a date set with the phone in 2100 is refused with nothing read or written`() {
        rig.ready()
        rig.phoneClockSetBy = LocalDateTime.of(2100, 1, 1, 6, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() - rig.phone
        val operations = rig.operations()

        val result = setDate()

        expect.withMessage(result.comment).that(result.success).isFalse()
        expect.that(result.comment).isEqualTo("${R.string.ypsopump_clock_year} 2100")
        expect.withMessage("link operations").that(rig.operations()).isEqualTo(operations)
    }

    @Test
    fun `a time set whose history or bolus status cannot be read writes nothing`() {
        pumpAnHourAhead()
        val unreadable = byteArrayOf(1)

        rig.radio.rewrite = { characteristic, _, _ -> if (characteristic == EVENT_COUNT) unreadable else null }
        val history = setTime()
        expect.withMessage(history.comment).that(history.success).isFalse()
        expect.that(history.comment).isEqualTo("${R.string.ypsopump_clock_not_read}")
        rig.logs("clock set", "NotRead(reason=history")
        expect.withMessage("clock writes with history not read").that(clockWrites()).isEqualTo(0)

        rig.radio.rewrite = { characteristic, _, _ -> if (characteristic == BOLUS_STATUS) unreadable else null }
        val bolus = setTime()
        expect.withMessage(bolus.comment).that(bolus.success).isFalse()
        expectSays(bolus, R.string.ypsopump_clock_not_read)
        expect.withMessage("clock writes with bolus status not read").that(clockWrites()).isEqualTo(0)
        expect.withMessage("the pump's clock still ahead").that(pump.clockOnPump().hour).isEqualTo((phoneHour() + 1) % 24)
    }

    private companion object {

        const val FILE = "ypso_clock_set_plugin_test.db"
        const val HOUR_MILLIS = 3_600_000L
        const val DAY_MILLIS = 24 * HOUR_MILLIS
        const val DATE_SET = 12

        /** A row's stamp has whole seconds, and the reading that places it is taken over a read. */
        const val BOLUS_SLACK_MILLIS = 2_000L
        val RATES = List(24) { hour -> 50 + 10 * hour }
    }
}
